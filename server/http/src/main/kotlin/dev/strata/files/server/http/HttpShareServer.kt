package dev.strata.files.server.http

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Locale

/**
 * Read-only HTTP server that lets a browser on the same Wi-Fi browse and download one folder.
 *
 * Safeguards (docs/SECURITY.md, the CVE-2019-6447 lesson): it binds to one given address, every URL
 * must start with a random per-session token (anything else is a plain 404), only GET and HEAD exist,
 * paths can't leave [root] (`..`, encoded slashes and symlinks are refused after canonicalisation),
 * dot-files are hidden, and responses forbid scripts.
 */
class HttpShareServer(
    bindAddress: InetAddress,
    private val root: File,
    val token: String = newToken(),
    port: Int = 0,
    private val showHidden: Boolean = false,
) : TokenHttpServer(bindAddress, port, MAX_CLIENTS, "strata-http") {
    init {
        require(token.length >= 16) { "token too short" }
    }

    private val canonicalRoot: File = root.canonicalFile

    /** Full URL to give the user, e.g. `http://192.168.1.24:41234/Kx9.../`. */
    val url: String get() = "$origin/$token/"

    override fun checkStart() {
        if (!canonicalRoot.isDirectory) throw IOException("Shared folder not found")
    }

    override fun serve(req: Request, out: OutputStream) {
        val head = req.isHead
        val pathPart = req.path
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
            val download = req.query.split('&').contains("download")
            sendContent(out, req, canonical.name, mimeOf(canonical.name), canonical.length(), canonical.lastModified(), download) { offset ->
                canonical.inputStream().also { if (offset > 0) it.channel.position(offset) }
            }
        }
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

        private val PAGE_HEADERS = mapOf("Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; img-src 'self'")

        private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

        private fun humanSize(b: Long): String {
            if (b < 1024) return "$b B"
            val units = listOf("KB", "MB", "GB", "TB")
            var v = b / 1024.0
            var u = 0
            while (v >= 1024 && u < units.lastIndex) { v /= 1024; u++ }
            return String.format(Locale.ROOT, "%.1f %s", v, units[u])
        }
    }
}
