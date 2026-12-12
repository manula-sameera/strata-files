package dev.strata.files.net.transfer

import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlinx.coroutines.launch
import kotlin.random.Random

class TransferTest {
    @get:Rule val tmp = TemporaryFolder()
    private val vfs = Vfs(listOf(LocalFileSystem()))

    private fun local(f: File) = VfsPath.local(f.absolutePath)

    /** Runs a receiver and a sender against each other on localhost. */
    private fun run(
        items: List<File>,
        accept: Boolean = true,
        senderConfirms: Boolean = true,
        wrapSenderSocket: (Socket) -> Socket = { it },
    ): Triple<Result<Int>, Result<List<VfsPath>>, Pair<String?, String?>> = runBlocking(Dispatchers.IO) {
        val inbox = tmp.newFolder("inbox-${Random.nextInt(1_000_000)}")
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            var senderCode: String? = null
            var receiverCode: String? = null
            val recv = async {
                runCatching {
                    TransferReceiver(vfs).receive(server.accept(), "Tablet", local(inbox), { code, _ -> receiverCode = code; accept })
                }
            }
            val sent = runCatching {
                TransferSender(vfs).send(
                    wrapSenderSocket(Socket(InetAddress.getLoopbackAddress(), server.localPort)), "Phone", items.map { local(it) },
                    { code, peer -> senderCode = code; assertEquals("Tablet", peer); senderConfirms },
                )
            }
            Triple(sent, recv.await(), senderCode to receiverCode)
        }
    }

    @Test fun sendsFilesAndFoldersWithMatchingCodes() {
        val src = tmp.newFolder("src")
        val big = Random(1).nextBytes(300_000)
        File(src, "big.bin").writeBytes(big)
        File(src, "album/sub").mkdirs()
        File(src, "album/sub/a.txt").writeText("hello")
        File(src, "album/b.txt").writeText("")

        val (sent, received, codes) = run(listOf(File(src, "big.bin"), File(src, "album")))
        assertEquals(3, sent.getOrThrow())
        val paths = received.getOrThrow()
        assertEquals(3, paths.size)
        assertEquals(codes.first, codes.second)
        assertTrue(codes.first!!.matches(Regex("\\d{4}")))
        val inbox = File(paths.first().path).parentFile
        assertArrayEquals(big, File(inbox, "big.bin").readBytes())
        assertEquals("hello", File(inbox, "album/sub/a.txt").readText())
        assertEquals(0L, File(inbox, "album/b.txt").length())
    }

    @Test fun declineStopsSender() {
        val f = tmp.newFile("x.txt").apply { writeText("x") }
        val (sent, received, _) = run(listOf(f), accept = false)
        assertTrue(sent.exceptionOrNull() is TransferException)
        assertEquals(emptyList<VfsPath>(), received.getOrThrow())
    }

    @Test fun senderCancellingPairingSendsNothing() {
        val f = tmp.newFile("y.txt").apply { writeText("y") }
        val (sent, received, _) = run(listOf(f), senderConfirms = false)
        assertTrue(sent.isFailure)
        assertTrue(received.isFailure) // connection closed before the offer
    }

    @Test fun tamperedDataIsDetected() {
        val f = tmp.newFile("z.bin").apply { writeBytes(Random(2).nextBytes(200_000)) }
        // Flip one byte the sender writes well after the handshake.
        val (_, received, _) = run(listOf(f)) { s -> CorruptingSocket(s, flipAt = 150_000) }
        assertTrue(received.exceptionOrNull()?.message?.contains("changed") == true)
    }

    @Test fun offerPathsAreSanitised() {
        assertEquals("etc/passwd", TransferPaths.sanitize("../../etc/passwd"))
        assertEquals("a/b", TransferPaths.sanitize("/a\\b"))
        assertEquals("file", TransferPaths.sanitize(".."))
        val decoded = decodeOffer(encodeOffer(Offer("p", listOf(OfferedFile("../evil.sh", 3)))))
        assertEquals("evil.sh", decoded.files.single().path)
    }

    @Test fun receiverGivesUpWhenSenderStallsMidFile() {
        val src = tmp.newFolder("stall")
        File(src, "big.bin").writeBytes(Random(4).nextBytes(2_000_000))
        val inbox = tmp.newFolder("stall-inbox")
        val result = runBlocking(Dispatchers.IO) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                val recv = async {
                    runCatching {
                        TransferReceiver(vfs).receive(server.accept(), "Tablet", local(inbox), { _, _ -> true }, idleTimeoutMs = 500)
                    }
                }
                // The sender's link goes quiet after ~300 KB, as a dropped Wi-Fi link would.
                val socket = Socket(InetAddress.getLoopbackAddress(), server.localPort)
                val stalling = object : Socket() {
                    override fun getInputStream() = socket.getInputStream()
                    override fun getOutputStream() = object : java.io.FilterOutputStream(socket.getOutputStream()) {
                        var sent = 0L
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            if (sent > 300_000) { Thread.sleep(3_000); throw java.io.IOException("link down") }
                            sent += len; out.write(b, off, len)
                        }
                        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                    }
                    override fun close() = socket.close()
                }
                launch { runCatching { TransferSender(vfs).send(stalling, "Phone", listOf(local(File(src, "big.bin"))), { _, _ -> true }) } }
                recv.await()
            }
        }
        val e = result.exceptionOrNull()
        assertTrue("expected a timeout failure, got $result", e is TransferException && e.message!!.contains("stopped responding"))
        assertTrue("no half file left", inbox.listFiles().isNullOrEmpty())
    }

    /**
     * A receiver that pairs and accepts, then stops reading with the socket still open (a phone that walked out of
     * Wi-Fi range): the sender's writes block once the socket buffers fill. Returns the open socket.
     */
    private fun stallingReceiver(server: ServerSocket): Socket {
        val s = server.accept()
        val input = java.io.DataInputStream(s.getInputStream().buffered())
        val output = java.io.DataOutputStream(s.getOutputStream().buffered())
        val ch = SecureChannel(input, output, Protocol.handshake(input, output, "Tablet", isSender = false))
        ch.expect(Protocol.T_OFFER)
        ch.send(Protocol.T_ANSWER, byteArrayOf(1))
        ch.flush()
        return s // never read again
    }

    private fun bigFile(name: String): File = tmp.newFile(name).apply { writeBytes(Random(5).nextBytes(32_000_000)) }

    @Test fun senderGivesUpWhenReceiverStopsReading() {
        val f = bigFile("stall-send.bin")
        val started = System.nanoTime()
        val result = runBlocking(Dispatchers.IO) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                server.receiveBufferSize = 16 * 1024
                val peer = async { stallingReceiver(server) }
                val socket = Socket().apply { sendBufferSize = 16 * 1024; connect(server.localSocketAddress) }
                val sent = runCatching { TransferSender(vfs).send(socket, "Phone", listOf(local(f)), { _, _ -> true }, idleTimeoutMs = 500) }
                peer.await().close()
                sent
            }
        }
        val e = result.exceptionOrNull()
        assertTrue("expected a stall failure, got $result", e is TransferException && e.message!!.contains("stopped responding"))
        assertTrue("gave up promptly", System.nanoTime() - started < 20_000_000_000L)
    }

    @Test fun cancellingASenderBlockedOnWriteStopsIt() {
        val f = bigFile("stall-cancel.bin")
        runBlocking(Dispatchers.IO) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                server.receiveBufferSize = 16 * 1024
                val peer = async { stallingReceiver(server) }
                val socket = Socket().apply { sendBufferSize = 16 * 1024; connect(server.localSocketAddress) }
                // A long idle limit: only cancelling can stop it within the test's time.
                val job = launch { TransferSender(vfs).send(socket, "Phone", listOf(local(f)), { _, _ -> true }, idleTimeoutMs = 600_000) }
                val receiver = peer.await()
                kotlinx.coroutines.delay(1_000) // let it fill the buffers and block in write()
                val finished = kotlinx.coroutines.withTimeoutOrNull(5_000) { job.cancelAndJoin() }
                receiver.close()
                assertTrue("cancel ended the blocked send", finished != null)
                assertTrue(socket.isClosed)
            }
        }
    }
}

/** Socket whose output stream flips one byte at [flipAt], to simulate tampering on the network. */
private class CorruptingSocket(private val inner: Socket, private val flipAt: Long) : Socket() {
    override fun getInputStream(): InputStream = inner.getInputStream()
    override fun getOutputStream(): java.io.OutputStream = object : java.io.FilterOutputStream(inner.getOutputStream()) {
        var pos = 0L
        override fun write(b: Int) {
            out.write(if (pos++ == flipAt) b xor 0x01 else b)
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            for (i in off until off + len) write(b[i].toInt())
        }
    }
    override fun close() = inner.close()

}

