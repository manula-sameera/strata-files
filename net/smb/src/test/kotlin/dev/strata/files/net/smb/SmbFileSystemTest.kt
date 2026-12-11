package dev.strata.files.net.smb

import com.hierynomus.mserref.NtStatus
import dev.strata.files.net.LocationRegistry
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteLocation
import dev.strata.files.net.Secret
import dev.strata.files.net.TrustKind
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

/** No SMB server runs in CI: these cover path mapping, error text and connection failures. */
class SmbFileSystemTest {
    private fun p(path: String) = VfsPath("smb", "nas", path)

    @Test
    fun pathsSplitIntoShareAndInnerPath() {
        assertEquals(SmbTarget(null, ""), SmbPaths.resolve("", p("/")))
        assertEquals(SmbTarget("Media", ""), SmbPaths.resolve("", p("/Media")))
        assertEquals(SmbTarget("Media", "Movies\\2024\\a b.mkv"), SmbPaths.resolve("", p("/Media/Movies/2024/a b.mkv")))
        // A location rooted at a share or a folder inside it.
        assertEquals(SmbTarget("Media", ""), SmbPaths.resolve("Media", p("/")))
        assertEquals(SmbTarget("Media", "Movies\\x"), SmbPaths.resolve("/Media/Movies/", p("/x")))
        assertEquals(SmbTarget("Media", "Movies\\x"), SmbPaths.resolve("Media\\Movies", p("/x")))
    }

    @Test
    fun shareTypes() {
        assertTrue(SmbPaths.isDiskShare(0)) // STYPE_DISKTREE
        assertTrue(SmbPaths.isDiskShare(0x80000000.toInt())) // C$ (special)
        assertFalse(SmbPaths.isDiskShare(1)) // printer
        assertFalse(SmbPaths.isDiskShare(0x80000003.toInt())) // IPC$
    }

    @Test
    fun errorMessagesAreShortAndPlain() {
        assertEquals("Login failed: check the user name and password", SmbErrors.message(NtStatus.STATUS_LOGON_FAILURE, ""))
        assertEquals("Permission denied “a.txt”", SmbErrors.message(NtStatus.STATUS_ACCESS_DENIED, "a.txt"))
        assertEquals("Share not found “Media”", SmbErrors.message(NtStatus.STATUS_BAD_NETWORK_NAME, "Media"))
        assertEquals("Not found “x”", SmbErrors.message(NtStatus.STATUS_OBJECT_PATH_NOT_FOUND, "x"))
        assertTrue(SmbErrors.isNotFound(NtStatus.STATUS_OBJECT_NAME_NOT_FOUND))
        assertFalse(SmbErrors.isNotFound(NtStatus.STATUS_ACCESS_DENIED))
        assertTrue(SmbErrors.isFatal(NtStatus.STATUS_USER_SESSION_DELETED))
        assertTrue(SmbErrors.message(null, "").startsWith("Server error"))
    }

    @Test
    fun unreachableServerGivesPlainError() {
        val closed = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val loc = RemoteLocation("nas", Protocol.SMB, "NAS", "127.0.0.1", closed, username = "me")
        val registry = object : LocationRegistry {
            override fun location(id: String) = loc.takeIf { id == "nas" }
            override fun secret(id: String) = Secret(password = "pw".toCharArray())
            override fun rememberPin(id: String, kind: TrustKind, fingerprint: String) {}
        }
        SmbFileSystem(registry, timeoutSeconds = 3).use { smb ->
            val e = assertThrows(VfsException::class.java) { smb.list(p("/Media")) }
            assertTrue(e.message, e.message!!.startsWith("Can't connect to 127.0.0.1"))
            val t = assertThrows(VfsException::class.java) { smb.testConnection(loc, Secret(password = "pw".toCharArray())) }
            assertTrue(t.message, t.message!!.startsWith("Can't connect"))
            // The server root (share list) is a folder without a connection.
            assertTrue(smb.stat(p("/"))!!.isDirectory)
            assertThrows(VfsException::class.java) { smb.createDirectory(p("/NewShare")) }
            assertThrows(VfsException::class.java) { smb.list(VfsPath("smb", "gone", "/")) }
            assertFalse(smb.renameTo(p("/a/b"), VfsPath("smb", "other", "/a/c")))
        }
    }
}
