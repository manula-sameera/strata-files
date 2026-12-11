package dev.strata.files.crypto

import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import dev.strata.files.vfs.bestEffort

/** Thrown when decryption fails on the first chunk: almost always a wrong password. */
class WrongPasswordException : IOException("Wrong password, or the file is damaged")

/** Thrown when a later chunk fails, the file is cut short, or the header is not ours. */
class DamagedFileException(message: String) : IOException(message)

/**
 * Single-file encryption, format version 1 (see docs/ENCRYPTION.md).
 *
 * ```
 * header (38 bytes)
 *   0  4  magic "SFEN"
 *   4  1  version = 1
 *   5  1  KDF id = 1: PBKDF2-HMAC-SHA256, 256-bit key
 *   6  4  iterations, big-endian
 *  10 16  salt
 *  26  4  chunk size in plaintext bytes, big-endian (65536)
 *  30  8  nonce prefix (random per file)
 * body: chunks 0, 1, 2 ... each AES-256-GCM with a 128-bit tag
 *   nonce = nonce prefix || chunk index (4 bytes, big-endian)
 *   AAD   = header || chunk index (4 bytes) || final flag (1 byte: 1 on the last chunk, else 0)
 *   every chunk but the last holds exactly `chunk size` plaintext bytes; the last holds 0..chunk size
 * ```
 * Binding the header, the index and the final flag into each tag means reordering, dropping, truncating or
 * appending chunks, or editing the header, all fail authentication.
 *
 * Passwords are taken as [CharArray] and only used to derive the key; this class never stores or logs them.
 */
object FileCrypto {
    const val EXTENSION = "senc"
    const val DEFAULT_ITERATIONS = 600_000
    const val CHUNK_SIZE = 64 * 1024
    internal const val HEADER_SIZE = 38
    private const val TAG_BYTES = 16
    private val MAGIC = byteArrayOf('S'.code.toByte(), 'F'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte())
    private const val VERSION: Byte = 1
    private const val KDF_PBKDF2_SHA256: Byte = 1
    /** Refuse headers that would make key derivation take minutes (or be too weak). */
    private val ITERATION_RANGE = 10_000..10_000_000

    /** True when [head] (the first bytes of a file) starts with our magic and a known version. */
    fun looksEncrypted(head: ByteArray): Boolean =
        head.size >= 5 && head.copyOfRange(0, 4).contentEquals(MAGIC) && head[4] == VERSION

    fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            try {
                return SecretKeySpec(raw, "AES")
            } finally {
                raw.fill(0)
            }
        } finally {
            spec.clearPassword()
        }
    }

    /** Wraps [out]: bytes written are encrypted; [OutputStream.close] writes the final chunk and closes [out]. */
    fun encrypt(
        out: OutputStream,
        password: CharArray,
        iterations: Int = DEFAULT_ITERATIONS,
        random: SecureRandom = SecureRandom(),
    ): OutputStream {
        require(iterations in ITERATION_RANGE) { "iterations out of range" }
        val salt = ByteArray(16).also(random::nextBytes)
        val prefix = ByteArray(8).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_SIZE)
            .put(MAGIC).put(VERSION).put(KDF_PBKDF2_SHA256).putInt(iterations).put(salt).putInt(CHUNK_SIZE).put(prefix)
            .array()
        val key = deriveKey(password, salt, iterations)
        out.write(header)
        return EncryptingStream(out, key, header, prefix)
    }

    /** Wraps [input] (positioned at the header) and returns the plaintext. Wrong passwords fail on the first read. */
    fun decrypt(input: InputStream, password: CharArray): InputStream {
        val din = DataInputStream(input)
        val header = ByteArray(HEADER_SIZE)
        try {
            din.readFully(header)
        } catch (e: EOFException) {
            throw DamagedFileException("Not an encrypted file")
        }
        if (!looksEncrypted(header)) throw DamagedFileException("Not an encrypted file, or a newer format")
        val b = ByteBuffer.wrap(header)
        b.position(5)
        if (b.get() != KDF_PBKDF2_SHA256) throw DamagedFileException("Unknown key format")
        val iterations = b.int
        if (iterations !in ITERATION_RANGE) throw DamagedFileException("Unsupported key settings")
        val salt = ByteArray(16).also { b.get(it) }
        val chunk = b.int
        if (chunk != CHUNK_SIZE) throw DamagedFileException("Unsupported chunk size")
        val prefix = ByteArray(8).also { b.get(it) }
        return DecryptingStream(din, deriveKey(password, salt, iterations), header, prefix)
    }

    private fun nonce(prefix: ByteArray, index: Int) = ByteBuffer.allocate(12).put(prefix).putInt(index).array()

    private fun aad(header: ByteArray, index: Int, final: Boolean) =
        ByteBuffer.allocate(header.size + 5).put(header).putInt(index).put(if (final) 1 else 0).array()

    private fun cipher(mode: Int, key: SecretKeySpec, prefix: ByteArray, header: ByteArray, index: Int, final: Boolean): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(TAG_BYTES * 8, nonce(prefix, index)))
            updateAAD(aad(header, index, final))
        }

    private class EncryptingStream(
        private val out: OutputStream,
        private val key: SecretKeySpec,
        private val header: ByteArray,
        private val prefix: ByteArray,
    ) : OutputStream() {
        private val buf = ByteArray(CHUNK_SIZE)
        private var fill = 0
        private var index = 0
        private var closed = false

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            check(!closed) { "closed" }
            var o = off
            var left = len
            while (left > 0) {
                // A full buffer is only flushed once more data arrives, so the last chunk is always known.
                if (fill == CHUNK_SIZE) emit(final = false)
                val n = minOf(left, CHUNK_SIZE - fill)
                System.arraycopy(b, o, buf, fill, n)
                fill += n
                o += n
                left -= n
            }
        }

        private fun emit(final: Boolean) {
            if (index == -1) throw IOException("file too large")
            out.write(cipher(Cipher.ENCRYPT_MODE, key, prefix, header, index, final).doFinal(buf, 0, fill))
            fill = 0
            index = if (index == Int.MAX_VALUE) -1 else index + 1
        }

        override fun flush() = out.flush()

        override fun close() {
            if (closed) return
            closed = true
            try {
                emit(final = true)
            } finally {
                buf.fill(0)
                out.close()
            }
        }
    }

    private class DecryptingStream(
        private val input: DataInputStream,
        private val key: SecretKeySpec,
        private val header: ByteArray,
        private val prefix: ByteArray,
    ) : InputStream() {
        private val block = ByteArray(CHUNK_SIZE + TAG_BYTES)
        private var plain = ByteArray(0)
        private var pos = 0
        private var index = 0
        private var done = false
        /** A byte read ahead to find out whether the previous block was the last. */
        private var peeked = -1

        private fun readBlock(): Int {
            var n = 0
            if (peeked >= 0) {
                block[0] = peeked.toByte()
                peeked = -1
                n = 1
            }
            while (n < block.size) {
                val r = input.read(block, n, block.size - n)
                if (r < 0) break
                n += r
            }
            return n
        }

        private fun next(): Boolean {
            if (done) return false
            val n = readBlock()
            if (n < TAG_BYTES) throw DamagedFileException("The file is cut short")
            val final = n < block.size || input.read().also { peeked = it } < 0
            try {
                plain = cipher(Cipher.DECRYPT_MODE, key, prefix, header, index, final).doFinal(block, 0, n)
            } catch (e: AEADBadTagException) {
                throw if (index == 0) WrongPasswordException() else DamagedFileException("The file is damaged (part ${index + 1})")
            } catch (e: GeneralSecurityException) {
                throw DamagedFileException("The file is damaged")
            }
            pos = 0
            index++
            if (final) done = true
            return true
        }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= plain.size) if (!next()) return -1
            val n = minOf(len, plain.size - pos)
            System.arraycopy(plain, pos, b, off, n)
            pos += n
            return n
        }

        override fun close() {
            plain.fill(0)
            input.close()
        }
    }

    // ---- whole files on any backend ----

    /**
     * Encrypts [source] into [target] (both on any provider in [vfs]). On failure or cancellation the partial
     * [target] is deleted. [password] is not cleared; the caller owns it.
     */
    suspend fun encryptFile(vfs: Vfs, source: VfsPath, target: VfsPath, password: CharArray, onProgress: (OperationProgress) -> Unit = {}, iterations: Int = DEFAULT_ITERATIONS) =
        transform(vfs, source, target) { input, output, size -> pump(input, encrypt(output, password, iterations), source, size, onProgress) }

    /** Decrypts [source] into [target]; a wrong password throws [WrongPasswordException] and leaves no [target]. */
    suspend fun decryptFile(vfs: Vfs, source: VfsPath, target: VfsPath, password: CharArray, onProgress: (OperationProgress) -> Unit = {}) =
        transform(vfs, source, target) { input, output, size -> pump(decrypt(input, password), output, source, size, onProgress) }

    private suspend fun transform(vfs: Vfs, source: VfsPath, target: VfsPath, body: suspend (InputStream, OutputStream, Long) -> Unit) {
        val src = vfs.provider(source)
        val dst = vfs.provider(target)
        if (dst.stat(target) != null) throw VfsException("already exists: ${target.name}")
        val size = src.stat(source)?.size ?: 0
        var ok = false
        try {
            src.openInput(source).use { input ->
                // Decrypt checks the password on the first chunk, before the target is created.
                val buffered = input.buffered(CHUNK_SIZE + 64)
                body(buffered, LazyOutput { dst.openOutput(target) }, size)
            }
            // An empty plaintext writes nothing; the target must still exist.
            if (dst.stat(target) == null) dst.openOutput(target).close()
            ok = true
        } finally {
            if (!ok) bestEffort { dst.delete(target, recursive = false) }
        }
    }

    private suspend fun pump(input: InputStream, output: OutputStream, source: VfsPath, size: Long, onProgress: (OperationProgress) -> Unit) {
        var done = 0L
        input.use { i ->
            output.use { o ->
                val buf = ByteArray(CHUNK_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = i.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    done += n
                    onProgress(OperationProgress(source.name, 0, 1, done.coerceAtMost(size), size))
                }
            }
        }
    }

    /** Opens the real output on the first write or close, so nothing is created if reading fails first. */
    private class LazyOutput(private val open: () -> OutputStream) : OutputStream() {
        private var real: OutputStream? = null
        private fun out() = real ?: open().also { real = it }
        override fun write(b: Int) = out().write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = out().write(b, off, len)
        override fun flush() { real?.flush() }
        override fun close() { real?.close() }
    }

    /** For tests: encrypts a byte array. */
    internal fun encryptBytes(data: ByteArray, password: CharArray, iterations: Int, random: SecureRandom = SecureRandom()): ByteArray {
        val bos = ByteArrayOutputStream()
        encrypt(bos, password, iterations, random).use { it.write(data) }
        return bos.toByteArray()
    }
}
