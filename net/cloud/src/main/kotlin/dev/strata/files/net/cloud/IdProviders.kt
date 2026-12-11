package dev.strata.files.net.cloud

import dev.strata.files.vfs.VfsException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Services that address items by id. Paths are resolved folder by folder and cached; listings refresh the cache.
 * Names are matched exactly; when a folder holds two items with the same name, the first one wins.
 */
abstract class IdCloudApi(tokens: TokenSource, client: OkHttpClient?) : CloudHttp(tokens, client), CloudApi {
    private val ids = ConcurrentHashMap<String, CloudItem>()
    protected abstract val rootId: String

    protected abstract fun listById(id: String, path: String): List<CloudItem>

    /** Item at [path], or null. "/" resolves to a synthetic root. */
    protected fun resolve(path: String): CloudItem? {
        if (path == "/") return CloudItem("/", true, 0, 0, rootId)
        ids[path]?.let { return it }
        val parent = resolve(parent(path)) ?: return null
        if (!parent.isDirectory) return null
        listById(parent.id!!, parent.path).forEach { ids[it.path] = it }
        return ids[path]
    }

    protected fun forget(path: String) {
        ids.keys.removeAll { it == path || it.startsWith("$path/") }
    }

    protected fun remember(item: CloudItem) { ids[item.path] = item }

    protected fun require(path: String): CloudItem = resolve(path) ?: throw VfsException("Not found: ${path.substringAfterLast('/')}")

    override fun list(path: String): List<CloudItem> {
        val dir = require(path)
        if (!dir.isDirectory) throw VfsException("Not a folder")
        return listById(dir.id!!, path).onEach(::remember)
    }

    override fun stat(path: String): CloudItem? = resolve(path)
}

/** Google Drive API v3. Google Docs/Sheets/Slides are listed but can't be downloaded as files. */
class GoogleDriveApi(
    tokens: TokenSource,
    client: OkHttpClient? = null,
    private val api: String = "https://www.googleapis.com",
) : IdCloudApi(tokens, client) {
    override val rootId = "root"

    private fun toItem(o: JsonObject, parentPath: String): CloudItem {
        val mime = o.s("mimeType").orEmpty()
        return CloudItem(child(parentPath, o.s("name").orEmpty()), mime == FOLDER, o.l("size") ?: 0, time(o.s("modifiedTime")), o.s("id"))
    }

    override fun listById(id: String, path: String): List<CloudItem> {
        val out = mutableListOf<CloudItem>()
        var pageToken: String? = null
        do {
            val url = "$api/drive/v3/files".toHttpUrl().newBuilder()
                .addQueryParameter("q", "'${id.replace("'", "\\'")}' in parents and trashed = false")
                .addQueryParameter("fields", "nextPageToken,files(id,name,mimeType,size,modifiedTime)")
                .addQueryParameter("pageSize", "1000")
                .apply { pageToken?.let { addQueryParameter("pageToken", it) } }
                .build()
            val page = callJson(Request.Builder().url(url).build())!!
            (page["files"] as? JsonArray)?.forEach { out += toItem(it.jsonObject, path) }
            pageToken = page.s("nextPageToken")
        } while (pageToken != null)
        return out
    }

    override fun mkdir(path: String) {
        val parent = require(parent(path))
        val o = callJson(Request.Builder().url("$api/drive/v3/files?fields=id,name,mimeType,modifiedTime").post(jsonBody(buildJsonObject {
            put("name", path.substringAfterLast('/'))
            put("mimeType", FOLDER)
            put("parents", buildJsonArray { add(jsonString(parent.id!!)) })
        })).build())!!
        remember(toItem(o, parent(path)))
    }

    /** Moves to Drive's trash (recoverable for 30 days) rather than deleting outright. */
    override fun delete(path: String) {
        val item = require(path)
        callJson(Request.Builder().url("$api/drive/v3/files/${item.id}").patch(jsonBody(buildJsonObject { put("trashed", true) })).build())
        forget(path)
    }

    override fun move(from: String, to: String) {
        val item = require(from)
        val url = "$api/drive/v3/files/${item.id}".toHttpUrl().newBuilder().apply {
            if (parent(from) != parent(to)) {
                addQueryParameter("addParents", require(parent(to)).id)
                addQueryParameter("removeParents", require(parent(from)).id)
            }
        }.build()
        callJson(Request.Builder().url(url).patch(jsonBody(buildJsonObject { put("name", to.substringAfterLast('/')) })).build())
        forget(from)
    }

    override fun download(path: String): InputStream {
        val item = require(path)
        if (item.isDirectory) throw VfsException("Folders can't be downloaded as a file")
        val r = execute(Request.Builder().url("$api/drive/v3/files/${item.id}?alt=media").build())
        if (!r.isSuccessful) r.use {
            val body = it.body.string()
            if ("fileNotDownloadable" in body) throw VfsException("Google Docs, Sheets and Slides open only in Google's apps")
            throw error(it.code, body)
        }
        return r.body.byteStream()
    }

    /** Resumable upload; replaces the content when a file with that name exists. */
    override fun upload(path: String, content: File) {
        val existing = resolve(path)?.takeIf { !it.isDirectory }
        val parent = require(parent(path))
        val start = if (existing != null) {
            Request.Builder().url("$api/upload/drive/v3/files/${existing.id}?uploadType=resumable").patch(jsonBody(JsonObject(emptyMap())))
        } else {
            Request.Builder().url("$api/upload/drive/v3/files?uploadType=resumable").post(jsonBody(buildJsonObject {
                put("name", path.substringAfterLast('/'))
                put("parents", buildJsonArray { add(jsonString(parent.id!!)) })
            }))
        }.header("X-Upload-Content-Length", content.length().toString()).build()
        val session = execute(start).use { r ->
            if (!r.isSuccessful) throw error(r.code, r.body.string())
            r.header("Location") ?: throw VfsException("Google Drive didn't start the upload")
        }
        execute(Request.Builder().url(session).put(content.asRequestBody(OCTET)).build()).use { r ->
            val text = r.body.string()
            if (!r.isSuccessful) throw error(r.code, text)
            runCatching { remember(toItem(json.parseToJsonElement(text).jsonObject, parent(path))) }
        }
    }

    override fun quota(): Quota? = runCatching {
        val q = callJson(Request.Builder().url("$api/drive/v3/about?fields=storageQuota").build())!!.o("storageQuota")!!
        Quota(q.l("usage") ?: 0, q.l("limit") ?: 0)
    }.getOrNull()

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
    }
}

/** Box Content API v2. Files over 50 MB need Box's chunked upload, which is not supported yet. */
class BoxApi(
    tokens: TokenSource,
    client: OkHttpClient? = null,
    private val api: String = "https://api.box.com/2.0",
    private val upload: String = "https://upload.box.com/api/2.0",
) : IdCloudApi(tokens, client) {
    override val rootId = "0"

    private fun toItem(o: JsonObject, parentPath: String) =
        CloudItem(child(parentPath, o.s("name").orEmpty()), o.s("type") == "folder", o.l("size") ?: 0, time(o.s("modified_at")), o.s("id"))

    override fun listById(id: String, path: String): List<CloudItem> {
        val out = mutableListOf<CloudItem>()
        var offset = 0
        while (true) {
            val page = callJson(Request.Builder().url("$api/folders/$id/items?fields=id,name,type,size,modified_at&limit=1000&offset=$offset").build())!!
            val entries = (page["entries"] as? JsonArray).orEmpty()
            entries.forEach { e -> e.jsonObject.takeIf { it.s("type") != "web_link" }?.let { out += toItem(it, path) } }
            offset += entries.size
            if (entries.isEmpty() || offset >= (page.l("total_count") ?: 0)) break
        }
        return out
    }

    private fun kind(item: CloudItem) = if (item.isDirectory) "folders" else "files"

    override fun mkdir(path: String) {
        val parent = require(parent(path))
        val o = callJson(Request.Builder().url("$api/folders").post(jsonBody(buildJsonObject {
            put("name", path.substringAfterLast('/'))
            putJsonObject("parent") { put("id", parent.id) }
        })).build())!!
        remember(toItem(o, parent(path)))
    }

    /** Box moves deleted items to its trash. */
    override fun delete(path: String) {
        val item = require(path)
        val url = "$api/${kind(item)}/${item.id}" + if (item.isDirectory) "?recursive=true" else ""
        callJson(Request.Builder().url(url).delete().build())
        forget(path)
    }

    override fun move(from: String, to: String) {
        val item = require(from)
        callJson(Request.Builder().url("$api/${kind(item)}/${item.id}").put(jsonBody(buildJsonObject {
            put("name", to.substringAfterLast('/'))
            if (parent(from) != parent(to)) putJsonObject("parent") { put("id", require(parent(to)).id) }
        })).build())
        forget(from)
    }

    override fun download(path: String): InputStream {
        val item = require(path)
        val r = execute(Request.Builder().url("$api/files/${item.id}/content").build())
        if (!r.isSuccessful) r.use { throw error(it.code, it.body.string()) }
        return r.body.byteStream()
    }

    override fun upload(path: String, content: File) {
        if (content.length() > SIMPLE_LIMIT) throw VfsException("Box uploads over 50 MB aren't supported yet")
        val existing = resolve(path)?.takeIf { !it.isDirectory }
        val parent = require(parent(path))
        val attributes = buildJsonObject {
            put("name", path.substringAfterLast('/'))
            if (existing == null) putJsonObject("parent") { put("id", parent.id) }
        }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("attributes", attributes.toString())
            .addFormDataPart("file", path.substringAfterLast('/'), content.asRequestBody(OCTET))
            .build()
        val url = if (existing != null) "$upload/files/${existing.id}/content" else "$upload/files/content"
        val o = callJson(Request.Builder().url(url).post(body).build())!!
        (o["entries"] as? JsonArray)?.firstOrNull()?.let { remember(toItem(it.jsonObject, parent(path))) }
    }

    override fun quota(): Quota? = runCatching {
        val o = callJson(Request.Builder().url("$api/users/me?fields=space_amount,space_used").build())!!
        Quota(o.l("space_used") ?: 0, o.l("space_amount") ?: 0)
    }.getOrNull()

    companion object {
        const val SIMPLE_LIMIT = 50L * 1024 * 1024
    }
}
