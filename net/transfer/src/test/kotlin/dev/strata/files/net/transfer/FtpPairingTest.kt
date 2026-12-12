package dev.strata.files.net.transfer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

class FtpPairingTest {
    private val login = SharedLogin(port = 40917, username = "strata", password = "s3cret-pass", folderName = "Download", writable = false)

    private fun pair(approve: Boolean, confirm: Boolean): Triple<Result<SharedLogin?>, String?, String?> = runBlocking(Dispatchers.IO) {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            var serverCode: String? = null
            var clientCode: String? = null
            val host = async {
                runCatching { FtpPairingServer.serve(server.accept(), "Tablet", { login }) { code, peer -> serverCode = code; assertEquals("Phone", peer); approve } }
            }
            val got = runCatching {
                FtpPairingClient.request(Socket(InetAddress.getLoopbackAddress(), server.localPort), "Phone") { code, name -> clientCode = code; assertEquals("Tablet", name); confirm }
            }
            host.await()
            Triple(got, serverCode, clientCode)
        }
    }

    @Test fun approvedPairingDeliversTheLogin() {
        val (got, s, c) = pair(approve = true, confirm = true)
        assertEquals(login, got.getOrThrow())
        assertEquals(s, c)
        assertTrue(s!!.matches(Regex("\\d{4}")))
    }

    @Test fun serverDenyingFailsTheClient() {
        val e = pair(approve = false, confirm = true).first.exceptionOrNull()
        assertTrue("got $e", e is TransferException && e.message!!.contains("didn't allow"))
    }

    @Test fun clientDecliningReturnsNothing() = assertNull(pair(approve = true, confirm = false).first.getOrThrow())

    @Test fun aFileSenderCannotTalkToThePairingServer() = runBlocking(Dispatchers.IO) {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val host = async { runCatching { FtpPairingServer.serve(server.accept(), "Tablet", { login }) { _, _ -> true } } }
            val sender = runCatching {
                TransferSender(dev.strata.files.vfs.Vfs(listOf(dev.strata.files.vfs.local.LocalFileSystem())))
                    .send(Socket(InetAddress.getLoopbackAddress(), server.localPort), "Phone", listOf(dev.strata.files.vfs.VfsPath.local(java.io.File.createTempFile("pair", ".txt").apply { writeText("x"); deleteOnExit() }.absolutePath)), { _, _ -> true })
            }
            assertTrue(sender.isFailure)
            assertTrue(host.await().isFailure)
        }
    }
}
