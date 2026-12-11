package dev.strata.files.net.cloud

import dev.strata.files.vfs.VfsException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.util.concurrent.TimeUnit

enum class CloudProvider(val label: String) { GOOGLE_DRIVE("Google Drive"), ONEDRIVE("OneDrive"), DROPBOX("Dropbox"), BOX("Box") }

/** One file or folder. [path] is `/`-separated from the drive root, starting with `/`. */
data class CloudItem(val path: String, val isDirectory: Boolean, val size: Long, val modified: Long, val id: String? = null) {
    val name: String get() = path.substringAfterLast('/')
}

data class Quota(val used: Long, val total: Long)

/**
 * Gives access tokens for one account. [token] may refresh silently; [refresh] forces a new token after a 401.
 * Implementations never log tokens.
 */
interface TokenSource {
    fun token(): String
    fun refresh(): String
}

/** Blocking operations on one cloud account. Paths are absolute within the drive ("/" is the root). */
interface CloudApi {
    fun list(path: String): List<CloudItem>
    fun stat(path: String): CloudItem?
    fun mkdir(path: String)
    /** Deletes; providers with a trash (Drive, OneDrive, Dropbox, Box) keep it there. */
    fun delete(path: String)
    fun move(from: String, to: String)
    /** File content from byte [offset] on. */
    fun download(path: String, offset: Long = 0): InputStream
    fun upload(path: String, content: File)
    fun quota(): Quota?
}

/** Shared HTTP plumbing: bearer auth with one retry after refresh, JSON helpers, readable errors. */
open class CloudHttp(private val tokens: TokenSource, client: OkHttpClient? = null) {
    protected val json = Json { ignoreUnknownKeys = true }

    protected val http: OkHttpClient = (client ?: OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build())
        .newBuilder()
        .addInterceptor(Interceptor { chain ->
            val req = chain.request()
            if (req.header(NO_AUTH) != null) return@Interceptor chain.proceed(req.newBuilder().removeHeader(NO_AUTH).build())
            val first = chain.proceed(req.newBuilder().header("Authorization", "Bearer ${tokens.token()}").build())
            if (first.code != 401) return@Interceptor first
            first.close()
            chain.proceed(req.newBuilder().header("Authorization", "Bearer ${tokens.refresh()}").build())
        })
        .build()

    protected fun execute(request: Request): Response = try {
        http.newCall(request).execute()
    } catch (e: IOException) {
        throw VfsException("Can't reach the cloud service: ${e.message ?: "network error"}", e)
    }

    /** Runs [request] and returns its JSON body; maps HTTP errors to [VfsException]. 404 returns null. */
    protected fun callJson(request: Request, notFoundIsNull: Boolean = false): JsonObject? = execute(request).use { r ->
        val text = r.body.string()
        when {
            r.isSuccessful -> if (text.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(text).jsonObject
            r.code == 404 && notFoundIsNull -> null
            else -> throw error(r.code, text)
        }
    }

    protected open fun error(code: Int, body: String): VfsException {
        val detail = runCatching {
            val o = json.parseToJsonElement(body).jsonObject
            (o["error"] as? JsonObject)?.get("message")?.str()
                ?: o["error_summary"]?.str()
                ?: o["message"]?.str()
                ?: o["error_description"]?.str()
                ?: o["error"]?.str()
        }.getOrNull()
        val reason = when (code) {
            401 -> "Sign-in expired; reconnect the account"
            403 -> detail ?: "Not allowed"
            404 -> "Not found"
            409 -> detail ?: "Conflict with an existing item"
            429 -> "Too many requests; try again in a minute"
            507 -> "The cloud drive is full"
            else -> detail ?: "Service error $code"
        }
        return VfsException(reason)
    }

    /** Asks for the content from [offset] on. */
    protected fun Request.Builder.from(offset: Long): Request.Builder = apply { if (offset > 0) header("Range", "bytes=$offset-") }

    /**
     * Body of a download asked for with [from]: maps errors, returns nothing past the end (416), and drops the head
     * itself when the server ignored the range and sent the whole file.
     */
    protected fun content(r: Response, offset: Long, onError: (Response) -> Nothing = { throw error(it.code, it.body.string()) }): InputStream {
        if (r.code == 416 && offset > 0) {
            r.close()
            return java.io.ByteArrayInputStream(ByteArray(0))
        }
        if (!r.isSuccessful) r.use { onError(it) }
        val body = r.body.byteStream()
        if (offset > 0 && r.code != 206) {
            try {
                dev.strata.files.vfs.Streams.skipFully(body, offset)
            } catch (e: Exception) {
                r.close()
                throw e
            }
        }
        return body
    }

    protected fun jsonBody(o: JsonObject): RequestBody = o.toString().toRequestBody(JSON)

    companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val OCTET = "application/octet-stream".toMediaType()
        /** Request header that tells the auth interceptor to send no bearer token (pre-signed upload URLs). */
        const val NO_AUTH = "X-Strata-No-Auth"

        fun JsonElement.str(): String? = (this as? JsonPrimitive)?.contentOrNull
        fun JsonObject.s(key: String): String? = this[key]?.str()
        fun JsonObject.l(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull ?: (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
        fun JsonObject.o(key: String): JsonObject? = this[key] as? JsonObject
        fun time(iso: String?): Long = iso?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L

        fun parent(path: String): String = path.substringBeforeLast('/', "").ifEmpty { "/" }
        fun child(dir: String, name: String): String = if (dir == "/") "/$name" else "$dir/$name"
    }
}

/** Primitive helper used in tests and providers. */
internal fun jsonString(s: String): JsonPrimitive = JsonPrimitive(s)
