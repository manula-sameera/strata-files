package dev.strata.files.net.ftp

import dev.strata.files.net.FtpSecurity
import dev.strata.files.net.LocationRegistry
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteLocation
import dev.strata.files.net.Secret
import dev.strata.files.net.TrustKind
import dev.strata.files.net.TrustPrompt
import dev.strata.files.net.TrustRequest
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import org.apache.ftpserver.FtpServer
import org.apache.ftpserver.FtpServerFactory
import org.apache.ftpserver.listener.ListenerFactory
import org.apache.ftpserver.ssl.SslConfigurationFactory
import org.apache.ftpserver.usermanager.ClearTextPasswordEncryptor
import org.apache.ftpserver.usermanager.PropertiesUserManagerFactory
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.WritePermission
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ServerSocket

/** Explicit FTPS against a self-signed certificate: the user is asked once, then the certificate is pinned. */
class FtpsTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: FtpServer
    private lateinit var home: File
    private var port = 0

    @Before
    fun start() {
        home = tmp.newFolder("home")
        val ks = File(tmp.root, "ks.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
        val proc = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "ftp", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
            "-dname", "CN=strata-test", "-keystore", ks.absolutePath, "-storetype", "PKCS12", "-storepass", "changeit",
        ).redirectErrorStream(true).start()
        val output = proc.inputStream.readBytes().decodeToString()
        check(proc.waitFor() == 0) { "keytool failed: $output" }

        port = ServerSocket(0).use { it.localPort }
        val ssl = SslConfigurationFactory().apply {
            keystoreFile = ks
            keystorePassword = "changeit"
            keystoreType = "PKCS12"
        }.createSslConfiguration()
        val factory = FtpServerFactory()
        factory.addListener("default", ListenerFactory().apply {
            port = this@FtpsTest.port
            serverAddress = "127.0.0.1"
            sslConfiguration = ssl
            isImplicitSsl = false
        }.createListener())
        val users = PropertiesUserManagerFactory().apply { passwordEncryptor = ClearTextPasswordEncryptor() }.createUserManager()
        users.save(BaseUser().apply {
            name = "bob"; password = "pw"; homeDirectory = home.absolutePath; authorities = listOf(WritePermission())
        })
        factory.userManager = users
        server = factory.createServer().apply { start() }
    }

    @After
    fun stop() = server.stop()

    @Test
    fun selfSignedCertificateIsPromptedThenPinned() {
        var location = RemoteLocation("s", Protocol.FTP, "Secure", "127.0.0.1", port, username = "bob", ftpSecurity = FtpSecurity.EXPLICIT)
        val asked = mutableListOf<TrustRequest>()
        val registry = object : LocationRegistry {
            override fun location(id: String) = location
            override fun secret(id: String) = Secret(password = "pw".toCharArray())
            override fun rememberPin(id: String, kind: TrustKind, fingerprint: String) {
                location = location.withPin(kind, fingerprint)
            }
        }

        // Declined: the connection is refused with a plain message.
        FtpFileSystem(registry, TrustPrompt.REJECT, 5000, 5000).use { ftp ->
            val e = assertThrows(VfsException::class.java) { ftp.list(VfsPath("ftp", "s", "/")) }
            assertTrue(e.message, e.message!!.contains("not trusted"))
        }

        // Accepted once: the fingerprint is pinned and later connections do not ask again.
        File(home, "f.txt").writeText("tls")
        FtpFileSystem(registry, { asked += it; true }, 5000, 5000).use { ftp ->
            assertEquals("tls", ftp.openInput(VfsPath("ftp", "s", "/f.txt")).use { it.readBytes().decodeToString() })
            ftp.openOutput(VfsPath("ftp", "s", "/up.txt")).use { it.write("up".toByteArray()) }
        }
        assertEquals("up", File(home, "up.txt").readText())
        assertEquals(1, asked.size)
        assertEquals(TrustKind.TLS_CERTIFICATE, asked[0].kind)
        assertNotNull(location.tlsCertificate)

        FtpFileSystem(registry, { error("pinned: must not ask") }, 5000, 5000).use { ftp ->
            assertEquals(2, ftp.list(VfsPath("ftp", "s", "/")).size)
        }

        // A different certificate under the same name is refused without asking.
        location = location.withPin(TrustKind.TLS_CERTIFICATE, "00:11")
        FtpFileSystem(registry, { error("must not ask") }, 5000, 5000).use { ftp ->
            val e = assertThrows(VfsException::class.java) { ftp.list(VfsPath("ftp", "s", "/")) }
            assertTrue(e.message, e.message!!.contains("changed"))
        }

        // Test connection returns the pin without touching the registry.
        val fresh = location.copy(tlsCertificate = null)
        val tested = FtpFileSystem(registry, { true }, 5000, 5000).use { it.testConnection(fresh, Secret(password = "pw".toCharArray())) }
        assertNotNull(tested.tlsCertificate)
    }
}
