package dev.strata.files.net.cloud

import dev.strata.files.vfs.VfsException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

/** Dropbox API v2 (https://www.dropbox.com/developers/documentation/http/documentation). */
class DropboxApi(
    tokens: TokenSource,
    client: OkHttpClient? = null,
    private val api: String = "https://api.dropboxapi.com/2",
    private val content: String = "https://content.dropboxapi.com/2",
) : CloudHttp(tokens, client), CloudApi {

    private fun dbx(path: String) = if (path == "/") "" else path

    private fun rpc(endpoint: String, body: JsonObject, notFoundIsNull: Boolean = false): JsonObject? {
        val r = execute(Request.Builder().url("$api$endpoint").post(jsonBody(body)).build())
        return r.use {
            val text = it.body.string()
            when {
                it.isSuccessful -> if (text.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(text).jsonObject
                it.code == 409 && notFoundIsNull && "not_found" in text -> null
                else -> throw error(it.code, text)
            }
        }
    }

    private fun item(o: JsonObject) = CloudItem(
        path = o.s("path_display") ?: "/${o.s("name")}",
        isDirectory = o.s(".tag") == "folder",
        size = o.l("size") ?: 0,
        modified = time(o.s("server_modified")),
        id = o.s("id"),
    )

    override fun list(path: String): List<CloudItem> {
        val out = mutableListOf<CloudItem>()
        var page = rpc("/files/list_folder", buildJsonObject { put("path", dbx(path)); put("limit", 2000) })!!
        while (true) {
            (page["entries"] as? JsonArray)?.forEach { e -> e.jsonObject.takeIf { it.s(".tag") != "deleted" }?.let { out += item(it) } }
            if (page["has_more"]?.str() != "true") break
            page = rpc("/files/list_folder/continue", buildJsonObject { put("cursor", page.s("cursor")) })!!
        }
        return out
    }

    override fun stat(path: String): CloudItem? =
        rpc("/files/get_metadata", buildJsonObject { put("path", dbx(path)) }, notFoundIsNull = true)?.let(::item)

    override fun mkdir(path: String) { rpc("/files/create_folder_v2", buildJsonObject { put("path", path) }) }
    override fun delete(path: String) { rpc("/files/delete_v2", buildJsonObject { put("path", path) }) }
    override fun move(from: String, to: String) { rpc("/files/move_v2", buildJsonObject { put("from_path", from); put("to_path", to) }) }

    override fun download(path: String): InputStream {
        val r = execute(Request.Builder().url("$content/files/download").header("Dropbox-API-Arg", apiArg(buildJsonObject { put("path", path) }))
            .post(ByteArray(0).toRequestBody(null)).build())
        if (!r.isSuccessful) r.use { throw error(it.code, it.body.string()) }
        return r.body.byteStream()
    }

    override fun upload(path: String, content: File) {
        val commit = buildJsonObject { put("path", path); put("mode", "overwrite"); put("mute", true) }
        if (content.length() <= SINGLE_LIMIT) {
            contentCall("/files/upload", commit, content.asRequestBody(OCTET))
            return
        }
        // Upload session in chunks for big files.
        RandomAccessFile(content, "r").use { raf ->
            val buf = ByteArray(CHUNK.toInt())
            var offset = 0L
            val first = raf.read(buf).coerceAtLeast(0)
            val start = contentCall("/files/upload_session/start", buildJsonObject { put("close", false) }, buf.copyOf(first).toRequestBody(OCTET))
            val session = start.s("session_id") ?: throw VfsException("Dropbox didn't start the upload")
            offset += first
            while (offset < content.length()) {
                val n = raf.read(buf).coerceAtLeast(0)
                val cursor = buildJsonObject { putJsonObject("cursor") { put("session_id", session); put("offset", offset) } }
                if (offset + n >= content.length()) {
                    contentCall("/files/upload_session/finish", buildJsonObject {
                        putJsonObject("cursor") { put("session_id", session); put("offset", offset) }
                        put("commit", commit)
                    }, buf.copyOf(n).toRequestBody(OCTET))
                    return
                }
                contentCall("/files/upload_session/append_v2", cursor, buf.copyOf(n).toRequestBody(OCTET))
                offset += n
            }
            contentCall("/files/upload_session/finish", buildJsonObject {
                putJsonObject("cursor") { put("session_id", session); put("offset", offset) }
                put("commit", commit)
            }, ByteArray(0).toRequestBody(OCTET))
        }
    }

    private fun contentCall(endpoint: String, arg: JsonObject, body: okhttp3.RequestBody): JsonObject =
        execute(Request.Builder().url("$content$endpoint").header("Dropbox-API-Arg", apiArg(arg)).post(body).build()).use { r ->
            val text = r.body.string()
            if (!r.isSuccessful) throw error(r.code, text)
            if (text.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(text).jsonObject
        }

    override fun quota(): Quota? = runCatching {
        val o = rpc("/users/get_space_usage", JsonObject(emptyMap()))!!
        Quota(o.l("used") ?: 0, o.o("allocation")?.l("allocated") ?: 0)
    }.getOrNull()

    companion object {
        const val SINGLE_LIMIT = 8L * 1024 * 1024
        const val CHUNK = 8L * 1024 * 1024

        /** Dropbox-API-Arg must be ASCII: escape everything else as \uXXXX. */
        fun apiArg(o: JsonObject): String = buildString {
            o.toString().forEach { c -> if (c.code < 0x7f) append(c) else append("\\u%04x".format(c.code)) }
        }
    }
}

/** OneDrive through Microsoft Graph (personal, work and school). */
class OneDriveApi(
    tokens: TokenSource,
    client: OkHttpClient? = null,
    private val graph: String = "https://graph.microsoft.com/v1.0",
) : CloudHttp(tokens, client), CloudApi {

    /** `/me/drive/root:/a/b:` with each segment URL-encoded, or `/me/drive/root` for "/". */
    private fun item(path: String, suffix: String = ""): String {
        if (path == "/") return "$graph/me/drive/root" + suffix.removePrefix(":")
        val enc = path.split('/').filter { it.isNotEmpty() }.joinToString("/") { seg ->
            "https://x/".toHttpUrl().newBuilder().addPathSegment(seg).build().encodedPathSegments.last()
        }
        return "$graph/me/drive/root:/$enc:$suffix"
    }

    private fun toItem(o: JsonObject, parentPath: String) = CloudItem(
        path = child(parentPath, o.s("name") ?: ""),
        isDirectory = o["folder"] != null,
        size = o.l("size") ?: 0,
        modified = time(o.s("lastModifiedDateTime")),
        id = o.s("id"),
    )

    override fun list(path: String): List<CloudItem> {
        val out = mutableListOf<CloudItem>()
        var url: String? = if (path == "/") "$graph/me/drive/root/children?\$top=999" else item(path, "/children?\$top=999")
        while (url != null) {
            val page = callJson(Request.Builder().url(url).build())!!
            (page["value"] as? JsonArray)?.forEach { out += toItem(it.jsonObject, path) }
            url = page.s("@odata.nextLink")
        }
        return out
    }

    override fun stat(path: String): CloudItem? =
        callJson(Request.Builder().url(item(path)).build(), notFoundIsNull = true)?.let { toItem(it, parent(path)) }

    override fun mkdir(path: String) {
        val body = buildJsonObject {
            put("name", path.substringAfterLast('/'))
            putJsonObject("folder") {}
            put("@microsoft.graph.conflictBehavior", "fail")
        }
        val parentUrl = if (parent(path) == "/") "$graph/me/drive/root/children" else item(parent(path), "/children")
        callJson(Request.Builder().url(parentUrl).post(jsonBody(body)).build())
    }

    override fun delete(path: String) { callJson(Request.Builder().url(item(path)).delete().build()) }

    override fun move(from: String, to: String) {
        val body = buildJsonObject {
            put("name", to.substringAfterLast('/'))
            if (parent(from) != parent(to)) putJsonObject("parentReference") {
                put("path", if (parent(to) == "/") "/drive/root:" else "/drive/root:${parent(to)}")
            }
        }
        callJson(Request.Builder().url(item(from)).patch(jsonBody(body)).build())
    }

    override fun download(path: String): InputStream {
        val r = execute(Request.Builder().url(item(path, "/content")).build())
        if (!r.isSuccessful) r.use { throw error(it.code, it.body.string()) }
        return r.body.byteStream()
    }

    override fun upload(path: String, content: File) {
        if (content.length() <= SMALL) {
            callJson(Request.Builder().url(item(path, "/content")).put(content.asRequestBody(OCTET)).build())
            return
        }
        val session = callJson(Request.Builder().url(item(path, "/createUploadSession"))
            .post(jsonBody(buildJsonObject { putJsonObject("item") { put("@microsoft.graph.conflictBehavior", "replace") } })).build())!!
        val uploadUrl = session.s("uploadUrl") ?: throw VfsException("OneDrive didn't start the upload")
        val total = content.length()
        RandomAccessFile(content, "r").use { raf ->
            val buf = ByteArray(CHUNK)
            var offset = 0L
            while (offset < total) {
                val n = raf.read(buf).coerceAtLeast(0)
                // The upload URL is pre-signed: it must not get our bearer token.
                execute(Request.Builder().url(uploadUrl).header(NO_AUTH, "1")
                    .header("Content-Range", "bytes $offset-${offset + n - 1}/$total")
                    .put(buf.copyOf(n).toRequestBody(OCTET)).build()).use { r ->
                    if (!r.isSuccessful) throw error(r.code, r.body.string())
                }
                offset += n
            }
        }
    }

    override fun quota(): Quota? = runCatching {
        val q = callJson(Request.Builder().url("$graph/me/drive").build())!!.o("quota")!!
        Quota(q.l("used") ?: 0, q.l("total") ?: 0)
    }.getOrNull()

    companion object {
        const val SMALL = 4L * 1024 * 1024
        /** Multiple of 320 KiB, as Graph requires. */
        const val CHUNK = 320 * 1024 * 16
    }
}
