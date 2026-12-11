package dev.strata.files.server.http

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLEncoder
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import dev.strata.files.vfs.bestEffort

/**
 * Small read-only HTTP/1.1 server shared by the folder share and the media stream server: binds one address,
 * serves a fixed number of clients on daemon threads, one request per connection, GET and HEAD only.
 * Subclasses check the token in the URL and write the response.
 */
abstract class TokenHttpServer(
    protected val bindAddress: InetAddress,
    private val port: Int,
    private val maxClients: Int,
    private val threadName: String,
) {
    init {
        require(!bindAddress.isAnyLocalAddress) { "bind to one interface, not all of them" }
    }

    private var socket: ServerSocket? = null
    private var pool: ExecutorService? = null
    private val active = AtomicInteger(0)
    private val lastActivity = AtomicLong(System.currentTimeMillis())

    /** Requests being served right now. */
    val activeRequests: Int get() = active.get()
    val lastActivityMillis: Long get() = lastActivity.get()
    val isRunning: Boolean get() = socket?.isClosed == false

    /** Port actually bound, after [start]. */
    var boundPort: Int = 0
        private set

    protected val origin: String get() = "http://${hostLiteral()}:$boundPort"

    private fun hostLiteral() = bindAddress.hostAddress.let { if (':' in it) "[${it.substringBefore('%')}]" else it }

    /** Called before binding; throw to refuse to start. */
    protected open fun checkStart() {}

    @Synchronized
    fun start(): Int {
        check(socket == null) { "already started" }
        checkStart()
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(bindAddress, port), 16)
        socket = s
        boundPort = s.localPort
        val workers = Executors.newFixedThreadPool(maxClients) { r -> Thread(r, threadName).apply { isDaemon = true } }
        pool = workers
        Thread({
            while (!s.isClosed) {
                val client = try {
                    s.accept()
                } catch (_: IOException) {
                    break
                }
                try {
                    workers.execute { handle(client) }
                } catch (_: Exception) {
                    client.close()
                }
            }
        }, "$threadName-accept").apply { isDaemon = true }.start()
        touch()
        return boundPort
    }

    @Synchronized
    fun stop() {
        bestEffort { socket?.close() }
        socket = null
        pool?.shutdownNow()
        pool = null
    }

    protected fun touch() = lastActivity.set(System.currentTimeMillis())

    class Request(val method: String, val target: String, val headers: Map<String, String>) {
        val isHead: Boolean get() = method == "HEAD"
        val path: String get() = target.substringBefore('?')
        val query: String get() = target.substringAfter('?', "")
    }

    /** Writes the response for one request. Only GET and HEAD reach it. */
    protected abstract fun serve(req: Request, out: OutputStream)

    private fun handle(client: Socket) {
        active.incrementAndGet()
        touch()
        try {
            client.soTimeout = 30_000
            client.use { sock ->
                val out = BufferedOutputStream(sock.getOutputStream(), 64 * 1024)
                val request = readRequest(sock.getInputStream())
                when {
                    request == null -> respondText(out, 400, "Bad request", head = false)
                    request.method != "GET" && !request.isHead ->
                        respondText(out, 405, "Only downloads are allowed", request.isHead, extra = mapOf("Allow" to "GET, HEAD"))
                    else -> serve(request, out)
                }
                out.flush()
            }
        } catch (_: SocketException) {
            // Client went away mid-transfer.
        } catch (_: IOException) {
        } finally {
            active.decrementAndGet()
            touch()
        }
    }

    protected fun respondText(out: OutputStream, status: Int, text: String, head: Boolean, extra: Map<String, String> = emptyMap()) {
        val body = text.toByteArray(Charsets.UTF_8)
        respond(out, status, "text/plain; charset=utf-8", body.size.toLong(), head, extra) { it.write(body) }
    }

    /** Writes status and headers, then [body] unless [head]. A negative [length] sends no Content-Length. */
    protected fun respond(
        out: OutputStream,
        status: Int,
        type: String,
        length: Long,
        head: Boolean,
        extra: Map<String, String> = emptyMap(),
        body: (OutputStream) -> Unit = {},
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(REASONS[status] ?: "OK").append("\r\n")
        sb.append("Content-Type: ").append(type).append("\r\n")
        if (length >= 0) sb.append("Content-Length: ").append(length).append("\r\n")
        sb.append("Connection: close\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        sb.append("Referrer-Policy: no-referrer\r\n")
        sb.append("X-Frame-Options: DENY\r\n")
        extra.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (!head) body(out)
    }

    /**
     * Sends [length] bytes (or until the end when unknown, -1) as one file, honouring a `Range` header.
     * [open] gets the start offset and returns the stream positioned there.
     */
    protected fun sendContent(
        out: OutputStream,
        req: Request,
        name: String,
        type: String,
        length: Long,
        modified: Long,
        download: Boolean,
        open: (offset: Long) -> InputStream,
    ) {
        val range = if (length > 0) parseRange(req.headers["range"], length) else ByteRange.Full
        if (range is ByteRange.Unsatisfiable) {
            respond(out, 416, "text/plain", 0, head = true, extra = mapOf("Content-Range" to "bytes */$length"))
            return
        }
        val start = (range as? ByteRange.Part)?.start ?: 0L
        val end = (range as? ByteRange.Part)?.end ?: (length - 1)
        val count = if (length < 0) -1L else if (length == 0L) 0L else end - start + 1
        val extra = linkedMapOf(
            "Content-Security-Policy" to "sandbox",
            "Content-Disposition" to "${if (download) "attachment" else "inline"}; filename*=UTF-8''${encode(name)}",
        )
        if (length >= 0) extra["Accept-Ranges"] = "bytes"
        if (modified > 0) extra["Last-Modified"] = httpDate(modified)
        if (range is ByteRange.Part) extra["Content-Range"] = "bytes $start-$end/$length"
        // Open before the status line so a failure can still become a 404.
        val input = if (req.isHead || count == 0L) null else open(start)
        input.use {
            respond(out, if (range is ByteRange.Part) 206 else 200, type, count, req.isHead, extra) { o ->
                if (input != null) copy(input, o, count)
            }
        }
    }

    private fun copy(input: InputStream, out: OutputStream, count: Long) {
        val buf = ByteArray(64 * 1024)
        var left = if (count < 0) Long.MAX_VALUE else count
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            left -= n
            touch()
        }
    }

    sealed interface ByteRange {
        data object Full : ByteRange
        data class Part(val start: Long, val end: Long) : ByteRange
        data object Unsatisfiable : ByteRange
    }

    companion object {
        private val random = SecureRandom()

        /** 128 random bits, URL-safe. */
        fun newToken(): String {
            val bytes = ByteArray(16).also(random::nextBytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        private val REASONS = mapOf(
            200 to "OK", 206 to "Partial Content", 301 to "Moved Permanently", 400 to "Bad Request",
            404 to "Not Found", 405 to "Method Not Allowed", 416 to "Range Not Satisfiable", 502 to "Bad Gateway",
        )

        /** Reads the request line and headers (at most 16 KB). */
        fun readRequest(input: InputStream): Request? {
            val lines = mutableListOf<String>()
            val line = StringBuilder()
            var total = 0
            while (true) {
                val b = input.read()
                if (b < 0) return null
                if (++total > 16 * 1024) return null
                if (b == '\n'.code) {
                    val l = line.toString().trimEnd('\r')
                    if (l.isEmpty()) break
                    lines += l
                    line.setLength(0)
                } else {
                    line.append(b.toChar())
                }
            }
            val parts = lines.firstOrNull()?.split(' ') ?: return null
            if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) return null
            val headers = lines.drop(1).mapNotNull { h ->
                val i = h.indexOf(':')
                if (i <= 0) null else h.substring(0, i).trim().lowercase() to h.substring(i + 1).trim()
            }.toMap()
            return Request(parts[0], parts[1], headers)
        }

        /** One `bytes=` range of a file of [length] bytes; anything else (several ranges, junk) is the whole file. */
        fun parseRange(header: String?, length: Long): ByteRange {
            if (header == null || length <= 0) return ByteRange.Full
            val m = Regex("""bytes=(\d*)-(\d*)""").matchEntire(header.trim()) ?: return ByteRange.Full
            val (a, b) = m.destructured
            if (a.isEmpty() && b.isEmpty()) return ByteRange.Full
            val start: Long
            var end = length - 1
            if (a.isEmpty()) {
                val suffix = b.toLongOrNull() ?: return ByteRange.Full
                if (suffix == 0L) return ByteRange.Unsatisfiable
                start = (length - suffix).coerceAtLeast(0)
            } else {
                start = a.toLongOrNull() ?: return ByteRange.Full
                if (b.isNotEmpty()) end = minOf(b.toLongOrNull() ?: return ByteRange.Full, length - 1)
            }
            if (start > end || start >= length) return ByteRange.Unsatisfiable
            return ByteRange.Part(start, end)
        }

        /** Percent-decodes one path segment as UTF-8; null when malformed. An encoded `/` stays a `/` and is then refused. */
        fun decode(segment: String): String? {
            val bytes = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < segment.length) {
                val ch = segment[i]
                if (ch == '%') {
                    if (i + 2 >= segment.length) return null
                    val v = segment.substring(i + 1, i + 3).toIntOrNull(16) ?: return null
                    bytes.write(v)
                    i += 3
                } else {
                    bytes.write(ch.toString().toByteArray(Charsets.UTF_8))
                    i++
                }
            }
            return String(bytes.toByteArray(), Charsets.UTF_8)
        }

        fun encode(name: String): String = URLEncoder.encode(name, "UTF-8").replace("+", "%20")

        fun httpDate(ms: Long): String = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("GMT") }.format(Date(ms))

        private val MIME = mapOf(
            "html" to "text/html", "htm" to "text/html", "txt" to "text/plain; charset=utf-8", "md" to "text/plain; charset=utf-8",
            "css" to "text/css", "js" to "text/javascript", "json" to "application/json", "xml" to "application/xml",
            "pdf" to "application/pdf", "zip" to "application/zip", "7z" to "application/x-7z-compressed",
            "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif", "webp" to "image/webp",
            "heic" to "image/heic", "svg" to "image/svg+xml", "mp4" to "video/mp4", "m4v" to "video/mp4", "webm" to "video/webm",
            "mkv" to "video/x-matroska", "mov" to "video/quicktime", "avi" to "video/x-msvideo", "ts" to "video/mp2t",
            "3gp" to "video/3gpp", "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "ogg" to "audio/ogg",
            "opus" to "audio/ogg", "flac" to "audio/flac", "wav" to "audio/wav", "apk" to "application/vnd.android.package-archive",
        )

        fun mimeOf(name: String): String = MIME[name.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"
    }
}
