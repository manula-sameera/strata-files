package dev.strata.files.net.smb

import dev.strata.files.net.LocationRegistry
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteLocation
import dev.strata.files.net.Secret
import dev.strata.files.net.TrustKind
import dev.strata.files.vfs.ConflictResolver
import dev.strata.files.vfs.FileOperations
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Runs against a private Samba instance when `smbd` is installed and the tests run as root
 * (true in the development container, not in CI, where it is skipped).
 */
class SambaIntegrationTest {
    @get:Rule val tmp = TemporaryFolder()

    private var smbd: Process? = null
    private var port = 0
    private lateinit var share: File
    private val locations = mutableMapOf<String, RemoteLocation>()
    private val registry = object : LocationRegistry {
        override fun location(id: String) = locations[id]
        override fun secret(id: String) = Secret(password = (if (id == "bad") "wrong" else "pw").toCharArray())
        override fun rememberPin(id: String, kind: TrustKind, fingerprint: String) {}
    }

    @Before
    fun start() {
        val smbdBin = listOf("/usr/sbin/smbd", "/usr/bin/smbd").map(::File).firstOrNull { it.canExecute() }
        assumeTrue("smbd not installed", smbdBin != null)
        assumeTrue("needs root", System.getProperty("user.name") == "root")
        val root = tmp.newFolder("samba")
        share = File(root, "share").apply { mkdirs() }
        File(share, "hello.txt").writeText("from samba")
        port = ServerSocket(0).use { it.localPort }
        val dirs = listOf("private", "lock", "state", "cache", "pid", "log", "ncalrpc").associateWith { File(root, it).apply { mkdirs() } }
        val conf = File(root, "smb.conf")
        conf.writeText(
            """
            [global]
            workgroup = WORKGROUP
            server role = standalone server
            smb ports = $port
            interfaces = lo
            bind interfaces only = yes
            disable netbios = yes
            server min protocol = SMB2_02
            private dir = ${dirs["private"]}
            lock directory = ${dirs["lock"]}
            state directory = ${dirs["state"]}
            cache directory = ${dirs["cache"]}
            pid directory = ${dirs["pid"]}
            ncalrpc dir = ${dirs["ncalrpc"]}
            binddns dir = ${dirs["state"]}
            log file = ${dirs["log"]}/log.%m
            passdb backend = tdbsam:${dirs["private"]}/passdb.tdb
            [Media]
            path = ${share.absolutePath}
            read only = no
            [Printers]
            path = ${share.absolutePath}
            printable = yes
            """.trimIndent(),
        )
        val pw = ProcessBuilder("smbpasswd", "-c", conf.absolutePath, "-s", "-a", "root").redirectErrorStream(true).start()
        pw.outputStream.use { it.write("pw\npw\n".toByteArray()) }
        val pwOutput = pw.inputStream.readBytes().decodeToString()
        assumeTrue("smbpasswd failed: $pwOutput", pw.waitFor(20, TimeUnit.SECONDS) && pw.exitValue() == 0)
        // setsid gives smbd its own process group: on shutdown it signals the whole group, which must not
        // include the test JVM. --no-process-group stops it from calling setsid() itself, which would then fail.
        smbd = ProcessBuilder("setsid", smbdBin!!.absolutePath, "--foreground", "--no-process-group", "--configfile=${conf.absolutePath}")
            .redirectErrorStream(true).redirectOutput(File(root, "smbd.out")).start()
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            if (runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 200) } }.isSuccess) break
            Thread.sleep(200)
        }
        val base = RemoteLocation("nas", Protocol.SMB, "NAS", "127.0.0.1", port, username = "root")
        locations["nas"] = base
        locations["media"] = base.copy(id = "media", path = "Media")
        locations["bad"] = base.copy(id = "bad")
    }

    @After
    fun stop() {
        smbd?.destroy()
        smbd?.waitFor(10, TimeUnit.SECONDS)
    }

    private fun p(path: String, id: String = "nas") = VfsPath("smb", id, path)

    @Test
    fun sharesFoldersAndFiles() {
        SmbFileSystem(registry).use { smb -> check(smb) }
    }

    private fun check(smb: SmbFileSystem) {
        val shares = smb.list(p("/"))
        assertTrue(shares.map { it.name }.toString(), shares.any { it.name == "Media" && it.isDirectory })
        assertFalse(shares.any { it.name == "IPC$" || it.name == "Printers" })

        assertEquals(listOf("hello.txt"), smb.list(p("/Media")).map { it.name })
        assertEquals("from samba", smb.openInput(p("/Media/hello.txt")).use { it.readBytes().decodeToString() })
        assertEquals("samba", smb.openInput(p("/Media/hello.txt"), 5).use { it.readBytes().decodeToString() })

        smb.createDirectory(p("/Media/New folder"))
        smb.openOutput(p("/Media/New folder/a b.txt")).use { it.write("written".toByteArray()) }
        smb.openOutput(p("/Media/New folder/a b.txt"), append = true).use { it.write("+".toByteArray()) }
        assertEquals("written+", File(share, "New folder/a b.txt").readText())
        assertEquals(8L, smb.stat(p("/Media/New folder/a b.txt"))!!.size)
        assertNull(smb.stat(p("/Media/none")))

        assertEquals(p("/Media/New folder/c.txt"), smb.rename(p("/Media/New folder/a b.txt"), "c.txt"))
        assertTrue(smb.renameTo(p("/Media/New folder/c.txt"), p("/Media/c.txt")))
        assertTrue(File(share, "c.txt").exists())
        smb.createFile(p("/Media/empty"))
        assertThrows(VfsException::class.java) { smb.createFile(p("/Media/empty")) }

        // A location rooted at the share.
        assertEquals(setOf("hello.txt", "New folder", "c.txt", "empty"), smb.list(p("/", "media")).map { it.name }.toSet())

        smb.delete(p("/Media/New folder"), recursive = true)
        assertFalse(File(share, "New folder").exists())

        val missing = assertThrows(VfsException::class.java) { smb.list(p("/Nope")) }
        assertTrue(missing.message, missing.message!!.startsWith("Share not found"))
        val login = assertThrows(VfsException::class.java) { smb.list(p("/", "bad")) }
        assertTrue(login.message, login.message!!.startsWith("Login failed"))
        smb.testConnection(locations.getValue("media"), Secret(password = "pw".toCharArray()))
    }

    @Test
    fun copyTreeBothWays() = runBlocking {
        SmbFileSystem(registry).use { smb ->
            val ops = FileOperations(Vfs(listOf(LocalFileSystem(), smb)))
            val src = tmp.newFolder("src")
            File(src, "t/u").mkdirs()
            File(src, "t/u/v.bin").writeBytes(ByteArray(2_000_000) { (it % 253).toByte() })
            val r = ops.copy(listOf(VfsPath.local(src.absolutePath + "/t")), p("/Media"), move = false, resolver = ConflictResolver.ALWAYS_REPLACE)
            assertTrue(r.failures.toString(), r.failures.isEmpty())
            assertTrue(File(share, "t/u/v.bin").readBytes().contentEquals(File(src, "t/u/v.bin").readBytes()))
            val back = tmp.newFolder("back")
            val r2 = ops.copy(listOf(p("/Media/t")), VfsPath.local(back.absolutePath), move = true, resolver = ConflictResolver.ALWAYS_REPLACE)
            assertTrue(r2.failures.toString(), r2.failures.isEmpty())
            assertTrue(File(back, "t/u/v.bin").exists())
            assertFalse(File(share, "t").exists())
        }
    }
}
