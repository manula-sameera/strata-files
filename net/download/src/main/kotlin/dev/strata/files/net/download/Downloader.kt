package dev.strata.files.net.download

import dev.strata.files.vfs.FileOperations
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/** What a finished or interrupted download left behind, for persisting and resuming. */
data class DownloadState(
    /** The partial file while running or paused; the final file once [complete]. */
    val file: VfsPath,
    val bytesDone: Long,
    /** -1 when the server did not say. */
    val bytesTotal: Long,
    /** ETag or Last-Modified of the first response; resuming is refused if the server's copy changed. */
    val validator: String?,
    val complete: Boolean,
)

/**
 * HTTP(S) downloads into any VFS folder, with resume.
 *
 * Data goes to `<name>.part` first. Resuming sends `Range` plus `If-Range` with the saved validator,
 * so a changed file on the server restarts from zero instead of mixing two versions.
 */
class Downloader(
    private val vfs: Vfs,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
) {
    /**
     * Resolves the file name for [url]: Content-Disposition from a HEAD request when the server sends one,
     * else the last URL path segment. Never throws; falls back to "download".
     */
    suspend fun suggestName(url: String): String {
        val fromHeader = runCatching {
            client.newCall(Request.Builder().url(url).head().build()).execute().use { r ->
                r.header("Content-Disposition")?.let(::nameFromDisposition)
            }
        }.getOrNull()
        currentCoroutineContext().ensureActive()
        return sanitize(fromHeader ?: nameFromUrl(url))
    }

    /**
     * Downloads [url] into [targetDir] as [fileName]. Pass the [previous] state to resume.
     * [onProgress] gets (bytes done, total or -1). Returns the final state; on cancellation the
     * partial file stays so the caller can resume.
     */
    suspend fun download(
        url: String,
        targetDir: VfsPath,
        fileName: String,
        previous: DownloadState? = null,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): DownloadState {
        requireHttp(url)
        val provider = vfs.provider(targetDir)
        val part = previous?.file?.takeIf { !previous.complete } ?: targetDir.child(sanitize(fileName) + PART)
        val have = previous?.takeIf { !it.complete }?.let { provider.stat(part)?.size } ?: 0L

        val request = Request.Builder().url(url).apply {
            if (have > 0) {
                header("Range", "bytes=$have-")
                previous?.validator?.let { header("If-Range", it) }
            }
        }.build()

        val call = client.newCall(request)
        val response = try {
            call.execute()
        } catch (e: IOException) {
            throw VfsException("Can't reach the server: ${e.message ?: "network error"}", e)
        }
        response.use { r ->
            val append = when {
                r.code == 206 && have > 0 -> true
                r.code == 416 && have > 0 && previous?.bytesTotal == have -> {
                    // Already complete on disk: just finish.
                    return finish(provider, part, targetDir, fileName, have, have, previous.validator)
                }
                r.isSuccessful -> false // 200: server ignored the range or the file changed; start over
                else -> throw VfsException("Server returned ${r.code}${r.message.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""}")
            }
            val validator = r.header("ETag")?.takeUnless { it.startsWith("W/") } ?: r.header("Last-Modified") ?: previous?.validator
            val body = r.body
            val length = body.contentLength()
            val start = if (append) have else 0L
            val total = when {
                append -> r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: if (length >= 0) start + length else -1
                else -> length
            }
            var done = start
            onProgress(done, total)
            try {
                body.byteStream().use { input ->
                    provider.openOutput(part, append = append).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            onProgress(done, total)
                        }
                    }
                }
            } catch (e: IOException) {
                throw VfsException("Download interrupted after ${done} bytes: ${e.message ?: "network error"}", e)
            }
            if (total >= 0 && done < total) throw VfsException("Download ended early ($done of $total bytes)")
            return finish(provider, part, targetDir, fileName, done, total, validator)
        }
    }

    private fun finish(
        provider: dev.strata.files.vfs.VfsProvider,
        part: VfsPath,
        targetDir: VfsPath,
        fileName: String,
        done: Long,
        total: Long,
        validator: String?,
    ): DownloadState {
        val name = sanitize(fileName)
        val target = if (provider.stat(targetDir.child(name)) == null) targetDir.child(name)
        else FileOperations.uniqueName(provider, targetDir, name)
        val final = if (provider.renameTo(part, target)) target else provider.rename(part, target.name)
        return DownloadState(final, done, if (total >= 0) total else done, validator, complete = true)
    }

    companion object {
        const val PART = ".part"

        fun requireHttp(url: String) {
            val scheme = url.substringBefore("://", "").lowercase()
            if (scheme != "http" && scheme != "https") throw VfsException("Only http and https links can be downloaded")
        }

        /** `attachment; filename="a b.zip"; filename*=UTF-8''a%20b.zip` -> `a b.zip` (RFC 6266, `filename*` wins). */
        fun nameFromDisposition(header: String): String? {
            val parts = header.split(';').map { it.trim() }
            parts.firstOrNull { it.startsWith("filename*=", ignoreCase = true) }?.let { p ->
                val v = p.substringAfter('=').trim().trim('"')
                val encoded = v.substringAfter("''", v)
                return runCatching { URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8") }.getOrNull()
            }
            return parts.firstOrNull { it.startsWith("filename=", ignoreCase = true) }
                ?.substringAfter('=')?.trim()?.trim('"')?.takeIf { it.isNotBlank() }
        }

        fun nameFromUrl(url: String): String {
            val path = url.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')
            val last = path.trimEnd('/').substringAfterLast('/')
            return runCatching { URLDecoder.decode(last.replace("+", "%2B"), "UTF-8") }.getOrDefault(last).ifBlank { "download" }
        }

        /** Strips path separators and characters Android storage rejects; never returns blank, "." or "..". */
        fun sanitize(name: String): String {
            val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().trim('.')
            return cleaned.take(200).ifBlank { "download" }
        }
    }
}
