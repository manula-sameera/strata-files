package dev.strata.files.net.sftp

import dev.strata.files.net.LocationRegistry
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteLocation
import dev.strata.files.net.Secret
import dev.strata.files.net.TrustKind
import dev.strata.files.net.TrustPrompt
import dev.strata.files.net.TrustRequest
import dev.strata.files.vfs.ConflictResolver
import dev.strata.files.vfs.FileOperations
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.auth.pubkey.PublickeyAuthenticator
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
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
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64

class SftpFileSystemTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var sshd: SshServer
    private lateinit var home: File
    private lateinit var clientKey: KeyPair
    private val locations = mutableMapOf<String, RemoteLocation>()
    private val secrets = mutableMapOf<String, () -> Secret>()
    private val prompts = mutableListOf<TrustRequest>()
    private var answer = true

    private val registry = object : LocationRegistry {
        override fun location(id: String) = locations[id]
        override fun secret(id: String) = secrets.getValue(id)()
        override fun rememberPin(id: String, kind: TrustKind, fingerprint: String) {
            locations[id] = locations.getValue(id).withPin(kind, fingerprint)
        }
    }
    private lateinit var sftp: SftpFileSystem

    private fun startServer(hostKeyFile: File) {
        sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(hostKeyFile.toPath())
            passwordAuthenticator = PasswordAuthenticator { user, pw, _ -> user == "alice" && pw == "pw" }
            publickeyAuthenticator = PublickeyAuthenticator { user, key, _ -> user == "alice" && KeyUtils.compareKeys(key, clientKey.public) }
            subsystemFactories = listOf(SftpSubsystemFactory())
            fileSystemFactory = VirtualFileSystemFactory(home.toPath())
            start()
        }
    }

    @Before
    fun setUp() {
        home = tmp.newFolder("home")
        clientKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        startServer(File(tmp.root, "hostkey.ser"))
        locations["pw"] = RemoteLocation("pw", Protocol.SFTP, "Box", "127.0.0.1", sshd.port, username = "alice")
        locations["key"] = locations.getValue("pw").copy(id = "key")
        locations["bad"] = locations.getValue("pw").copy(id = "bad")
        secrets["pw"] = { Secret(password = "pw".toCharArray()) }
        secrets["key"] = { Secret(privateKey = pem(clientKey)) }
        secrets["bad"] = { Secret(password = "nope".toCharArray()) }
        sftp = SftpFileSystem(registry, { prompts += it; answer }, 5000, 5000)
    }

    @After
    fun tearDown() {
        sftp.close()
        sshd.stop(true)
    }

    private fun pem(kp: KeyPair) = "-----BEGIN PRIVATE KEY-----\n" +
        Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(kp.private.encoded) + "\n-----END PRIVATE KEY-----\n"

    private fun p(path: String, id: String = "pw") = VfsPath("sftp", id, path)

    @Test
    fun operationsWithPasswordAndHostKeyPrompt() {
        sftp.createDirectory(p("/a"))
        assertEquals(1, prompts.size)
        assertEquals(TrustKind.SSH_HOST_KEY, prompts[0].kind)
        assertTrue(prompts[0].fingerprint.startsWith("SHA256:"))
        assertEquals(prompts[0].fingerprint, locations.getValue("pw").sshHostKey)

        sftp.openOutput(p("/a/f.txt")).use { it.write("hello sftp".toByteArray()) }
        sftp.openOutput(p("/a/f.txt"), append = true).use { it.write("!".toByteArray()) }
        assertEquals("hello sftp!", File(home, "a/f.txt").readText())
        assertEquals("hello sftp!", sftp.openInput(p("/a/f.txt")).use { it.readBytes().decodeToString() })
        assertEquals("sftp!", sftp.openInput(p("/a/f.txt"), 6).use { it.readBytes().decodeToString() })
        assertEquals(listOf("f.txt"), sftp.list(p("/a")).map { it.name })
        assertEquals(11L, sftp.stat(p("/a/f.txt"))!!.size)
        assertNull(sftp.stat(p("/a/none")))

        sftp.createFile(p("/a/e.txt"))
        assertThrows(VfsException::class.java) { sftp.createFile(p("/a/e.txt")) }
        assertEquals(p("/a/g.txt"), sftp.rename(p("/a/f.txt"), "g.txt"))
        sftp.createDirectory(p("/b"))
        assertTrue(sftp.renameTo(p("/a/g.txt"), p("/b/g.txt")))
        assertFalse(sftp.renameTo(p("/b/g.txt"), p("/a/e.txt")))
        assertFalse(sftp.renameTo(p("/b/g.txt"), VfsPath("sftp", "key", "/x"))) // other location

        val missing = assertThrows(VfsException::class.java) { sftp.list(p("/nope")) }
        assertTrue(missing.message, missing.message!!.startsWith("Not found"))

        sftp.delete(p("/a"), recursive = true)
        assertFalse(File(home, "a").exists())
        assertEquals(1, prompts.size) // pinned now: no more prompts
    }

    @Test
    fun privateKeyLogin() {
        File(home, "k.txt").writeText("key")
        assertEquals("key", sftp.openInput(p("/k.txt", "key")).use { it.readBytes().decodeToString() })
    }

    @Test
    fun loginAndTrustFailures() {
        val bad = assertThrows(VfsException::class.java) { sftp.list(p("/", "bad")) }
        assertTrue(bad.message, bad.message!!.startsWith("Login failed"))

        answer = false
        locations["fresh"] = locations.getValue("pw").copy(id = "fresh")
        secrets["fresh"] = secrets.getValue("pw")
        val declined = assertThrows(VfsException::class.java) { sftp.list(p("/", "fresh")) }
        assertTrue(declined.message, declined.message!!.contains("not trusted"))

        locations["fresh"] = locations.getValue("fresh").withPin(TrustKind.SSH_HOST_KEY, "SHA256:something-else")
        val changed = assertThrows(VfsException::class.java) { sftp.list(p("/", "fresh")) }
        assertTrue(changed.message, changed.message!!.contains("changed"))
    }

    @Test
    fun testConnectionReturnsPinnedKey() {
        val unsaved = RemoteLocation("new", Protocol.SFTP, "New", "127.0.0.1", sshd.port, username = "alice")
        val tested = sftp.testConnection(unsaved, Secret(password = "pw".toCharArray()))
        assertTrue(tested.sshHostKey!!.startsWith("SHA256:"))
        assertNull(locations["new"])
    }

    @Test
    fun copyBetweenLocalAndSftp() = runBlocking {
        val ops = FileOperations(Vfs(listOf(LocalFileSystem(), sftp)))
        val src = tmp.newFolder("src")
        File(src, "t/u").mkdirs()
        File(src, "t/u/v.bin").writeBytes(ByteArray(300_000) { (it % 251).toByte() })
        val r = ops.copy(listOf(VfsPath.local(src.absolutePath + "/t")), p("/"), move = false, resolver = ConflictResolver.ALWAYS_REPLACE)
        assertTrue(r.failures.toString(), r.failures.isEmpty())
        assertTrue(File(home, "t/u/v.bin").readBytes().contentEquals(File(src, "t/u/v.bin").readBytes()))
        val back = tmp.newFolder("back")
        ops.copy(listOf(p("/t")), VfsPath.local(back.absolutePath), move = true, resolver = ConflictResolver.ALWAYS_REPLACE)
        assertTrue(File(back, "t/u/v.bin").exists())
        assertFalse(File(home, "t").exists())
    }
}
