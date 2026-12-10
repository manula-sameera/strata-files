package dev.strata.files.net.webdav

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap

/** Minimal in-memory WebDAV server for tests, rooted at [base] (like Nextcloud's `/remote.php/dav/files/<user>`). */
class FakeDavServer(private val base: String, private val user: String, private val password: String) : Dispatcher() {
    class Node(val dir: Boolean, var data: ByteArray = ByteArray(0), var modified: Long = 1_700_000_000_000)

    /** Decoded absolute paths without trailing slash. */
    val nodes = ConcurrentHashMap<String, Node>().apply { put(base, Node(true)) }
    val methods = mutableListOf<String>()
    /** Respond to PUT with this status instead of storing (e.g. 507). */
    @Volatile var putStatus: Int? = null

    private fun key(url: HttpUrl) = "/" + url.pathSegments.filter { it.isNotEmpty() }.joinToString("/")
    private fun parentOf(k: String) = k.substringBeforeLast('/').ifEmpty { "/" }

    override fun dispatch(request: RecordedRequest): MockResponse {
        methods += request.method
        if (request.headers["Authorization"] != Credentials.basic(user, password, Charsets.UTF_8)) return MockResponse.Builder().code(401).build()
        val k = key(request.url)
        if (!k.startsWith(base)) return MockResponse.Builder().code(404).build()
        return when (request.method) {
            "PROPFIND" -> propfind(request, k)
            "GET" -> nodes[k]?.takeIf { !it.dir }?.let { MockResponse.Builder().code(200).body(okio.Buffer().write(it.data)).build() }
                ?: MockResponse.Builder().code(404).build()
            "PUT" -> {
                putStatus?.let { return MockResponse.Builder().code(it).build() }
                if (nodes[parentOf(k)]?.dir != true) return MockResponse.Builder().code(409).build()
                if (request.headers["If-None-Match"] == "*" && nodes.containsKey(k)) return MockResponse.Builder().code(412).build()
                val existed = nodes.containsKey(k)
                nodes[k] = Node(false, request.body?.toByteArray() ?: ByteArray(0))
                MockResponse.Builder().code(if (existed) 204 else 201).build()
            }
            "MKCOL" -> when {
                nodes.containsKey(k) -> MockResponse.Builder().code(405).build()
                nodes[parentOf(k)]?.dir != true -> MockResponse.Builder().code(409).build()
                else -> { nodes[k] = Node(true); MockResponse.Builder().code(201).build() }
            }
            "DELETE" -> {
                if (!nodes.containsKey(k)) return MockResponse.Builder().code(404).build()
                nodes.keys.removeIf { it == k || it.startsWith("$k/") }
                MockResponse.Builder().code(204).build()
            }
            "MOVE" -> {
                val dest = request.headers["Destination"]?.toHttpUrlOrNull()?.let(::key) ?: return MockResponse.Builder().code(400).build()
                if (!nodes.containsKey(k)) return MockResponse.Builder().code(404).build()
                if (nodes.containsKey(dest) && request.headers["Overwrite"] == "F") return MockResponse.Builder().code(412).build()
                if (nodes[parentOf(dest)]?.dir != true) return MockResponse.Builder().code(409).build()
                val moved = nodes.filterKeys { it == k || it.startsWith("$k/") }
                moved.keys.forEach { nodes.remove(it) }
                moved.forEach { (path, node) -> nodes[dest + path.removePrefix(k)] = node }
                MockResponse.Builder().code(201).build()
            }
            else -> MockResponse.Builder().code(405).build()
        }
    }

    private fun propfind(request: RecordedRequest, k: String): MockResponse {
        val node = nodes[k] ?: return MockResponse.Builder().code(404).build()
        val depth = request.headers["Depth"] ?: "infinity"
        val items = mutableListOf(k to node)
        if (node.dir && depth == "1") {
            nodes.filterKeys { it.startsWith("$k/") && !it.removePrefix("$k/").contains('/') }.forEach { items += it.key to it.value }
        }
        val xml = buildString {
            append("""<?xml version="1.0"?><d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">""")
            for ((path, n) in items) {
                val href = HttpUrl.Builder().scheme("http").host("x").apply {
                    path.split('/').filter { it.isNotEmpty() }.forEach { addPathSegment(it) }
                    if (n.dir) addPathSegment("")
                }.build().encodedPath
                append("<d:response><d:href>$href</d:href><d:propstat><d:prop>")
                append(if (n.dir) "<d:resourcetype><d:collection/></d:resourcetype>" else "<d:resourcetype/><d:getcontentlength>${n.data.size}</d:getcontentlength>")
                append("<d:getlastmodified>Tue, 14 Nov 2023 22:13:20 GMT</d:getlastmodified>")
                append("</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>")
                if (n.dir) append("<d:propstat><d:prop><d:getcontentlength/></d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat>")
                append("</d:response>")
            }
            append("</d:multistatus>")
        }
        return MockResponse.Builder().code(207).addHeader("Content-Type", "application/xml; charset=utf-8").body(xml).build()
    }
}
