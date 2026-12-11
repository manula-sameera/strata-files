package dev.strata.files.net.webdav

import dev.strata.files.net.CloseHookInputStream
import dev.strata.files.net.LocationRegistry
import dev.strata.files.net.NetErrors
import dev.strata.files.net.PinningTrustManager
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteFileSystem
import dev.strata.files.net.RemoteLocation
import dev.strata.files.net.Secret
import dev.strata.files.net.TrustCheck
import dev.strata.files.net.TrustKind
import dev.strata.files.net.TrustPrompt
import dev.strata.files.net.Fingerprints
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.Pipe
import okio.buffer
import org.w3c.dom.Element
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.cert.X509Certificate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException

/**
 * WebDAV (RFC 4918 subset: PROPFIND, GET, PUT, MKCOL, DELETE, MOVE) over OkHttp. Scheme `webdav`.
 * Works with Nextcloud / ownCloud (`/remote.php/dav/files/<user>`), Apache mod_dav, nginx and NAS servers.
 * Basic authentication; TLS certificates the system does not trust can be pinned after asking the user.
 */
class WebDavFileSystem(
    registry: LocationRegistry,
    trustPrompt: TrustPrompt,
    private val timeoutMs: Long = 30_000,
) : RemoteFileSystem(registry, trustPrompt) {
    override val protocol = Protocol.WEBDAV

    /** Shared connection pool: idle HTTP connections close after a minute. */
    private val base = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(4, 1, TimeUnit.MINUTES))
        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        // A redirect would turn MOVE or DELETE into GET; treat redirects as errors instead.
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private class Session(val client: OkHttpClient, val root: HttpUrl, val location: RemoteLocation, val trust: TrustCheck)

    private val sessions = ConcurrentHashMap<String, Session>()

    private fun session(loc: RemoteLocation): Session {
        val cached = sessions[loc.id]
        if (cached != null && cached.location == loc) return cached
        val s = build(loc, registry.secret(loc.id), trustFor(loc))
        sessions[loc.id] = s
        return s
    }

    private fun build(loc: RemoteLocation, secret: Secret, trust: TrustCheck): Session {
        val root = try {
            HttpUrl.Builder()
                .scheme(if (loc.webdavHttps) "https" else "http")
                .host(loc.host.trim())
                .port(loc.effectivePort)
                .apply { loc.path.trim().trim('/').split('/').filter { it.isNotEmpty() }.forEach { addPathSegment(it) } }
                .addPathSegment("")
                .build()
        } catch (e: IllegalArgumentException) {
            throw VfsException("Invalid server address “${loc.host}”", e)
        }
        val auth = if (loc.username.isNotBlank()) Credentials.basic(loc.username, String(secret.password ?: CharArray(0)), Charsets.UTF_8) else null
        secret.clear()
        val builder = base.newBuilder()
        if (auth != null) builder.addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("Authorization", auth).build()) }
        if (loc.webdavHttps) {
            val tm = PinningTrustManager(trust)
            val defaultVerifier = base.hostnameVerifier
            builder.sslSocketFactory(tm.sslContext().socketFactory, tm)
            builder.hostnameVerifier { host, sslSession ->
                // Name mismatch (a NAS reached by IP address): allowed only for a certificate the user accepted.
                defaultVerifier.verify(host, sslSession) || run {
                    val leaf = sslSession.peerCertificates.firstOrNull() as? X509Certificate ?: return@run false
                    trust.verify(TrustKind.TLS_CERTIFICATE, leaf.subjectX500Principal.name, Fingerprints.certificate(leaf))
                }
            }
        }
        return Session(builder.build(), root, loc, trust)
    }

    private fun Session.url(path: VfsPath, collection: Boolean = false): HttpUrl = root.newBuilder().apply {
        removePathSegment(root.pathSize - 1) // the trailing empty segment
        path.path.split('/').filter { it.isNotEmpty() }.forEach { addPathSegment(it) }
        if (collection) addPathSegment("")
    }.build()

    private fun execute(s: Session, request: Request): Response = try {
        s.client.newCall(request).execute()
    } catch (e: IOException) {
        throw failure(s, e)
    }

    /** A certificate refused because it changed or the user declined is reported as such. */
    private fun failure(s: Session, e: Throwable): VfsException =
        if (e is SSLException) s.trust.failure ?: NetErrors.io(s.location.host, e) else NetErrors.io(s.location.host, e)

    private fun httpError(code: Int, action: String, name: String): VfsException {
        val n = if (name.isEmpty()) "" else " “$name”"
        val why = when (code) {
            401 -> return VfsException("Login failed: check the user name and password")
            403 -> "permission denied"
            404 -> "not found"
            405 -> "not allowed here (already exists?)"
            409 -> "the parent folder does not exist"
            412 -> "already exists"
            423 -> "locked"
            507 -> "the server's storage is full"
            in 300..399 -> "the server redirected the request; check the location's path"
            else -> "server error $code"
        }
        return VfsException("Can't $action$n: $why")
    }

    private inline fun <R> call(loc: RemoteLocation, block: (Session) -> R): R {
        val s = session(loc)
        return block(s)
    }

    // ---- PROPFIND ----

    internal data class DavItem(val segments: List<String>, val isDirectory: Boolean, val size: Long, val modified: Long)

    private fun propfind(s: Session, path: VfsPath, depth: Int, collection: Boolean): List<DavItem>? {
        val url = s.url(path, collection)
        val request = Request.Builder().url(url)
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML))
            .header("Depth", depth.toString())
            .build()
        execute(s, request).use { r ->
            if (r.code == 404) return null
            if (r.code != 207) throw httpError(r.code, "open", path.name)
            return parseMultistatus(r.body.byteStream(), url)
        }
    }

    override fun list(dir: VfsPath): List<VfsEntry> {
        val loc = location(dir)
        return call(loc) { s ->
            val items = propfind(s, dir, 1, collection = true) ?: throw VfsException("Can't open “${dir.name}”: not found")
            val self = s.url(dir, true).pathSegments.filter { it.isNotEmpty() }
            items.filter { it.segments != self && it.segments.size == self.size + 1 && it.segments.take(self.size) == self }
                .mapNotNull { item ->
                    val name = item.segments.last()
                    if (name.isEmpty() || '/' in name || name == "." || name == "..") null
                    else VfsEntry(dir.child(name), item.isDirectory, if (item.isDirectory) 0 else item.size, item.modified)
                }
        }
    }

    override fun stat(path: VfsPath): VfsEntry? {
        val loc = location(path)
        return call(loc) { s -> statIn(s, path) }
    }

    private fun statIn(s: Session, path: VfsPath): VfsEntry? {
        val item = propfind(s, path, 0, collection = path.isRoot)?.firstOrNull() ?: return null
        return VfsEntry(path, item.isDirectory, if (item.isDirectory) 0 else item.size, item.modified)
    }

    // ---- changes ----

    override fun createDirectory(path: VfsPath) {
        val loc = location(path)
        call(loc) { s ->
            if (statIn(s, path) != null) throw VfsException("already exists: ${path.name}")
            execute(s, Request.Builder().url(s.url(path, true)).method("MKCOL", null).build()).use { r ->
                if (r.code != 201 && r.code != 200) throw httpError(r.code, "create folder", path.name)
            }
        }
    }

    override fun createFile(path: VfsPath) {
        val loc = location(path)
        call(loc) { s ->
            if (statIn(s, path) != null) throw VfsException("already exists: ${path.name}")
            val req = Request.Builder().url(s.url(path)).put(ByteArray(0).toRequestBody(OCTET)).header("If-None-Match", "*").build()
            execute(s, req).use { r -> if (!r.isSuccessful) throw httpError(r.code, "create", path.name) }
        }
    }

    override fun delete(path: VfsPath, recursive: Boolean) {
        if (path.isRoot) throw VfsException("Can't delete the root of a network location")
        val loc = location(path)
        call(loc) { s ->
            val entry = statIn(s, path) ?: return@call
            if (entry.isDirectory && !recursive && propfind(s, path, 1, true).orEmpty().size > 1) {
                throw VfsException("Folder is not empty “${path.name}”")
            }
            execute(s, Request.Builder().url(s.url(path, entry.isDirectory)).delete().build()).use { r ->
                if (!r.isSuccessful && r.code != 404) throw httpError(r.code, "delete", path.name)
            }
        }
    }

    override fun rename(from: VfsPath, newName: String): VfsPath {
        val parent = from.parent ?: throw VfsException("Can't rename the root of a network location")
        val to = parent.child(newName)
        val loc = location(from)
        call(loc) { s ->
            val entry = statIn(s, from) ?: throw VfsException("Can't rename “${from.name}”: not found")
            val code = move(s, entry, to)
            if (code == 412) throw VfsException("already exists: $newName")
            if (code !in 200..299) throw httpError(code, "rename", from.name)
        }
        return to
    }

    override fun renameTo(from: VfsPath, to: VfsPath): Boolean {
        if (!sameLocation(from, to) || from.isRoot) return false
        val loc = location(from)
        return call(loc) { s ->
            val entry = statIn(s, from) ?: return@call false
            move(s, entry, to) in 200..299
        }
    }

    /** MOVE without overwriting; returns the HTTP status. */
    private fun move(s: Session, entry: VfsEntry, to: VfsPath): Int {
        val req = Request.Builder().url(s.url(entry.path, entry.isDirectory))
            .method("MOVE", null)
            .header("Destination", s.url(to, entry.isDirectory).toString())
            .header("Overwrite", "F")
            .build()
        return execute(s, req).use { it.code }
    }

    // ---- content ----

    override fun openInput(path: VfsPath): InputStream = openInput(path, 0)

    override fun openInput(path: VfsPath, offset: Long): InputStream {
        val loc = location(path)
        return call(loc) { s ->
            val req = Request.Builder().url(s.url(path)).get()
            if (offset > 0) req.header("Range", "bytes=$offset-")
            val r = execute(s, req.build())
            if (r.code == 416) {
                // Offset at or past the end: nothing left to read.
                r.close()
                return@call java.io.ByteArrayInputStream(ByteArray(0))
            }
            if (!r.isSuccessful) {
                r.close()
                throw httpError(r.code, "open", path.name)
            }
            val stream = CloseHookInputStream(r.body.byteStream()) { r.close() }
            // A server that ignores Range sends the whole file: drop the head ourselves.
            if (offset > 0 && r.code != 206) {
                try {
                    dev.strata.files.vfs.Streams.skipFully(stream, offset)
                } catch (e: Exception) {
                    stream.close()
                    throw e
                }
            }
            stream
        }
    }

    /**
     * Streams the upload through a pipe: the PUT runs on OkHttp's dispatcher while the caller writes.
     * The body is sent chunked, so the size need not be known up front.
     */
    override fun openOutput(path: VfsPath, append: Boolean): OutputStream {
        if (append) throw VfsException("WebDAV servers can't append to a file")
        val loc = location(path)
        val s = session(loc)
        val pipe = Pipe(256 * 1024)
        val body = object : RequestBody() {
            override fun contentType() = OCTET
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                sink.writeAll(pipe.source)
            }
        }
        val result = CompletableFuture<Int>()
        val call = s.client.newCall(Request.Builder().url(s.url(path)).put(body).build())
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                pipe.cancel()
                result.completeExceptionally(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { result.complete(it.code) }
                pipe.cancel() // the server answered early: stop the writer
            }
        })
        val sink = pipe.sink.buffer()
        return object : OutputStream() {
            private var closed = false

            private fun fail(e: IOException): Nothing {
                call.cancel()
                // Prefer the server's answer (e.g. 507 storage full) over "pipe canceled".
                val code = runCatching { result.get(2, TimeUnit.SECONDS) }.getOrNull()
                if (code != null && code !in 200..299) throw IOException(httpError(code, "upload", path.name).message, e)
                throw e
            }

            override fun write(b: Int) = try { sink.writeByte(b); Unit } catch (e: IOException) { fail(e) }
            override fun write(b: ByteArray, off: Int, len: Int) = try { sink.write(b, off, len); Unit } catch (e: IOException) { fail(e) }

            override fun close() {
                if (closed) return
                closed = true
                try {
                    sink.close()
                } catch (e: IOException) {
                    fail(e)
                }
                val code = try {
                    result.get(timeoutMs, TimeUnit.MILLISECONDS)
                } catch (e: ExecutionException) {
                    throw failure(s, e.cause ?: e)
                } catch (e: TimeoutException) {
                    call.cancel()
                    throw IOException("${loc.host} did not confirm the upload")
                }
                if (code !in 200..299) throw IOException(httpError(code, "upload", path.name).message)
            }
        }
    }

    override fun testConnection(location: RemoteLocation, secret: Secret): RemoteLocation {
        var result = location
        val trust = TrustCheck(location, trustPrompt) { kind, fp -> result = result.withPin(kind, fp) }
        val s = build(location, secret, trust)
        val items = propfind(s, location.root, 0, collection = true) ?: throw VfsException("Folder not found: check the path")
        if (items.firstOrNull()?.isDirectory == false) throw VfsException("The path is a file, not a folder")
        return result
    }

    override fun disconnect(locationId: String) {
        sessions.remove(locationId)
        base.connectionPool.evictAll()
    }

    override fun close() {
        sessions.clear()
        base.connectionPool.evictAll()
        base.dispatcher.executorService.shutdown()
    }

    internal companion object {
        val XML = "application/xml; charset=utf-8".toMediaType()
        val OCTET = "application/octet-stream".toMediaType()

        const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop></d:propfind>"""

        /** Parses a 207 Multi-Status body. Hrefs are resolved against [requestUrl] and split into decoded segments. */
        fun parseMultistatus(input: InputStream, requestUrl: HttpUrl): List<DavItem> {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
                // No DTDs or external entities (XXE).
                trySetFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                trySetFeature("http://xml.org/sax/features/external-general-entities", false)
            }
            val doc = try {
                factory.newDocumentBuilder().parse(input)
            } catch (e: Exception) {
                throw VfsException("The server sent a listing that could not be read", e)
            }
            val responses = doc.getElementsByTagNameNS(DAV, "response")
            val out = ArrayList<DavItem>(responses.length)
            for (i in 0 until responses.length) {
                val response = responses.item(i) as Element
                val href = response.child("href")?.textContent?.trim() ?: continue
                val url = requestUrl.resolve(href) ?: continue
                val segments = url.pathSegments.filter { it.isNotEmpty() }
                // Use the propstat with a 2xx status (servers list missing properties under 404).
                var dir = false
                var size = 0L
                var modified = 0L
                val propstats = response.getElementsByTagNameNS(DAV, "propstat")
                for (j in 0 until propstats.length) {
                    val ps = propstats.item(j) as Element
                    val status = ps.child("status")?.textContent.orEmpty()
                    if (status.isNotEmpty() && !status.contains(" 2")) continue
                    val prop = ps.child("prop") ?: continue
                    prop.child("resourcetype")?.let { rt -> if (rt.getElementsByTagNameNS(DAV, "collection").length > 0) dir = true }
                    prop.child("getcontentlength")?.textContent?.trim()?.toLongOrNull()?.let { size = it }
                    prop.child("getlastmodified")?.textContent?.trim()?.let { modified = parseDate(it) }
                }
                out += DavItem(segments, dir, size, modified)
            }
            return out
        }

        private const val DAV = "DAV:"

        private fun Element.child(local: String): Element? {
            val nodes = childNodes
            for (i in 0 until nodes.length) {
                val n = nodes.item(i)
                if (n is Element && n.localName == local && n.namespaceURI == DAV) return n
            }
            return null
        }

        fun parseDate(text: String): Long = runCatching {
            ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrDefault(0L)
    }
}

/** Sets a parser feature; parsers that don't know it reject it, and then the other hardening settings still apply. */
private fun DocumentBuilderFactory.trySetFeature(name: String, value: Boolean) {
    try {
        setFeature(name, value)
    } catch (_: ParserConfigurationException) {
        // feature not supported by this parser
    }
}
