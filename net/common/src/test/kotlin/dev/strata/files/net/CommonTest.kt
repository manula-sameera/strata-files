package dev.strata.files.net

import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections

class CommonTest {
    private class Conn(val n: Int) { var closed = false }

    @Test
    fun poolReusesAndClosesIdleConnections() {
        var now = 0L
        var opened = 0
        val pool = ConnectionPool<Conn>(idleTimeoutMs = 1000, closeConnection = { it.closed = true }, clock = { now }, sweep = false)
        val a = pool.acquire("x") { Conn(++opened) }
        pool.release(a, reusable = true)
        val b = pool.acquire("x") { Conn(++opened) }
        assertSame(a, b)
        // Two leases at once open a second connection rather than waiting.
        val c = pool.acquire("x") { Conn(++opened) }
        assertNotSame(b, c)
        pool.release(b, true)
        pool.release(c, true)
        assertEquals(2, pool.idleCount("x"))
        now = 1500
        pool.evictIdle()
        assertEquals(0, pool.idleCount("x"))
        assertTrue(a.closed && c.closed)
    }

    @Test
    fun poolDropsBrokenAndEvictedConnections() {
        val pool = ConnectionPool<Conn>(closeConnection = { it.closed = true }, sweep = false)
        val broken = runCatching {
            pool.use("x", { Conn(1) }, isBroken = { it is java.io.IOException }) { throw java.io.IOException("reset") }
        }
        assertTrue(broken.isFailure)
        assertEquals(0, pool.idleCount("x"))

        val leased = pool.acquire("x") { Conn(2) }
        pool.evict("x") // settings changed while the connection was in use
        pool.release(leased, true)
        assertTrue(leased.closed)
        assertEquals(0, pool.idleCount("x"))
    }

    @Test
    fun poolValidatesStaleConnections() {
        var now = 0L
        val pool = ConnectionPool<Conn>(validateAfterMs = 100, isAlive = { false }, closeConnection = { it.closed = true }, clock = { now }, sweep = false)
        val a = pool.acquire("x") { Conn(1) }
        pool.release(a, true)
        now = 200
        val b = pool.acquire("x") { Conn(2) }
        assertEquals(2, b.n)
        assertTrue(a.closed)
    }

    @Test
    fun trustCheckPinsAndRefusesChanges() {
        val loc = RemoteLocation("id", Protocol.SFTP, "NAS", "nas.local")
        val remembered = mutableListOf<String>()
        var asked = 0
        val check = TrustCheck(loc, { asked++; true }) { _, fp -> remembered += fp }
        assertTrue(check.verify(TrustKind.SSH_HOST_KEY, "ssh-ed25519", "SHA256:aaa"))
        assertTrue(check.verify(TrustKind.SSH_HOST_KEY, "ssh-ed25519", "SHA256:aaa"))
        assertEquals(1, asked)
        assertEquals(listOf("SHA256:aaa"), remembered)

        val pinned = TrustCheck(loc.withPin(TrustKind.SSH_HOST_KEY, "SHA256:aaa"), { error("must not ask") }) { _, _ -> }
        assertTrue(pinned.verify(TrustKind.SSH_HOST_KEY, "ssh-ed25519", "SHA256:aaa"))
        assertFalse(pinned.verify(TrustKind.SSH_HOST_KEY, "ssh-ed25519", "SHA256:bbb"))
        assertNotNull(pinned.failure)
        assertTrue(pinned.failure!!.message!!.contains("changed"))

        val declined = TrustCheck(loc, TrustPrompt.REJECT) { _, _ -> error("must not remember") }
        assertFalse(declined.verify(TrustKind.TLS_CERTIFICATE, "CN=nas", "AB:CD"))
    }

    @Test
    fun joinsRootAndPath() {
        assertEquals("/", NetErrors.join("", VfsPath("ftp", "id", "/")))
        assertEquals("/a/b", NetErrors.join("/", VfsPath("ftp", "id", "/a/b")))
        assertEquals("/home/me/a", NetErrors.join("home/me/", VfsPath("ftp", "id", "/a")))
        assertEquals("/home/me", NetErrors.join("/home/me", VfsPath("ftp", "id", "/")))
    }

    @Test
    fun defaultPorts() {
        assertEquals(990, RemoteLocation("i", Protocol.FTP, "", "h", ftpSecurity = FtpSecurity.IMPLICIT).effectivePort)
        assertEquals(21, RemoteLocation("i", Protocol.FTP, "", "h", ftpSecurity = FtpSecurity.EXPLICIT).effectivePort)
        assertEquals(80, RemoteLocation("i", Protocol.WEBDAV, "", "h", webdavHttps = false).effectivePort)
        assertEquals(8443, RemoteLocation("i", Protocol.WEBDAV, "", "h", port = 8443).effectivePort)
        assertFalse(RemoteLocation("i", Protocol.SMB, "", "h", username = "u").toString().contains("Secret"))
    }

    @Test
    fun subnetHosts() {
        val me = InetAddress.getByName("192.168.1.10") as Inet4Address
        val hosts = LanScanner.hosts(me, 24)
        assertEquals(253, hosts.size) // .1-.254 without ourselves
        assertEquals("192.168.1.11", hosts[0].hostAddress)
        assertEquals("192.168.1.9", hosts[1].hostAddress)
        assertTrue(hosts.none { it.hostAddress == "192.168.1.0" || it.hostAddress == "192.168.1.255" })
        assertEquals(1024, LanScanner.hosts(me, 16).size)
        assertEquals(0, LanScanner.hosts(me, 32).size)
    }

    @Test
    fun scanFindsOpenPort() = runBlocking {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            val found = Collections.synchronizedList(mutableListOf<InetAddress>())
            val candidates = listOf("127.0.0.1", "127.0.0.2", "127.0.0.3").map { InetAddress.getByName(it) }
            LanScanner.scan(candidates, server.localPort, timeoutMs = 300) { found += it }
            assertTrue(found.any { it.hostAddress == "127.0.0.1" })
        }
    }
}
