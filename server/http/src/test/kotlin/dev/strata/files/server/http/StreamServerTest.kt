package dev.strata.files.server.http

import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI

class StreamServerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fs = LocalFileSystem()
    private lateinit var server: StreamServer
    private lateinit var file: File
    private val loopback = InetAddress.getByName("127.0.0.1")

    @Before
    fun start() {
        file = tmp.newFile("clip é.mp4").apply { writeBytes(ByteArray(5000) { (it % 251).toByte() }) }
        server = StreamServer(loopback, Vfs(listOf(fs)))
        server.start()
    }

    @After
    fun stop() = server.stop()

    private fun entry(f: File) = fs.stat(VfsPath.local(f.absolutePath))!!

    private class Reply(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    private fun get(url: String, method: String = "GET", range: String? = null): Reply {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        c.requestMethod = method
        if (range != null) c.setRequestProperty("Range", range)
        val status = c.responseCode
        val body = (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        val headers = c.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.first() }
        c.disconnect()
        return Reply(status, headers, body)
    }

    @Test
    fun servesPublishedFilesWithRanges() {
        val url = server.publish(entry(file))
        assertTrue(url.startsWith("http://127.0.0.1:${server.boundPort}/"))
        assertTrue(url.endsWith("/clip%20%C3%A9.mp4"))

        val all = get(url)
        assertEquals(200, all.status)
        assertEquals("video/mp4", all.headers["content-type"])
        assertEquals("bytes", all.headers["accept-ranges"])
        assertEquals(file.readBytes().toList(), all.body.toList())

        val part = get(url, range = "bytes=4000-")
        assertEquals(206, part.status)
        assertEquals("bytes 4000-4999/5000", part.headers["content-range"])
        assertEquals(file.readBytes().copyOfRange(4000, 5000).toList(), part.body.toList())

        val tail = get(url, range = "bytes=-10")
        assertEquals(file.readBytes().copyOfRange(4990, 5000).toList(), tail.body.toList())
        assertEquals(416, get(url, range = "bytes=6000-").status)

        val head = get(url, method = "HEAD")
        assertEquals(200, head.status)
        assertEquals("5000", head.headers["content-length"])
        assertEquals(0, head.body.size)
        assertEquals(405, get(url, method = "POST").status)
    }

    @Test
    fun onlyPublishedFilesAreReachable() {
        val url = server.publish(entry(file))
        val other = server.publish(entry(file))
        assertNotEquals(url, other)
        val origin = "http://127.0.0.1:${server.boundPort}"
        assertEquals(404, get("$origin/").status)
        assertEquals(404, get("$origin/clip.mp4").status)
        assertEquals(404, get("$origin/${TokenHttpServer.newToken()}/x.mp4").status)
        server.withdraw(url)
        assertEquals(404, get(url).status)
        assertEquals(200, get(other).status)
        server.withdrawAll()
        assertEquals(404, get(other).status)
        assertEquals(0, server.published)
    }

    @Test
    fun unknownSizeIsLookedUp() {
        val url = server.publish(entry(file).copy(size = -1))
        val part = get(url, range = "bytes=10-19")
        assertEquals(206, part.status)
        assertEquals("bytes 10-19/5000", part.headers["content-range"])
        val gone = server.publish(entry(file).copy(path = VfsPath.local(File(tmp.root, "nope.mp3").absolutePath), size = -1))
        assertEquals(502, get(gone).status)
    }

    @Test
    fun unreadableFileIsAnErrorNotAHang() {
        val url = server.publish(entry(file))
        file.delete()
        assertEquals(502, get(url).status)
    }

    @Test
    fun refusesFoldersAndAllInterfaces() {
        assertThrows(IllegalArgumentException::class.java) { server.publish(entry(tmp.root)) }
        assertThrows(IllegalArgumentException::class.java) { StreamServer(InetAddress.getByName("0.0.0.0"), Vfs(emptyList())) }
        val stopped = StreamServer(loopback, Vfs(listOf(fs)))
        assertThrows(IllegalStateException::class.java) { stopped.publish(entry(file)) }
    }
}
