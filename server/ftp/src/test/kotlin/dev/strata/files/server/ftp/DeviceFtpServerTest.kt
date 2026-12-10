package dev.strata.files.server.ftp

import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress

class DeviceFtpServerTest {
    @get:Rule val tmp = TemporaryFolder()
    private var server: DeviceFtpServer? = null
    private val loopback = InetAddress.getByName("127.0.0.1")

    @After
    fun stop() {
        server?.stop()
    }

    private fun start(writable: Boolean): Pair<DeviceFtpServer, File> {
        val root = tmp.newFolder("shared")
        File(root, "photo.jpg").writeText("jpeg")
        File(tmp.root, "secret.txt").writeText("outside")
        val s = DeviceFtpServer(FtpServerConfig(loopback, root, "ABC-DEF-GHJ-KMN", writable = writable))
        s.start()
        server = s
        return s to root
    }

    private fun client(s: DeviceFtpServer, user: String = "strata", pass: String = "ABC-DEF-GHJ-KMN"): FTPClient {
        val c = FTPClient()
        c.connectTimeout = 5000
        c.connect("127.0.0.1", s.port)
        check(c.login(user, pass)) { "login failed: ${c.replyString}" }
        c.enterLocalPassiveMode()
        c.setFileType(FTP.BINARY_FILE_TYPE)
        return c
    }

    @Test
    fun readOnlyByDefaultAndConfinedToRoot() {
        val (s, root) = start(writable = false)
        assertTrue(s.port > 0)
        val c = client(s)
        assertTrue(c.isConnected)
        assertEquals(listOf("photo.jpg"), c.listNames().toList())
        val out = ByteArrayOutputStream()
        assertTrue(c.retrieveFile("/photo.jpg", out))
        assertEquals("jpeg", out.toString())
        assertEquals(1, s.connectedClients)
        assertEquals(listOf("127.0.0.1"), s.clients)

        // No writes, deletes, renames or new folders without the write permission.
        assertFalse(c.storeFile("new.txt", ByteArrayInputStream("x".toByteArray())))
        assertFalse(c.deleteFile("photo.jpg"))
        assertFalse(c.makeDirectory("dir"))
        assertFalse(c.rename("photo.jpg", "p.jpg"))
        assertTrue(File(root, "photo.jpg").exists())

        // ".." never leaves the shared folder.
        c.changeWorkingDirectory("../..")
        assertEquals("/", c.printWorkingDirectory())
        assertFalse(c.retrieveFile("../secret.txt", ByteArrayOutputStream()))
        c.logout()
        c.disconnect()
    }

    @Test
    fun writableWhenEnabled() {
        val (s, root) = start(writable = true)
        val c = client(s)
        assertTrue(c.storeFile("up.txt", ByteArrayInputStream("uploaded".toByteArray())))
        assertTrue(c.makeDirectory("dir"))
        assertEquals("uploaded", File(root, "up.txt").readText())
        assertTrue(File(root, "dir").isDirectory)
        c.disconnect()
    }

    @Test
    fun rejectsWrongPasswordAndAnonymous() {
        val (s, _) = start(writable = false)
        val bad = FTPClient().apply { connect("127.0.0.1", s.port) }
        assertFalse(bad.login("strata", "wrong-password"))
        bad.disconnect()
        val anon = FTPClient().apply { connect("127.0.0.1", s.port) }
        assertFalse(anon.login("anonymous", "me@example.com"))
        anon.disconnect()
    }

    @Test
    fun configRefusesUnsafeSettings() {
        assertThrows(IllegalArgumentException::class.java) {
            FtpServerConfig(InetAddress.getByName("0.0.0.0"), tmp.root, "ABC-DEF-GHJ-KMN")
        }
        assertThrows(IllegalArgumentException::class.java) { FtpServerConfig(loopback, tmp.root, "short") }
        assertFalse(FtpServerConfig(loopback, tmp.root, "ABC-DEF-GHJ-KMN").toString().contains("ABC"))
    }

    @Test
    fun passwordsAreRandomAndReadable() {
        val a = DeviceFtpServer.newPassword()
        assertTrue(a, Regex("[A-Z2-9]{3}(-[A-Z2-9]{3}){3}").matches(a))
        assertNotEquals(a, DeviceFtpServer.newPassword())
        assertNull(Regex("[01OIL]").find(a.replace("-", "")))
    }
}
