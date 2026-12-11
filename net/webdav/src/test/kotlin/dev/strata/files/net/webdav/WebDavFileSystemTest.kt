package dev.strata.files.net.webdav

import dev.strata.files.net.LocationRegistry
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteLocation
import dev.strata.files.net.Secret
import dev.strata.files.net.TrustKind
import dev.strata.files.net.TrustPrompt
import dev.strata.files.vfs.ConflictResolver
import dev.strata.files.vfs.FileOperations
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class WebDavFileSystemTest {
    @get:Rule val tmp = TemporaryFolder()

    private val base = "/remote.php/dav/files/alice"
    private val dav = FakeDavServer(base, "alice", "pässword")
    private val server = MockWebServer()
    private val locations = mutableMapOf<String, RemoteLocation>()
    private val registry = object : LocationRegistry {
        override fun location(id: String) = locations[id]
        override fun secret(id: String) = Secret(password = (if (id == "bad") "nope" else "pässword").toCharArray())
        override fun rememberPin(id: String, kind: TrustKind, fingerprint: String) {}
    }
    private lateinit var fs: WebDavFileSystem

    @Before
    fun setUp() {
        server.dispatcher = dav
        server.start()
        val loc = RemoteLocation("nc", Protocol.WEBDAV, "Cloud", server.hostName, server.port, path = base, username = "alice", webdavHttps = false)
        locations["nc"] = loc
        locations["bad"] = loc.copy(id = "bad")
        fs = WebDavFileSystem(registry, TrustPrompt.REJECT, timeoutMs = 5000)
    }

    @After
    fun tearDown() {
        fs.close()
        server.close()
    }

    private fun p(path: String, id: String = "nc") = VfsPath("webdav", id, path)

    @Test
    fun operations() {
        fs.createDirectory(p("/Photos 2024"))
        assertThrows(VfsException::class.java) { fs.createDirectory(p("/Photos 2024")) }
        fs.openOutput(p("/Photos 2024/ünï cödé #1.txt")).use { it.write("hello dav".toByteArray()) }
        assertEquals("hello dav", String(dav.nodes.getValue("$base/Photos 2024/ünï cödé #1.txt").data))

        val listing = fs.list(p("/Photos 2024"))
        assertEquals(listOf("ünï cödé #1.txt"), listing.map { it.name })
        assertEquals(9L, listing.single().size)
        assertEquals(1_700_000_000_000L, listing.single().lastModified)
        assertTrue(fs.list(p("/")).single().isDirectory)

        assertEquals("hello dav", fs.openInput(p("/Photos 2024/ünï cödé #1.txt")).use { it.readBytes().decodeToString() })
        assertEquals("dav", fs.openInput(p("/Photos 2024/ünï cödé #1.txt"), 6).use { it.readBytes().decodeToString() })
        assertTrue(fs.stat(p("/Photos 2024"))!!.isDirectory)
        assertNull(fs.stat(p("/missing")))

        fs.createFile(p("/empty.txt"))
        assertThrows(VfsException::class.java) { fs.createFile(p("/empty.txt")) }
        assertEquals(p("/renamed.txt"), fs.rename(p("/empty.txt"), "renamed.txt"))
        assertThrows(VfsException::class.java) { fs.rename(p("/renamed.txt"), "Photos 2024") }
        assertTrue(fs.renameTo(p("/renamed.txt"), p("/Photos 2024/renamed.txt")))
        assertFalse(fs.renameTo(p("/Photos 2024/renamed.txt"), p("/Photos 2024/ünï cödé #1.txt")))
        // Folders move with their contents.
        fs.createDirectory(p("/Archive"))
        assertTrue(fs.renameTo(p("/Photos 2024"), p("/Archive/Photos 2024")))
        assertEquals(2, fs.list(p("/Archive/Photos 2024")).size)

        fs.delete(p("/Archive"), recursive = true)
        assertTrue(fs.list(p("/")).isEmpty())
        assertThrows(VfsException::class.java) { fs.openOutput(p("/x.txt"), append = true) }
    }

    @Test
    fun largeStreamedUploadAndCopy() = runBlocking {
        val ops = FileOperations(Vfs(listOf(LocalFileSystem(), fs)))
        val src = tmp.newFolder("src")
        File(src, "d/e").mkdirs()
        val big = ByteArray(1_500_000) { (it * 31).toByte() }
        File(src, "d/e/big.bin").writeBytes(big)
        File(src, "d/small.txt").writeText("s")
        val r = ops.copy(listOf(VfsPath.local(src.absolutePath + "/d")), p("/"), move = false, resolver = ConflictResolver.ALWAYS_REPLACE)
        assertTrue(r.failures.toString(), r.failures.isEmpty())
        assertArrayEquals(big, dav.nodes.getValue("$base/d/e/big.bin").data)

        val back = tmp.newFolder("back")
        val r2 = ops.copy(listOf(p("/d")), VfsPath.local(back.absolutePath), move = true, resolver = ConflictResolver.ALWAYS_REPLACE)
        assertTrue(r2.failures.toString(), r2.failures.isEmpty())
        assertArrayEquals(big, File(back, "d/e/big.bin").readBytes())
        assertNull(fs.stat(p("/d")))
    }

    @Test
    fun errors() {
        val login = assertThrows(VfsException::class.java) { fs.list(p("/", "bad")) }
        assertEquals("Login failed: check the user name and password", login.message)

        dav.putStatus = 507
        val full = assertThrows(IOException::class.java) { fs.openOutput(p("/f.bin")).use { it.write(ByteArray(10)) } }
        assertTrue(full.message, full.message!!.contains("storage is full"))
        dav.putStatus = null

        val missing = assertThrows(VfsException::class.java) { fs.openInput(p("/nope.txt")) }
        assertTrue(missing.message, missing.message!!.contains("not found"))

        val parent = assertThrows(VfsException::class.java) { fs.createDirectory(p("/a/b")) }
        assertTrue(parent.message, parent.message!!.contains("parent folder"))

        val unsaved = locations.getValue("nc").copy(id = "new")
        fs.testConnection(unsaved, Secret(password = "pässword".toCharArray()))
        assertThrows(VfsException::class.java) { fs.testConnection(unsaved.copy(path = "/nowhere"), Secret(password = "pässword".toCharArray())) }
    }

    @Test
    fun parsesNextcloudResponse() {
        val xml = """<?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:" xmlns:s="http://sabredav.org/ns" xmlns:oc="http://owncloud.org/ns">
             <d:response><d:href>/remote.php/dav/files/alice/Documents/</d:href>
              <d:propstat><d:prop><d:getlastmodified>Mon, 01 Jan 2024 10:00:00 GMT</d:getlastmodified><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              <d:propstat><d:prop><d:getcontentlength/></d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat></d:response>
             <d:response><d:href>https://cloud.example.com/remote.php/dav/files/alice/Documents/My%20Notes%20%C3%A9.md</d:href>
              <d:propstat><d:prop><d:getlastmodified>Mon, 01 Jan 2024 10:00:00 GMT</d:getlastmodified><d:getcontentlength>42</d:getcontentlength><d:resourcetype/></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
             <d:response><d:href>/remote.php/dav/files/alice/Documents/Sub/</d:href>
              <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
            </d:multistatus>"""
        val items = WebDavFileSystem.parseMultistatus(xml.byteInputStream(), "https://cloud.example.com/remote.php/dav/files/alice/Documents/".toHttpUrl())
        assertEquals(3, items.size)
        assertEquals("My Notes é.md", items[1].segments.last())
        assertEquals(42L, items[1].size)
        assertFalse(items[1].isDirectory)
        assertTrue(items[2].isDirectory)
        assertEquals(1_704_103_200_000L, items[0].modified)
    }

    @Test
    fun rejectsDoctypes() {
        val evil = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><d:multistatus xmlns:d="DAV:"><d:response><d:href>&e;</d:href></d:response></d:multistatus>"""
        assertThrows(VfsException::class.java) {
            WebDavFileSystem.parseMultistatus(evil.byteInputStream(), "http://h/".toHttpUrl())
        }
    }
}
