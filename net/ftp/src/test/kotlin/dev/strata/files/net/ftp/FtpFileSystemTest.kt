package dev.strata.files.net.ftp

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
import org.apache.ftpserver.FtpServer
import org.apache.ftpserver.FtpServerFactory
import org.apache.ftpserver.listener.ListenerFactory
import org.apache.ftpserver.usermanager.ClearTextPasswordEncryptor
import org.apache.ftpserver.usermanager.PropertiesUserManagerFactory
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.WritePermission
import org.junit.After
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
import java.net.ServerSocket

class FtpFileSystemTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: FtpServer
    private lateinit var home: File
    private var port = 0
    private val locations = mutableMapOf<String, RemoteLocation>()
    private val passwords = mutableMapOf("ftp1" to "s3cret", "sub" to "s3cret", "bad" to "wrong")

    private val registry = object : LocationRegistry {
        override fun location(id: String) = locations[id]
        override fun secret(id: String) = Secret(password = passwords[id]?.toCharArray())
        override fun rememberPin(id: String, kind: TrustKind, fingerprint: String) {}
    }
    private lateinit var ftp: FtpFileSystem

    @Before
    fun start() {
        home = tmp.newFolder("home")
        port = ServerSocket(0).use { it.localPort }
        val factory = FtpServerFactory()
        factory.addListener("default", ListenerFactory().apply { port = this@FtpFileSystemTest.port; serverAddress = "127.0.0.1" }.createListener())
        val users = PropertiesUserManagerFactory().apply { passwordEncryptor = ClearTextPasswordEncryptor() }.createUserManager()
        users.save(BaseUser().apply {
            name = "alice"
            password = "s3cret"
            homeDirectory = home.absolutePath
            authorities = listOf(WritePermission())
        })
        factory.userManager = users
        server = factory.createServer().apply { start() }
        for (id in listOf("ftp1", "bad")) locations[id] = RemoteLocation(id, Protocol.FTP, "Test FTP", "127.0.0.1", port, username = "alice")
        locations["sub"] = RemoteLocation("sub", Protocol.FTP, "Sub", "127.0.0.1", port, path = "/inner", username = "alice")
        ftp = FtpFileSystem(registry, TrustPrompt.REJECT, connectTimeoutMs = 5000, readTimeoutMs = 5000)
    }

    @After
    fun stop() {
        ftp.close()
        server.stop()
    }

    private fun p(path: String, id: String = "ftp1") = VfsPath("ftp", id, path)

    @Test
    fun basicOperations() {
        ftp.createDirectory(p("/docs"))
        ftp.openOutput(p("/docs/a.txt")).use { it.write("hello ftp".toByteArray()) }
        ftp.openOutput(p("/docs/a.txt"), append = true).use { it.write("!".toByteArray()) }
        assertEquals("hello ftp!", File(home, "docs/a.txt").readText())
        assertEquals("hello ftp!", ftp.openInput(p("/docs/a.txt")).use { it.readBytes().decodeToString() })
        assertEquals("ftp!", ftp.openInput(p("/docs/a.txt"), 6).use { it.readBytes().decodeToString() })
        // A partly read ranged stream must not break the next command on a pooled connection.
        ftp.openInput(p("/docs/a.txt"), 2).use { it.read() }
        assertEquals("hello ftp!", ftp.openInput(p("/docs/a.txt")).use { it.readBytes().decodeToString() })

        val listing = ftp.list(p("/docs"))
        assertEquals(listOf("a.txt"), listing.map { it.name })
        assertEquals(10L, listing.single().size)
        assertTrue(ftp.stat(p("/docs"))!!.isDirectory)
        assertNull(ftp.stat(p("/docs/missing")))

        ftp.createFile(p("/docs/empty.txt"))
        assertThrows(VfsException::class.java) { ftp.createFile(p("/docs/empty.txt")) }
        assertEquals(p("/docs/b.txt"), ftp.rename(p("/docs/a.txt"), "b.txt"))
        assertThrows(VfsException::class.java) { ftp.rename(p("/docs/b.txt"), "empty.txt") }

        ftp.createDirectory(p("/other"))
        assertTrue(ftp.renameTo(p("/docs/b.txt"), p("/other/b.txt")))
        assertFalse(ftp.renameTo(p("/other/b.txt"), p("/docs/empty.txt"))) // target exists
        assertTrue(File(home, "other/b.txt").exists())

        // Unicode names survive the round trip.
        ftp.openOutput(p("/other/résumé ü.txt")).use { it.write(1) }
        assertTrue(ftp.list(p("/other")).any { it.name == "résumé ü.txt" })

        ftp.delete(p("/docs"), recursive = true)
        assertFalse(File(home, "docs").exists())
        val e = assertThrows(VfsException::class.java) { ftp.list(p("/docs")) }
        assertTrue(e.message!!.startsWith("Can't open"))
    }

    @Test
    fun partialReadDoesNotBreakTheNextCall() {
        File(home, "big.bin").writeBytes(ByteArray(2_000_000) { it.toByte() })
        ftp.openInput(p("/big.bin")).use { it.read(ByteArray(10)) }
        assertEquals(1, ftp.list(p("/")).size)
    }

    @Test
    fun copiesTreesBothWays() = runBlocking {
        val local = LocalFileSystem()
        val ops = FileOperations(Vfs(listOf(local, ftp)))
        val src = tmp.newFolder("src")
        File(src, "x/y").mkdirs()
        File(src, "x/y/z.txt").writeText("deep")
        File(src, "x/top.txt").writeText("top")
        val r = ops.copy(listOf(VfsPath.local(src.absolutePath + "/x")), p("/"), move = false, resolver = ConflictResolver.ALWAYS_REPLACE)
        assertTrue(r.failures.toString(), r.failures.isEmpty())
        assertEquals("deep", File(home, "x/y/z.txt").readText())

        // Move inside the server is a server-side rename.
        ftp.createDirectory(p("/moved"))
        ops.copy(listOf(p("/x")), p("/moved"), move = true, resolver = ConflictResolver.ALWAYS_REPLACE)
        assertTrue(File(home, "moved/x/top.txt").exists())
        assertFalse(File(home, "x").exists())

        val back = tmp.newFolder("back")
        val r2 = ops.copy(listOf(p("/moved/x")), VfsPath.local(back.absolutePath), move = false, resolver = ConflictResolver.ALWAYS_REPLACE)
        assertTrue(r2.failures.toString(), r2.failures.isEmpty())
        assertEquals("deep", File(back, "x/y/z.txt").readText())
    }

    @Test
    fun rootFolderSetting() {
        File(home, "inner").mkdirs()
        File(home, "inner/in.txt").writeText("in")
        assertEquals(listOf("in.txt"), ftp.list(p("/", "sub")).map { it.name })
        assertEquals("in", ftp.openInput(p("/in.txt", "sub")).use { it.readBytes().decodeToString() })
    }

    @Test
    fun loginFailureAndTestConnection() {
        val e = assertThrows(VfsException::class.java) { ftp.list(p("/", "bad")) }
        assertTrue(e.message, e.message!!.startsWith("Login failed"))

        val unsaved = RemoteLocation("new", Protocol.FTP, "New", "127.0.0.1", port, username = "alice")
        ftp.testConnection(unsaved, Secret(password = "s3cret".toCharArray()))
        assertThrows(VfsException::class.java) { ftp.testConnection(unsaved, Secret(password = "nope".toCharArray())) }

        val closed = ServerSocket(0).use { it.localPort }
        val offline = assertThrows(VfsException::class.java) {
            ftp.testConnection(unsaved.copy(port = closed), Secret(password = "s3cret".toCharArray()))
        }
        assertTrue(offline.message, offline.message!!.startsWith("Can't connect"))
        assertThrows(VfsException::class.java) { ftp.list(p("/", "removed")) }
    }
}
