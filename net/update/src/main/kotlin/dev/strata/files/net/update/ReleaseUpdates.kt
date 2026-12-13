package dev.strata.files.net.update

import dev.strata.files.vfs.VfsException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** A published version of the app: a GitHub release with an APK attached. */
data class AppRelease(
    /** Version without the leading `v` of the tag, e.g. `0.4.0`. */
    val version: String,
    /** Release notes (Markdown as written on GitHub). */
    val notes: String,
    val apkUrl: String,
    val apkName: String,
    /** Size in bytes GitHub reports for the APK, 0 when unknown. */
    val size: Long,
    /** The release page on GitHub. */
    val page: String,
    /** Lower-case hex SHA-256 of the APK when GitHub reports one (`digest: sha256:...`), else null. */
    val sha256: String?,
)

/**
 * Finds and downloads new versions of the app from a GitHub repository's releases.
 *
 * A release counts when it is neither a draft nor a pre-release, its tag is a version (`v1.2.3`, `1.2.3`,
 * `v1.2.3-beta`), and it has an APK attached that is served from the repository's own release downloads. Debug
 * APKs are ignored; an APK named [assetPrefix]... is preferred when there are several.
 *
 * The APK is checked here only for size and SHA-256 digest; the app must also check that it is the same package,
 * signed with the same key and of a higher version code before handing it to the installer.
 */
class ReleaseUpdates(
    /** `owner/name` of the GitHub repository. */
    private val repo: String,
    client: OkHttpClient = OkHttpClient(),
    private val apiBase: String = "https://api.github.com",
    private val webBase: String = "https://github.com",
    private val assetPrefix: String = "strata-files-",
    private val userAgent: String = "StrataFiles",
) {
    // GitHub sends release downloads through a redirect to its file host; never follow one from HTTPS to HTTP.
    private val client = client.newBuilder().followSslRedirects(false).build()

    /** The newest published release, or null when the repository has none (or cannot be seen without signing in). */
    fun latest(): AppRelease? {
        val request = Request.Builder()
            .url("$apiBase/repos/$repo/releases?per_page=30")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", userAgent)
            .build()
        val body = try {
            client.newCall(request).execute().use { response ->
                when {
                    // A private repository answers 404 to requests that are not signed in.
                    response.code == 404 -> return null
                    response.code == 403 || response.code == 429 -> throw VfsException("GitHub is busy, try again later")
                    !response.isSuccessful -> throw VfsException("Could not check for updates (HTTP ${response.code})")
                }
                response.body.string()
            }
        } catch (e: IOException) {
            throw VfsException("Could not reach GitHub to check for updates")
        }
        return newest(body, repo, webBase, assetPrefix)
    }

    /** [latest], if it is newer than [installedVersion]. */
    fun newerThan(installedVersion: String): AppRelease? =
        latest()?.takeIf { installedVersion.isNotBlank() && isNewer(it.version, installedVersion) }

    /**
     * Downloads [release]'s APK to [target], reporting bytes done and total, and checks its size and digest.
     * A failed or cancelled download leaves no file behind.
     */
    suspend fun download(release: AppRelease, target: File, onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }): File {
        target.parentFile?.mkdirs()
        try {
            val request = Request.Builder().url(release.apkUrl).header("User-Agent", userAgent).build()
            val sha = MessageDigest.getInstance("SHA-256")
            val call = client.newCall(request)
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw VfsException("Download failed (HTTP ${response.code})")
                    val total = response.body.contentLength().takeIf { it > 0 } ?: release.size
                    if (total > MAX_APK_BYTES) throw VfsException("The update is too large")
                    response.body.byteStream().use { input ->
                        target.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                output.write(buf, 0, n)
                                sha.update(buf, 0, n)
                                done += n
                                if (done > MAX_APK_BYTES) throw VfsException("The update is too large")
                                onProgress(done, total)
                            }
                        }
                    }
                }
            } catch (e: IOException) {
                throw VfsException("Download failed: connection lost")
            }
            if (release.size > 0 && target.length() != release.size) throw VfsException("Download incomplete, try again")
            val hex = sha.digest().joinToString("") { "%02x".format(it) }
            if (release.sha256 != null && release.sha256 != hex) throw VfsException("Download is damaged, try again")
            return target
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    companion object {
        /** Largest APK accepted, so a wrong asset cannot fill the phone. */
        const val MAX_APK_BYTES = 256L * 1024 * 1024

        private val TAG = Regex("^v?\\d+(\\.\\d+)+(-[A-Za-z0-9.-]+)?$")
        private val DIGEST = Regex("^sha256:([0-9a-fA-F]{64})$")
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * True when [remote] is a higher version than [local], comparing the dotted numbers in order:
         * `0.10.0` > `0.9.3`, `1.2` == `1.2.0`. A leading `v` and a `-suffix` are ignored.
         */
        fun isNewer(remote: String, local: String): Boolean {
            fun parts(v: String) = v.trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val a = parts(remote)
            val b = parts(local)
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }

        /** The newest usable release in a GitHub `GET /repos/{repo}/releases` answer. */
        fun newest(body: String, repo: String, webBase: String = "https://github.com", assetPrefix: String = "strata-files-"): AppRelease? {
            val releases = runCatching { json.parseToJsonElement(body) as? JsonArray }.getOrNull()
                ?: throw VfsException("GitHub sent an unexpected answer")
            var best: AppRelease? = null
            for (element in releases) {
                val release = element as? JsonObject ?: continue
                val candidate = read(release, repo, webBase, assetPrefix) ?: continue
                if (best == null || isNewer(candidate.version, best.version)) best = candidate
            }
            return best
        }

        private fun read(release: JsonObject, repo: String, webBase: String, assetPrefix: String): AppRelease? {
            if (release.bool("draft") || release.bool("prerelease")) return null
            val tag = release.str("tag_name")?.takeIf { TAG.matches(it) } ?: return null
            val downloads = "$webBase/$repo/releases/download/"
            var apk: JsonObject? = null
            for (element in release["assets"] as? JsonArray ?: return null) {
                val asset = element as? JsonObject ?: continue
                val name = asset.str("name") ?: continue
                if (!name.endsWith(".apk", ignoreCase = true) || name.contains("debug", ignoreCase = true)) continue
                if (asset.str("browser_download_url")?.startsWith(downloads) != true) continue
                if (apk == null || name.startsWith(assetPrefix)) apk = asset
            }
            apk ?: return null
            return AppRelease(
                version = tag.removePrefix("v"),
                notes = release.str("body").orEmpty().trim(),
                apkUrl = apk.str("browser_download_url")!!,
                apkName = apk.str("name")!!,
                size = (apk["size"]?.jsonPrimitive?.longOrNull ?: 0L).coerceAtLeast(0L),
                page = release.str("html_url").orEmpty(),
                sha256 = apk.str("digest")?.let { DIGEST.find(it)?.groupValues?.get(1)?.lowercase() },
            )
        }

        private fun JsonObject.str(key: String): String? = runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()
        private fun JsonObject.bool(key: String): Boolean = runCatching { this[key]?.jsonPrimitive?.booleanOrNull }.getOrNull() ?: false
    }
}
