package dev.strata.files.net.s3

import dev.strata.files.net.CloseHookInputStream
import dev.strata.files.net.Fingerprints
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
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException

/**
 * S3-compatible object storage (AWS S3, Cloudflare R2, Backblaze B2, MinIO, Wasabi...). Scheme `s3`.
 *
 * The location's [RemoteLocation.host] is the endpoint, [RemoteLocation.username] the access key id and the secret
 * its secret access key; [RemoteLocation.path] is `bucket` or `bucket/prefix`, or blank to show every bucket as a
 * folder. Keys ending in `/` and common prefixes are folders. Requests are signed with SigV4; uploads are spooled
 * to [spool] so they can be hashed, then sent in one PUT or, above [partSize], as a multipart upload.
 */
class S3FileSystem(
    registry: LocationRegistry,
    trustPrompt: TrustPrompt,
    private val spool: File,
    private val timeoutMs: Long = 30_000,
    private val partSize: Long = 16L * 1024 * 1024,
    private val clock: () -> Long = System::currentTimeMillis,
) : RemoteFileSystem(registry, trustPrompt) {
    override val protocol = Protocol.S3

    private val base = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(4, 1, TimeUnit.MINUTES))
        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        // A redirect means a wrong region or endpoint; following it would break the signature anyway.
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private class Session(
        val client: OkHttpClient,
        val location: RemoteLocation,
        val trust: TrustCheck,
        val accessKey: String,
        val secretKey: ByteArray,
        /** Fixed bucket and key prefix from the location's path; null bucket lists all buckets. */
        val bucket: String?,
        val prefix: String,
    )

    private val sessions = ConcurrentHashMap<String, Session>()

    private fun session(loc: RemoteLocation): Session {
        sessions[loc.id]?.takeIf { it.location == loc }?.let { return it }
        return build(loc, registry.secret(loc.id), trustFor(loc)).also { sessions[loc.id] = it }
    }

    private fun build(loc: RemoteLocation, secret: Secret, trust: TrustCheck): Session {
        if (loc.host.isBlank()) throw VfsException("Enter the endpoint")
        if (loc.username.isBlank()) throw VfsException("Enter the access key ID")
        val key = String(secret.password ?: CharArray(0)).toByteArray()
        secret.clear()
        if (key.isEmpty()) throw VfsException("Enter the secret access key")
        val builder = base.newBuilder()
        if (loc.webdavHttps) {
            val tm = PinningTrustManager(trust)
            val defaultVerifier = base.hostnameVerifier
            builder.sslSocketFactory(tm.sslContext().socketFactory, tm)
            builder.hostnameVerifier { host, ssl ->
                defaultVerifier.verify(host, ssl) || run {
                    val leaf = ssl.peerCertificates.firstOrNull() as? X509Certificate ?: return@run false
                    trust.verify(TrustKind.TLS_CERTIFICATE, leaf.subjectX500Principal.name, Fingerprints.certificate(leaf))
                }
            }
        }
        val parts = loc.path.trim().trim('/').split('/').filter { it.isNotEmpty() }
        return Session(builder.build(), loc, trust, loc.username.trim(), key, parts.firstOrNull(), parts.drop(1).joinToString("/"))
    }

    // ---- paths ----

    /** Bucket and key for [path]; the bucket is null at the top of a location that shows every bucket. */
    private data class Target(val bucket: String?, val key: String)

    private fun Session.target(path: VfsPath): Target {
        val segs = path.path.split('/').filter { it.isNotEmpty() }
        return if (bucket != null) {
            Target(bucket, (listOf(prefix).filter { it.isNotEmpty() } + segs).joinToString("/"))
        } else {
            Target(segs.firstOrNull(), segs.drop(1).joinToString("/"))
        }
    }

    // ---- requests ----

    private fun Session.call(
        method: String,
        bucket: String?,
        key: String,
        query: Map<String, String?> = emptyMap(),
        body: RequestBody? = null,
        payloadHash: String = SigV4.EMPTY_SHA256,
        headers: Map<String, String> = emptyMap(),
    ): Response {
        val loc = location
        val https = loc.webdavHttps
        val virtual = bucket != null && !loc.s3PathStyle
        val host = (if (virtual) "$bucket." else "") + loc.host.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
        val port = loc.effectivePort
        val defaultPort = if (https) 443 else 80
        val hostHeader = if (port == defaultPort) host else "$host:$port"
        val rawPath = "/" + listOfNotNull(bucket.takeIf { !virtual }, key.takeIf { it.isNotEmpty() }).joinToString("/")
        val canonicalUri = SigV4.encode(rawPath, keepSlash = true)
        val canonicalQuery = SigV4.query(query)
        val url = try {
            HttpUrl.Builder().scheme(if (https) "https" else "http").host(host).port(port)
                .encodedPath(canonicalUri)
                .apply { if (canonicalQuery.isNotEmpty()) encodedQuery(canonicalQuery) }
                .build()
        } catch (e: IllegalArgumentException) {
            throw VfsException("Invalid endpoint “${loc.host}”", e)
        }
        val amzDate = AMZ_DATE.get()!!.format(Date(clock()))
        val signed = mutableMapOf("host" to hostHeader, "x-amz-content-sha256" to payloadHash, "x-amz-date" to amzDate)
        headers.filterKeys { it.startsWith("x-amz-") }.forEach { (k, v) -> signed[k] = v }
        val region = loc.s3Region.trim().ifEmpty { "us-east-1" }
        val auth = SigV4.authorization(method, canonicalUri, canonicalQuery, signed, payloadHash, amzDate, region, accessKey, secretKey)
        val request = Request.Builder().url(url).method(method, body ?: if (method == "PUT" || method == "POST") ByteArray(0).toRequestBody() else null)
            .header("x-amz-content-sha256", payloadHash)
            .header("x-amz-date", amzDate)
            .header("Authorization", auth)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        return try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw if (e is SSLException) trust.failure ?: NetErrors.io(loc.host, e) else NetErrors.io(loc.host, e)
        }
    }

    /** Reads an S3 error body into a short message. */
    private fun Response.error(what: String): VfsException {
        val code = runCatching { body.byteStream().use { parse(it).text("Code") } }.getOrNull()
        close()
        return VfsException(
            when {
                code == "NoSuchBucket" -> "Bucket not found"
                code == "NoSuchKey" || this.code == 404 -> "“$what” was not found"
                code == "SignatureDoesNotMatch" -> "The secret access key is wrong"
                code == "InvalidAccessKeyId" -> "The access key ID is wrong"
                code == "AuthorizationHeaderMalformed" || code == "PermanentRedirect" || this.code == 301 -> "Wrong region or endpoint for this bucket"
                code == "AccessDenied" || this.code == 403 -> "Access denied (check the keys and their permissions)"
                code != null -> "S3 error: $code"
                else -> "S3 error ${this.code}"
            },
        )
    }

    private inline fun <T> Session.expect(response: Response, what: String, ok: (Response) -> T): T {
        if (!response.isSuccessful) throw response.error(what)
        return response.use(ok)
    }

    // ---- listing ----

    private class Listed(val dirs: List<String>, val files: List<VfsEntry>)

    /** Every folder (common prefix) and object directly under [prefix] (which ends in `/` unless empty). */
    private fun Session.listPrefix(dir: VfsPath, bucket: String, prefix: String, delimiter: Boolean = true, max: Int? = null): Listed {
        val dirs = mutableListOf<String>()
        val files = mutableListOf<VfsEntry>()
        var token: String? = null
        do {
            val q = linkedMapOf<String, String?>("list-type" to "2", "prefix" to prefix)
            if (delimiter) q["delimiter"] = "/"
            token?.let { q["continuation-token"] = it }
            max?.let { q["max-keys"] = it.toString() }
            val doc = expect(call("GET", bucket, "", q), dir.name) { r -> r.body.byteStream().use(::parse) }
            for (p in doc.all("CommonPrefixes")) p.text("Prefix")?.removePrefix(prefix)?.trimEnd('/')?.takeIf { it.isNotEmpty() }?.let { dirs += it }
            for (c in doc.all("Contents")) {
                val key = c.text("Key") ?: continue
                val rel = key.removePrefix(prefix)
                // The folder's own marker object (`prefix/`) isn't a child.
                if (rel.isEmpty()) continue
                if (delimiter && rel.endsWith("/")) { dirs += rel.trimEnd('/'); continue }
                files += VfsEntry(dir.child(rel.substringAfterLast('/')), false, c.text("Size")?.toLongOrNull() ?: 0, isoTime(c.text("LastModified")))
                    .let { if (delimiter) it else it.copy(path = keyPath(dir, rel)) }
            }
            token = if (doc.documentElement.text("IsTruncated") == "true") doc.documentElement.text("NextContinuationToken") else null
        } while (token != null && (max == null || files.size + dirs.size < max))
        return Listed(dirs.distinct(), files)
    }

    private fun keyPath(dir: VfsPath, rel: String): VfsPath = rel.split('/').filter { it.isNotEmpty() }.fold(dir) { p, s -> p.child(s) }

    override fun list(dir: VfsPath): List<VfsEntry> {
        val s = session(location(dir))
        val t = s.target(dir)
        if (t.bucket == null) {
            val doc = s.expect(s.call("GET", null, ""), "buckets") { r -> r.body.byteStream().use(::parse) }
            return doc.all("Bucket").mapNotNull { b ->
                val name = b.text("Name") ?: return@mapNotNull null
                VfsEntry(dir.child(name), true, 0, isoTime(b.text("CreationDate")))
            }
        }
        val prefix = if (t.key.isEmpty()) "" else t.key.trimEnd('/') + "/"
        val l = s.listPrefix(dir, t.bucket, prefix)
        return l.dirs.map { VfsEntry(dir.child(it), true, 0, 0) } + l.files
    }

    override fun stat(path: VfsPath): VfsEntry? {
        val s = session(location(path))
        val t = s.target(path)
        if (path.isRoot || t.bucket == null) return VfsEntry(path, true, 0, 0)
        if (t.key.isEmpty()) {
            val r = s.call("HEAD", t.bucket, "")
            r.close()
            return when {
                r.isSuccessful -> VfsEntry(path, true, 0, 0)
                r.code == 404 -> null
                else -> throw VfsException(if (r.code == 403) "Access denied (check the keys and their permissions)" else "S3 error ${r.code}")
            }
        }
        val head = s.call("HEAD", t.bucket, t.key)
        head.use { r ->
            if (r.isSuccessful) return VfsEntry(path, false, r.header("Content-Length")?.toLongOrNull() ?: 0, httpTime(r.header("Last-Modified")))
            if (r.code != 404) throw VfsException(if (r.code == 403) "Access denied (check the keys and their permissions)" else "S3 error ${r.code}")
        }
        val l = s.listPrefix(path, t.bucket, t.key.trimEnd('/') + "/", delimiter = false, max = 1)
        return if (l.files.isNotEmpty() || l.dirs.isNotEmpty()) VfsEntry(path, true, 0, 0) else {
            // An empty folder exists only as its marker object, which a prefix listing with max 1 also returns.
            val marker = s.call("HEAD", t.bucket, t.key.trimEnd('/') + "/")
            marker.close()
            if (marker.isSuccessful) VfsEntry(path, true, 0, 0) else null
        }
    }

    // ---- writing ----

    private fun requireBucket(t: Target, what: String): String =
        t.bucket ?: throw VfsException("Create buckets in your storage provider's console, not here ($what)")

    override fun createDirectory(path: VfsPath) {
        val s = session(location(path))
        val t = s.target(path)
        val bucket = requireBucket(t, path.name)
        if (t.key.isEmpty()) throw VfsException("Create buckets in your storage provider's console")
        s.expect(s.call("PUT", bucket, t.key.trimEnd('/') + "/"), path.name) { }
    }

    override fun createFile(path: VfsPath) {
        val s = session(location(path))
        val t = s.target(path)
        s.expect(s.call("PUT", requireBucket(t, path.name), t.key), path.name) { }
    }

    override fun delete(path: VfsPath, recursive: Boolean) {
        val s = session(location(path))
        val t = s.target(path)
        val bucket = requireBucket(t, path.name)
        if (t.key.isEmpty()) throw VfsException("Delete buckets in your storage provider's console")
        val e = stat(path) ?: throw VfsException("“${path.name}” was not found")
        if (!e.isDirectory) {
            s.expect(s.call("DELETE", bucket, t.key), path.name) { }
            return
        }
        val prefix = t.key.trimEnd('/') + "/"
        val all = s.listPrefix(path, bucket, prefix, delimiter = false)
        if (all.files.isNotEmpty() && !recursive) throw VfsException("“${path.name}” is not empty")
        for (f in all.files) s.expect(s.call("DELETE", bucket, s.target(f.path).key), f.name) { }
        // The marker, if there is one; S3 answers 204 for a missing key too.
        s.call("DELETE", bucket, prefix).close()
    }

    override fun rename(from: VfsPath, newName: String): VfsPath {
        val to = from.parent?.child(newName) ?: throw VfsException("Can't rename this")
        if (!renameTo(from, to)) throw VfsException("Can't rename this")
        return to
    }

    /** S3 has no rename: each object is copied on the server, then the original deleted. */
    override fun renameTo(from: VfsPath, to: VfsPath): Boolean {
        if (!sameLocation(from, to)) return false
        val s = session(location(from))
        val a = s.target(from)
        val b = s.target(to)
        if (a.bucket == null || b.bucket == null || a.key.isEmpty() || b.key.isEmpty()) return false
        val e = stat(from) ?: throw VfsException("“${from.name}” was not found")
        if (stat(to) != null) throw VfsException("“${to.name}” already exists")
        if (!e.isDirectory) {
            copyObject(s, a.bucket, a.key, b.bucket, b.key, e.size, from.name)
            s.expect(s.call("DELETE", a.bucket, a.key), from.name) { }
            return true
        }
        val pa = a.key.trimEnd('/') + "/"
        val pb = b.key.trimEnd('/') + "/"
        val all = s.listPrefix(from, a.bucket, pa, delimiter = false)
        s.expect(s.call("PUT", b.bucket, pb), to.name) { }
        for (f in all.files) {
            val key = s.target(f.path).key
            copyObject(s, a.bucket, key, b.bucket, pb + key.removePrefix(pa), f.size, f.name)
        }
        for (f in all.files) s.call("DELETE", a.bucket, s.target(f.path).key).close()
        s.call("DELETE", a.bucket, pa).close()
        return true
    }

    private fun copyObject(s: Session, fromBucket: String, fromKey: String, toBucket: String, toKey: String, size: Long, name: String) {
        if (size > MAX_COPY) throw VfsException("“$name” is over 5 GB: S3 can't rename it in one step")
        val source = "/" + SigV4.encode("$fromBucket/$fromKey", keepSlash = true)
        val r = s.call("PUT", toBucket, toKey, headers = mapOf("x-amz-copy-source" to source))
        // A copy can fail after a 200 status: the error is then in the body.
        val text = r.use { if (it.isSuccessful) it.body.string() else throw it.error(name) }
        if (text.contains("<Error>")) throw VfsException("Couldn't move “$name”")
    }

    override fun openInput(path: VfsPath): InputStream = openInput(path, 0)

    override fun openInput(path: VfsPath, offset: Long): InputStream {
        val s = session(location(path))
        val t = s.target(path)
        val bucket = requireBucket(t, path.name)
        val r = s.call("GET", bucket, t.key, headers = if (offset > 0) mapOf("Range" to "bytes=$offset-") else emptyMap())
        if (r.code == 416) { r.close(); return java.io.ByteArrayInputStream(ByteArray(0)) }
        if (!r.isSuccessful) throw r.error(path.name)
        if (offset > 0 && r.code != 206) {
            // The server ignored the range: skip to it.
            val input = r.body.byteStream()
            dev.strata.files.vfs.Streams.skipFully(input, offset)
            return CloseHookInputStream(input) { r.close() }
        }
        return CloseHookInputStream(r.body.byteStream()) { r.close() }
    }

    override fun openOutput(path: VfsPath, append: Boolean): OutputStream {
        if (append) throw VfsException("S3 objects can't be appended to")
        val s = session(location(path))
        val t = s.target(path)
        val bucket = requireBucket(t, path.name)
        if (t.key.isEmpty()) throw VfsException("Choose a file name")
        spool.mkdirs()
        val temp = File.createTempFile("s3-", ".part", spool)
        val digest = MessageDigest.getInstance("SHA-256")
        val out = DigestOutputStream(temp.outputStream().buffered(), digest)
        return object : OutputStream() {
            private var closed = false
            override fun write(b: Int) = out.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() {
                if (closed) return
                closed = true
                try {
                    out.close()
                    upload(s, bucket, t.key, temp, SigV4.hex(digest.digest()), path.name)
                } finally {
                    temp.delete()
                }
            }
        }
    }

    private fun upload(s: Session, bucket: String, key: String, file: File, sha: String, name: String) {
        if (file.length() <= partSize) {
            s.expect(s.call("PUT", bucket, key, body = file.asRequestBody(OCTET), payloadHash = sha), name) { }
            return
        }
        val init = s.expect(s.call("POST", bucket, key, mapOf("uploads" to null)), name) { r -> r.body.byteStream().use(::parse) }
        val uploadId = init.documentElement.text("UploadId") ?: throw VfsException("The server didn't start the upload")
        val etags = mutableListOf<String>()
        try {
            RandomAccessFile(file, "r").use { raf ->
                var offset = 0L
                var number = 1
                while (offset < file.length()) {
                    val len = minOf(partSize, file.length() - offset)
                    val hash = MessageDigest.getInstance("SHA-256")
                    val buf = ByteArray(64 * 1024)
                    raf.seek(offset)
                    var left = len
                    while (left > 0) {
                        val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) throw IOException("Upload file shrank")
                        hash.update(buf, 0, n)
                        left -= n
                    }
                    val body = PartBody(file, offset, len)
                    val r = s.call("PUT", bucket, key, mapOf("partNumber" to number.toString(), "uploadId" to uploadId), body, SigV4.hex(hash.digest()))
                    etags += s.expect(r, name) { it.header("ETag") ?: throw VfsException("The server didn't confirm part $number") }
                    offset += len
                    number++
                }
            }
            val xml = buildString {
                append("<CompleteMultipartUpload>")
                etags.forEachIndexed { i, tag -> append("<Part><PartNumber>${i + 1}</PartNumber><ETag>${escape(tag)}</ETag></Part>") }
                append("</CompleteMultipartUpload>")
            }.toByteArray()
            val r = s.call("POST", bucket, key, mapOf("uploadId" to uploadId), xml.toRequestBody(XML), SigV4.hex(SigV4.sha256(xml)))
            val text = r.use { if (it.isSuccessful) it.body.string() else throw it.error(name) }
            if (text.contains("<Error>")) throw VfsException("The server couldn't finish uploading “$name”")
        } catch (e: Exception) {
            val _ = runCatching { s.call("DELETE", bucket, key, mapOf("uploadId" to uploadId)).close() }
            throw e
        }
    }

    /** One part of [file], streamed. */
    private class PartBody(private val file: File, private val offset: Long, private val length: Long) : RequestBody() {
        override fun contentType() = OCTET
        override fun contentLength() = length
        override fun writeTo(sink: BufferedSink) {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset)
                val buf = ByteArray(64 * 1024)
                var left = length
                while (left > 0) {
                    val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) throw IOException("Upload file shrank")
                    sink.write(buf, 0, n)
                    left -= n
                }
            }
        }
    }

    // ---- connection ----

    override fun testConnection(location: RemoteLocation, secret: Secret): RemoteLocation {
        val pins = mutableMapOf<TrustKind, String>()
        val trust = TrustCheck(location, trustPrompt) { kind, fp -> pins[kind] = fp }
        val s = build(location, secret, trust)
        try {
            val t = s.target(location.root)
            if (t.bucket == null) {
                s.expect(s.call("GET", null, ""), "buckets") { }
            } else {
                s.listPrefix(location.root, t.bucket, if (t.key.isEmpty()) "" else t.key.trimEnd('/') + "/", max = 1)
            }
        } finally {
            s.secretKey.fill(0)
        }
        return pins.entries.fold(location) { l, (k, fp) -> l.withPin(k, fp) }
    }

    override fun disconnect(locationId: String) {
        sessions.remove(locationId)?.secretKey?.fill(0)
    }

    override fun close() {
        sessions.values.forEach { it.secretKey.fill(0) }
        sessions.clear()
    }

    private companion object {
        val OCTET = "application/octet-stream".toMediaType()
        val XML = "application/xml".toMediaType()
        const val MAX_COPY = 5L * 1024 * 1024 * 1024

        val AMZ_DATE: ThreadLocal<SimpleDateFormat> = ThreadLocal.withInitial {
            SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
        }

        fun isoTime(s: String?): Long {
            if (s.isNullOrBlank()) return 0
            for (p in listOf("yyyy-MM-dd'T'HH:mm:ss.SSSX", "yyyy-MM-dd'T'HH:mm:ssX")) {
                SimpleDateFormat(p, Locale.ROOT).parse(s, ParsePosition(0))?.let { return it.time }
            }
            return 0
        }

        fun httpTime(s: String?): Long = s?.let {
            runCatching { SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(it)!!.time }.getOrNull()
        } ?: 0

        fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        /** Parsers that do not know a feature keep their defaults. */
        private fun DocumentBuilderFactory.trySetFeature(name: String, value: Boolean) {
            try {
                setFeature(name, value)
            } catch (_: ParserConfigurationException) {
            }
        }

        fun parse(input: InputStream): Document {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                isExpandEntityReferences = false
                // No DTDs or external entities (XXE).
                trySetFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                trySetFeature("http://xml.org/sax/features/external-general-entities", false)
            }
            return try {
                factory.newDocumentBuilder().parse(input)
            } catch (e: Exception) {
                throw VfsException("The server sent a reply that could not be read", e)
            }
        }

        fun Document.all(tag: String): List<Element> {
            val nodes = getElementsByTagName(tag)
            return (0 until nodes.length).map { nodes.item(it) as Element }
        }

        fun Element.text(tag: String): String? {
            val nodes = getElementsByTagName(tag)
            return if (nodes.length == 0) null else nodes.item(0).textContent
        }

        fun Document.text(tag: String): String? = documentElement?.let { if (it.tagName == tag) it.textContent else it.text(tag) }
    }
}
