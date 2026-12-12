package dev.strata.files.net.transfer

import dev.strata.files.vfs.FileOperations
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import dev.strata.files.vfs.bestEffort

/** One file in an offer. [path] is relative, `/`-separated and already sanitised. */
data class OfferedFile(val path: String, val size: Long)

data class Offer(val senderName: String, val files: List<OfferedFile>) {
    val totalBytes: Long get() = files.sumOf { it.size }
}

class TransferException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Device-to-device transfer over a TCP socket on the local network.
 *
 * Handshake: each side sends a fresh X25519 public key. Both derive the same keys with HKDF-SHA256 and a
 * 4-digit pairing code from the transcript; the people holding the phones compare the codes, which defeats
 * a machine in the middle (it would get different codes on each side). After that everything travels in
 * AES-256-GCM frames with one key per direction and a counter nonce, so frames can't be altered, replayed
 * or reordered.
 */
internal object Protocol {
    const val MAGIC = "STRATA-XFER/1"
    const val MAX_FRAME = 1 shl 20
    const val CHUNK = 64 * 1024

    const val T_OFFER = 1
    const val T_ANSWER = 2
    const val T_DATA = 3
    const val T_FILE_END = 4
    const val T_DONE = 5

    class Keys(val sendKey: ByteArray, val recvKey: ByteArray, val code: String, val peerName: String)

    /** [isSender] decides which derived key is used in which direction. */
    fun handshake(input: DataInputStream, output: DataOutputStream, myName: String, isSender: Boolean, magic: String = MAGIC): Keys {
        val random = SecureRandom()
        val priv = X25519PrivateKeyParameters(random)
        val pub = priv.generatePublicKey().encoded
        output.writeUTF(magic)
        output.writeBoolean(isSender)
        output.write(pub)
        output.writeUTF(myName.take(64))
        output.flush()

        if (input.readUTF() != magic) throw TransferException("The other device isn't running a compatible Strata Files")
        val peerIsSender = input.readBoolean()
        if (peerIsSender == isSender) throw TransferException("Both devices are trying to ${if (isSender) "send" else "receive"}")
        val peerPub = ByteArray(32).also { input.readFully(it) }
        val peerName = input.readUTF().take(64)

        val shared = ByteArray(32)
        X25519Agreement().apply { init(priv) }.calculateAgreement(X25519PublicKeyParameters(peerPub, 0), shared, 0)
        if (shared.all { it == 0.toByte() }) throw TransferException("Pairing failed")

        val senderPub = if (isSender) pub else peerPub
        val receiverPub = if (isSender) peerPub else pub
        val transcript = MessageDigest.getInstance("SHA-256").run {
            update(magic.toByteArray()); update(senderPub); update(receiverPub); digest()
        }
        val keys = hkdf(shared, transcript, "keys", 64)
        val s2r = keys.copyOfRange(0, 32)
        val r2s = keys.copyOfRange(32, 64)
        val sas = ByteBuffer.wrap(hkdf(shared, transcript, "pairing code", 4)).int.toLong() and 0xffffffffL
        val code = "%04d".format(sas % 10_000)
        return if (isSender) Keys(s2r, r2s, code, peerName) else Keys(r2s, s2r, code, peerName)
    }

    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, len: Int): ByteArray =
        ByteArray(len).also { HKDFBytesGenerator(SHA256Digest()).apply { init(HKDFParameters(ikm, salt, info.toByteArray())) }.generateBytes(it, 0, len) }
}

/** Encrypted, ordered message channel built on the handshake keys. */
internal class SecureChannel(private val input: DataInputStream, private val output: DataOutputStream, keys: Protocol.Keys) {
    private val sendKey = SecretKeySpec(keys.sendKey, "AES")
    private val recvKey = SecretKeySpec(keys.recvKey, "AES")
    private var sendCounter = 0L
    private var recvCounter = 0L

    private fun nonce(counter: Long) = ByteBuffer.allocate(12).putInt(0).putLong(counter).array()

    fun send(type: Int, payload: ByteArray, off: Int = 0, len: Int = payload.size) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, sendKey, GCMParameterSpec(128, nonce(sendCounter++)))
        c.updateAAD(byteArrayOf(type.toByte()))
        val ct = c.doFinal(payload, off, len)
        output.writeByte(type)
        output.writeInt(ct.size)
        output.write(ct)
    }

    fun flush() = output.flush()

    fun receive(): Pair<Int, ByteArray> {
        val type: Int
        val ct: ByteArray
        try {
            type = input.readUnsignedByte()
            val len = input.readInt()
            if (len < 16 || len > Protocol.MAX_FRAME + 16) throw TransferException("Bad frame from the other device")
            ct = ByteArray(len).also { input.readFully(it) }
        } catch (e: SocketTimeoutException) {
            throw TransferException("The other phone stopped responding", e)
        }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, recvKey, GCMParameterSpec(128, nonce(recvCounter++)))
        c.updateAAD(byteArrayOf(type.toByte()))
        val pt = try {
            c.doFinal(ct)
        } catch (e: AEADBadTagException) {
            throw TransferException("Data was changed on the way; transfer stopped", e)
        }
        return type to pt
    }

    fun expect(type: Int): ByteArray {
        val (t, p) = receive()
        if (t != type) throw TransferException("Unexpected message from the other device")
        return p
    }
}

object TransferPaths {
    /** Relative path made safe: no `..`, no absolute parts, no control characters. Never blank. */
    fun sanitize(raw: String): String {
        val parts = raw.replace('\\', '/').split('/')
            .map { it.replace(Regex("[\\u0000-\\u001f:*?\"<>|]"), "_").trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
        return parts.joinToString("/").ifEmpty { "file" }
    }
}

/** Sending side. */
class TransferSender(private val vfs: Vfs) {
    /**
     * Pairs over [socket], waits for [confirmCode] (the user compares the code on both screens),
     * then sends [items] (files or whole folders). Returns the number of files sent.
     * Throws [TransferException] if the receiver declines or the link breaks.
     */
    suspend fun send(
        socket: Socket,
        myName: String,
        items: List<VfsPath>,
        confirmCode: suspend (code: String, peerName: String) -> Boolean,
        idleTimeoutMs: Int = IDLE_TIMEOUT_MS,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): Int = withContext(Dispatchers.IO) {
        val files = mutableListOf<Pair<VfsEntry, String>>()
        fun walk(e: VfsEntry, rel: String) {
            if (e.isDirectory) vfs.provider(e.path).list(e.path).forEach { walk(it, "$rel/${it.name}") }
            else files += e to TransferPaths.sanitize(rel)
        }
        for (p in items) vfs.provider(p).stat(p)?.let { walk(it, it.name) }
        if (files.isEmpty()) throw TransferException("Nothing to send")

        val watch = LinkWatch(socket, idleTimeoutMs)
        socket.use { s -> watch.guard {
            val input = DataInputStream(s.getInputStream().buffered())
            val output = DataOutputStream(watch.counting(s.getOutputStream()).buffered())
            val keys = Protocol.handshake(input, output, myName, isSender = true)
            if (!confirmCode(keys.code, keys.peerName)) throw TransferException("Pairing cancelled")
            val ch = SecureChannel(input, output, keys)
            // The receiver's person may still be reading the code, so allow them the prompt's time to answer…
            s.soTimeout = PROMPT_TIMEOUT_MS

            ch.send(Protocol.T_OFFER, encodeOffer(Offer(myName, files.map { (e, rel) -> OfferedFile(rel, e.size) })))
            ch.flush()
            if (ch.expect(Protocol.T_ANSWER).firstOrNull() != 1.toByte()) throw TransferException("${keys.peerName} declined the files")
            // …then a quiet link means it dropped: fail with a message instead of waiting forever. Reads time out
            // on their own; a write blocked on a receiver that stopped reading is caught by the watch.
            s.soTimeout = idleTimeoutMs
            watch.watching = true

            val total = files.sumOf { it.first.size }
            var done = 0L
            onProgress(0, total)
            val buf = ByteArray(Protocol.CHUNK)
            for ((e, _) in files) {
                vfs.provider(e.path).openInput(e.path).use { inp ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = inp.read(buf)
                        if (n < 0) break
                        ch.send(Protocol.T_DATA, buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
                ch.send(Protocol.T_FILE_END, ByteArray(0))
            }
            ch.flush()
            watch.watching = false
            ch.expect(Protocol.T_DONE)
            files.size
        } }
    }
}

/** Receiving side. */
class TransferReceiver(private val vfs: Vfs) {
    /**
     * Pairs over [socket] and asks [decide] with the pairing code and the offer; the user accepts only if the
     * code matches the sender's screen. Accepted files land in [targetDir] (names that exist get " (1)").
     * Returns the saved paths.
     */
    suspend fun receive(
        socket: Socket,
        myName: String,
        targetDir: VfsPath,
        decide: suspend (code: String, offer: Offer) -> Boolean,
        idleTimeoutMs: Int = IDLE_TIMEOUT_MS,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): List<VfsPath> = withContext(Dispatchers.IO) {
        socket.use { s -> LinkWatch(s, idleTimeoutMs).guard {
            val input = DataInputStream(s.getInputStream().buffered())
            val output = DataOutputStream(s.getOutputStream().buffered())
            val keys = Protocol.handshake(input, output, myName, isSender = false)
            val ch = SecureChannel(input, output, keys)
            val offer = decodeOffer(ch.expect(Protocol.T_OFFER))
            val ok = decide(keys.code, offer)
            ch.send(Protocol.T_ANSWER, byteArrayOf(if (ok) 1 else 0))
            ch.flush()
            if (!ok) return@guard emptyList()
            s.soTimeout = idleTimeoutMs

            val provider = vfs.provider(targetDir)
            val saved = mutableListOf<VfsPath>()
            var done = 0L
            onProgress(0, offer.totalBytes)
            for (f in offer.files) {
                val segments = TransferPaths.sanitize(f.path).split('/')
                var dir = targetDir
                for (seg in segments.dropLast(1)) {
                    dir = dir.child(seg)
                    if (provider.stat(dir) == null) provider.createDirectory(dir)
                }
                val name = segments.last()
                val target = if (provider.stat(dir.child(name)) == null) dir.child(name) else FileOperations.uniqueName(provider, dir, name)
                var written = 0L
                try {
                    provider.openOutput(target).use { out ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val (type, data) = ch.receive()
                            if (type == Protocol.T_FILE_END) break
                            if (type != Protocol.T_DATA) throw TransferException("Unexpected message from the other device")
                            written += data.size
                            if (written > f.size) throw TransferException("${f.path} is larger than announced")
                            out.write(data)
                            done += data.size
                            onProgress(done, offer.totalBytes)
                        }
                    }
                    if (written != f.size) throw TransferException("${f.path} arrived incomplete")
                } catch (e: Exception) {
                    bestEffort { provider.delete(target, recursive = false) } // no half files left behind
                    throw e
                }
                saved += target
            }
            ch.send(Protocol.T_DONE, ByteArray(0))
            ch.flush()
            saved
        } }
    }
}

/**
 * Guards blocking socket I/O. Cancelling the coroutine closes the socket, which unblocks a read or write stuck in the
 * kernel (they don't notice cancellation otherwise). While [watching], bytes written through [counting] must move at
 * least once per [idleTimeoutMs]: a write blocked on a peer that stopped reading only fails after many minutes of TCP
 * retries, so the watch closes the socket and the transfer fails with "The other phone stopped responding".
 */
internal class LinkWatch(private val socket: Socket, private val idleTimeoutMs: Int) {
    private val written = AtomicLong()
    @Volatile var watching = false
    @Volatile private var stalled = false

    fun counting(out: OutputStream): OutputStream = object : FilterOutputStream(out) {
        override fun write(b: Int) { out.write(b); written.incrementAndGet() }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); written.addAndGet(len.toLong()) }
    }

    suspend fun <T> guard(block: suspend () -> T): T = coroutineScope {
        val watcher = launch {
            try {
                val tick = (idleTimeoutMs / 4L).coerceIn(50L, 1_000L)
                var last = written.get()
                var since = System.nanoTime()
                while (true) {
                    delay(tick)
                    val now = System.nanoTime()
                    val w = written.get()
                    if (!watching || w != last) { last = w; since = now; continue }
                    if (now - since >= idleTimeoutMs * 1_000_000L) { stalled = true; bestEffort { socket.close() }; break }
                }
            } finally {
                // Cancelled (the transfer ended, failed or was cancelled): a blocked call must not outlive it.
                bestEffort { socket.close() }
            }
        }
        try {
            block()
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive() // closed because we were cancelled: report that, not an I/O error
            if (stalled) throw TransferException("The other phone stopped responding", e)
            throw e
        } finally {
            watcher.cancel()
        }
    }
}

/** A data phase with no bytes for this long counts as a dropped link. */
const val IDLE_TIMEOUT_MS = 30_000

/** How long the sender waits for the receiving person to accept (matches the app's prompt expiry, plus slack). */
internal const val PROMPT_TIMEOUT_MS = 150_000

internal fun encodeOffer(o: Offer): ByteArray = ByteArrayOutputStream().also { bos ->
    DataOutputStream(bos).use { d ->
        d.writeUTF(o.senderName)
        d.writeInt(o.files.size)
        o.files.forEach { d.writeUTF(it.path); d.writeLong(it.size) }
    }
}.toByteArray()

internal fun decodeOffer(b: ByteArray): Offer = DataInputStream(ByteArrayInputStream(b)).use { d ->
    val name = d.readUTF()
    val n = d.readInt()
    if (n !in 0..100_000) throw TransferException("Bad offer")
    Offer(name, List(n) {
        val path = TransferPaths.sanitize(d.readUTF())
        val size = d.readLong()
        if (size < 0) throw TransferException("Bad offer")
        OfferedFile(path, size)
    })
}
