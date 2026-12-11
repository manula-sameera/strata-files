package dev.strata.files.server.http

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files

class HttpShareServerTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var root: File
    private lateinit var server: HttpShareServer
    private val loopback = InetAddress.getByName("127.0.0.1")

    private class Reply(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        val text get() = body.decodeToString()
    }

    @Before
    fun start() {
        root = tmp.newFolder("shared")
        File(root, "Holiday photos").mkdirs()
        File(root, "Holiday photos/beach é.jpg").writeBytes(ByteArray(1000) { it.toByte() })
        File(root, "notes.txt").writeText("hello share")
        File(root, ".hidden").writeText("no")
        File(root, "page.html").writeText("<script>alert(1)</script>")
        File(tmp.root, "outside.txt").writeText("secret")
        Files.createSymbolicLink(File(root, "escape").toPath(), tmp.root.toPath())
        server = HttpShareServer(loopback, root)
        server.start()
    }

    @After
    fun stop() = server.stop()

    /** Raw HTTP so the exact bytes of the request line are under the test's control. */
    private fun get(target: String, method: String = "GET", headers: Map<String, String> = emptyMap()): Reply {
        Socket(loopback, server.boundPort).use { s ->
            val req = buildString {
                append("$method $target HTTP/1.1\r\nHost: x\r\n")
                headers.forEach { (k, v) -> append("$k: $v\r\n") }
                append("\r\n")
            }
            s.getOutputStream().write(req.toByteArray())
            val raw = s.getInputStream().readBytes()
            val split = raw.indexOfSequence("\r\n\r\n".toByteArray())
            val head = String(raw, 0, split, Charsets.ISO_8859_1).split("\r\n")
            val status = head[0].split(' ')[1].toInt()
            val hs = head.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            return Reply(status, hs, raw.copyOfRange(split + 4, raw.size))
        }
    }

    private fun ByteArray.indexOfSequence(seq: ByteArray): Int {
        outer@ for (i in 0..size - seq.size) {
            for (j in seq.indices) if (this[i + j] != seq[j]) continue@outer
            return i
        }
        return -1
    }

    private val t get() = server.token

    @Test
    fun listingAndDownloadWithToken() {
        assertTrue(server.url.startsWith("http://127.0.0.1:${server.boundPort}/$t/"))
        val page = get("/$t/")
        assertEquals(200, page.status)
        assertTrue(page.text.contains("Holiday photos"))
        assertTrue(page.text.contains("notes.txt"))
        assertFalse(page.text.contains(".hidden"))
        assertTrue(page.headers.getValue("content-security-policy").startsWith("default-src 'none'"))
        assertEquals("no-store", page.headers["cache-control"])

        val sub = get("/$t/Holiday%20photos/")
        assertTrue(sub.text.contains("beach%20%C3%A9.jpg"))
        assertEquals(301, get("/$t/Holiday%20photos").status)

        val file = get("/$t/Holiday%20photos/beach%20%C3%A9.jpg")
        assertEquals(200, file.status)
        assertEquals("image/jpeg", file.headers["content-type"])
        assertEquals(1000, file.body.size)
        assertEquals("sandbox", file.headers["content-security-policy"])
        assertTrue(get("/$t/notes.txt?download").headers.getValue("content-disposition").startsWith("attachment"))

        // HTML in the share can't run scripts.
        assertEquals("sandbox", get("/$t/page.html").headers["content-security-policy"])
    }

    @Test
    fun everythingWithoutTheTokenIsNotFound() {
        assertEquals(404, get("/").status)
        assertEquals(404, get("/notes.txt").status)
        assertEquals(404, get("/${t.dropLast(1)}x/").status)
        assertEquals(404, get("/${t}x/").status)
        assertEquals(404, get("/../$t/").status)
    }

    @Test
    fun cannotLeaveTheSharedFolder() {
        assertEquals(404, get("/$t/../outside.txt").status)
        assertEquals(404, get("/$t/%2e%2e/outside.txt").status)
        assertEquals(404, get("/$t/Holiday%20photos%2f..%2f..%2foutside.txt").status)
        assertEquals(404, get("/$t/..%5coutside.txt").status)
        assertEquals(404, get("/$t/escape/outside.txt").status) // symlink pointing outside
        assertEquals(404, get("/$t/.hidden").status)
        assertEquals(400, get("/$t/%zz").status)
    }

    @Test
    fun methodsAndRanges() {
        assertEquals(405, get("/$t/notes.txt", method = "PUT").status)
        assertEquals(405, get("/$t/notes.txt", method = "DELETE").status)
        val head = get("/$t/notes.txt", method = "HEAD")
        assertEquals(200, head.status)
        assertEquals("11", head.headers["content-length"])
        assertEquals(0, head.body.size)

        val part = get("/$t/notes.txt", headers = mapOf("Range" to "bytes=6-"))
        assertEquals(206, part.status)
        assertEquals("share", part.text)
        assertEquals("bytes 6-10/11", part.headers["content-range"])
        assertEquals("hello", get("/$t/notes.txt", headers = mapOf("Range" to "bytes=0-4")).text)
        assertEquals("are", get("/$t/notes.txt", headers = mapOf("Range" to "bytes=-3")).text)
        assertEquals(416, get("/$t/notes.txt", headers = mapOf("Range" to "bytes=50-")).status)
    }

    @Test
    fun safeConstruction() {
        assertThrows(IllegalArgumentException::class.java) { HttpShareServer(InetAddress.getByName("0.0.0.0"), root) }
        assertThrows(IllegalArgumentException::class.java) { HttpShareServer(loopback, root, token = "short") }
        assertNotEquals(HttpShareServer.newToken(), HttpShareServer.newToken())
        assertEquals(22, HttpShareServer.newToken().length)
        server.stop()
        assertFalse(server.isRunning)
    }
}
