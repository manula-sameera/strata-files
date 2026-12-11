package dev.strata.files.server.http

import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLEncoder
import java.security.MessageDigest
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

/**
 * Read-only HTTP server that lets a browser on the same Wi-Fi browse and download one folder.
 *
 * Safeguards (docs/SECURITY.md, the CVE-2019-6447 lesson): it binds to one given address, every URL
 * must start with a random per-session token (anything else is a plain 404), only GET and HEAD exist,
 * paths can't leave [root] (`..`, encoded slashes and symlinks are refused after canonicalisation),
 * dot-files are hidden, and responses forbid scripts.
 */
class HttpShareServer(
    private val bindAddress: InetAddress,
    private val root: File,
    val token: String = newToken(),
    private val port: Int = 0,
    private val showHidden: Boolean = false,
    /**
     * When set, only this one file directly inside [root] is served and folder listings are refused.
     * Used for casting, so a TV gets exactly the file it plays and nothing else.
     */
    private val onlyFile: String? = null,
) {
    init {
        require(!bindAddress.isAnyLocalAddress) { "bind to one interface, not all of them" }
        require(token.length >= 16) { "token too short" }
    }

    private var socket: ServerSocket? = null
    private var pool: ExecutorService? = null
    private val canonicalRoot: File = root.canonicalFile
    private val active = AtomicInteger(0)
    private val lastActivity = AtomicLong(System.currentTimeMillis())

    /** Requests being served right now. */
    val activeRequests: Int get() = active.get()
    val lastActivityMillis: Long get() = lastActivity.get()
    val isRunning: Boolean get() = socket?.isClosed == false
    /** Port actually bound, after [start]. */
    var boundPort: Int = 0
        private set

    /** Full URL to give the user, e.g. `http://192.168.1.24:41234/Kx9.../`. */
    val url: String get() = "http://${hostLiteral()}:$boundPort/$token/"

    private fun hostLiteral() = bindAddress.hostAddress.let { if (':' in it) "[${it.substringBefore('%')}]" else it }

    @Synchronized
    fun start(): Int {
        check(socket == null) { "already started" }
        if (!canonicalRoot.isDirectory) throw IOException("Shared folder not found")
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(bindAddress, port), 16)
        socket = s
        boundPort = s.localPort
        val workers = Executors.newFixedThreadPool(MAX_CLIENTS) { r -> Thread(r, "strata-http").apply { isDaemon = true } }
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
        }, "strata-http-accept").apply { isDaemon = true }.start()
        lastActivity.set(System.currentTimeMillis())
        return boundPort
    }

    @Synchronized
    fun stop() {
        runCatching { socket?.close() }
        socket = null
        pool?.shutdownNow()
        pool = null
    }

    // ---- request handling ----

    private class Request(val method: String, val target: String, val headers: Map<String, String>)

    private fun handle(client: Socket) {
        active.incrementAndGet()
        lastActivity.set(System.currentTimeMillis())
        try {
            client.soTimeout = 30_000
            client.use { sock ->
                val out = BufferedOutputStream(sock.getOutputStream(), 64 * 1024)
                val request = readRequest(sock.getInputStream())
                if (request == null) {
                    respondText(out, 400, "Bad request", head = false)
                } else {
                    serve(request, out)
                }
                out.flush()
            }
        } catch (_: SocketException) {
            // Client went away mid-transfer.
        } catch (_: IOException) {
        } finally {
            active.decrementAndGet()
            lastActivity.set(System.currentTimeMillis())
        }
    }

    /** Reads the request line and headers (at most 16 KB). */
    private fun readRequest(input: InputStream): Request? {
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

    private fun serve(req: Request, out: OutputStream) {
        val head = req.method == "HEAD"
        if (req.method != "GET" && !head) {
            respondText(out, 405, "Only downloads are allowed", head, extra = mapOf("Allow" to "GET, HEAD"))
            return
        }
        val pathPart = req.target.substringBefore('?')
        val query = req.target.substringAfter('?', "")
        val segments = pathPart.split('/').drop(1) // leading ""
        // Token check first, in constant time; anything without it looks like nothing is here.
        val given = segments.firstOrNull().orEmpty()
        if (!MessageDigest.isEqual(given.toByteArray(), token.toByteArray())) {
            respondText(out, 404, "Not found", head)
            return
        }
        val rest = segments.drop(1)
        val trailingSlash = pathPart.endsWith("/")
        val names = rest.filter { it.isNotEmpty() }.map { decode(it) ?: return respondText(out, 400, "Bad request", head) }
        if (names.any { it == "." || it == ".." || '/' in it || '\\' in it || '\u0000' in it || (!showHidden && it.startsWith(".")) }) {
            respondText(out, 404, "Not found", head)
            return
        }
        if (onlyFile != null && names != listOf(onlyFile)) {
            respondText(out, 404, "Not found", head)
            return
        }
        val file = names.fold(canonicalRoot) { dir, n -> File(dir, n) }
        val canonical = runCatching { file.canonicalFile }.getOrNull()
        val inside = canonical != null && (canonical == canonicalRoot || canonical.path.startsWith(canonicalRoot.path + File.separator))
        if (!inside || !canonical!!.exists()) {
            respondText(out, 404, "Not found", head)
            return
        }
        if (canonical.isDirectory) {
            if (!trailingSlash && names.isNotEmpty()) {
                respond(out, 301, "text/plain; charset=utf-8", 0, head = true, extra = mapOf("Location" to "$pathPart/"))
                return
            }
            val html = listing(names, canonical).toByteArray(Charsets.UTF_8)
            respond(out, 200, "text/html; charset=utf-8", html.size.toLong(), head, extra = PAGE_HEADERS) { it.write(html) }
        } else {
            sendFile(out, canonical, req.headers["range"], head, download = query.split('&').contains("download"))
        }
    }

    private fun sendFile(out: OutputStream, file: File, range: String?, head: Boolean, download: Boolean) {
        val length = file.length()
        var start = 0L
        var end = length - 1
        var status = 200
        if (range != null && length > 0) {
            val m = Regex("""bytes=(\d*)-(\d*)""").matchEntire(range.trim())
            if (m != null && (m.groupValues[1].isNotEmpty() || m.groupValues[2].isNotEmpty())) {
                if (m.groupValues[1].isEmpty()) {
                    start = (length - m.groupValues[2].toLong()).coerceAtLeast(0)
                } else {
                    start = m.groupValues[1].toLong()
                    if (m.groupValues[2].isNotEmpty()) end = minOf(m.groupValues[2].toLong(), length - 1)
                }
                if (start > end || start >= length) {
                    respond(out, 416, "text/plain", 0, head = true, extra = mapOf("Content-Range" to "bytes */$length"))
                    return
                }
                status = 206
            }
        }
        val count = if (length == 0L) 0L else end - start + 1
        val extra = linkedMapOf(
            "Accept-Ranges" to "bytes",
            "Last-Modified" to httpDate(file.lastModified()),
            // A shared .html file must not run scripts in this origin.
            "Content-Security-Policy" to "sandbox",
            "Content-Disposition" to "${if (download) "attachment" else "inline"}; filename*=UTF-8''${encode(file.name)}",
        )
        if (status == 206) extra["Content-Range"] = "bytes $start-$end/$length"
        respond(out, status, mimeOf(file.name), count, head, extra) { o ->
            file.inputStream().use { input ->
                // skipNBytes needs Android 13+; loop instead.
                var skip = start
                while (skip > 0) {
                    val n = input.skip(skip)
                    if (n <= 0) throw IOException("file changed while sending")
                    skip -= n
                }
                val buf = ByteArray(64 * 1024)
                var left = count
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) break
                    o.write(buf, 0, n)
                    left -= n
                    lastActivity.set(System.currentTimeMillis())
                }
            }
        }
    }

    private fun respondText(out: OutputStream, status: Int, text: String, head: Boolean, extra: Map<String, String> = emptyMap()) {
        val body = text.toByteArray(Charsets.UTF_8)
        respond(out, status, "text/plain; charset=utf-8", body.size.toLong(), head, extra) { it.write(body) }
    }

    private fun respond(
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
        sb.append("Content-Length: ").append(length).append("\r\n")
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

    private fun listing(names: List<String>, dir: File): String {
        val title = if (names.isEmpty()) root.name.ifEmpty { "Shared folder" } else names.last()
        val children = (dir.listFiles() ?: emptyArray())
            .filter { showHidden || !it.name.startsWith(".") }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">")
        sb.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>").append(esc(title)).append("</title>")
        sb.append("<style>body{font-family:system-ui,sans-serif;margin:0 auto;max-width:860px;padding:16px;color:#191c20;background:#f8f9ff}")
        sb.append("h1{font-size:22px;margin:8px 0 16px}a{color:#3a5f90;text-decoration:none}a:hover{text-decoration:underline}")
        sb.append("table{width:100%;border-collapse:collapse;background:#fff;border-radius:16px;overflow:hidden}")
        sb.append("td{padding:10px 14px;border-top:1px solid #eceef4;font-size:15px}td.n{word-break:break-all}td.s,td.d{color:#43474e;white-space:nowrap;font-size:13px}")
        sb.append("@media(prefers-color-scheme:dark){body{background:#111418;color:#e1e2e8}table{background:#1d2024}td{border-color:#2b2f34}a{color:#a4c9fe}td.s,td.d{color:#c3c6cf}}")
        sb.append("</style></head><body>")
        sb.append("<h1>").append(esc(title)).append("</h1><table>")
        if (names.isNotEmpty()) sb.append("<tr><td class=\"n\"><a href=\"../\">⬑ Up</a></td><td class=\"s\"></td><td class=\"d\"></td></tr>")
        for (f in children) {
            val href = encode(f.name) + if (f.isDirectory) "/" else ""
            sb.append("<tr><td class=\"n\"><a href=\"").append(href).append("\">")
            sb.append(if (f.isDirectory) "📁 " else "").append(esc(f.name)).append("</a></td>")
            sb.append("<td class=\"s\">").append(if (f.isDirectory) "" else humanSize(f.length())).append("</td>")
            sb.append("<td class=\"d\">").append(if (f.isDirectory) "" else "<a href=\"$href?download\">Download</a>").append("</td></tr>")
        }
        if (children.isEmpty()) sb.append("<tr><td class=\"n\">This folder is empty</td><td></td><td></td></tr>")
        sb.append("</table><p style=\"color:#74777f;font-size:12px\">Shared from Strata Files · read-only</p></body></html>")
        return sb.toString()
    }

    companion object {
        const val MAX_CLIENTS = 8
        private val random = SecureRandom()

        /** 128 random bits, URL-safe. */
        fun newToken(): String {
            val bytes = ByteArray(16).also(random::nextBytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        private val PAGE_HEADERS = mapOf("Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; img-src 'self'")

        private val REASONS = mapOf(
            200 to "OK", 206 to "Partial Content", 301 to "Moved Permanently", 400 to "Bad Request",
            404 to "Not Found", 405 to "Method Not Allowed", 416 to "Range Not Satisfiable",
        )

        private val MIME = mapOf(
            "html" to "text/html", "htm" to "text/html", "txt" to "text/plain; charset=utf-8", "md" to "text/plain; charset=utf-8",
            "css" to "text/css", "js" to "text/javascript", "json" to "application/json", "xml" to "application/xml",
            "pdf" to "application/pdf", "zip" to "application/zip", "7z" to "application/x-7z-compressed",
            "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif", "webp" to "image/webp",
            "heic" to "image/heic", "svg" to "image/svg+xml", "mp4" to "video/mp4", "webm" to "video/webm", "mkv" to "video/x-matroska",
            "mov" to "video/quicktime", "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "ogg" to "audio/ogg", "flac" to "audio/flac",
            "wav" to "audio/wav", "apk" to "application/vnd.android.package-archive",
        )

        fun mimeOf(name: String): String = MIME[name.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"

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

        private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

        private fun humanSize(b: Long): String {
            if (b < 1024) return "$b B"
            val units = listOf("KB", "MB", "GB", "TB")
            var v = b / 1024.0
            var u = 0
            while (v >= 1024 && u < units.lastIndex) { v /= 1024; u++ }
            return String.format(Locale.ROOT, "%.1f %s", v, units[u])
        }

        private fun httpDate(ms: Long): String = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("GMT") }.format(Date(ms))
    }
}
