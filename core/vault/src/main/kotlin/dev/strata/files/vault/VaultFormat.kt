package dev.strata.files.vault

import dev.strata.files.crypto.FileCrypto
import dev.strata.files.crypto.WrongPasswordException
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.VfsProvider
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The keys of an unlocked vault. Held in memory only, and wiped by [close]. */
class VaultKeys internal constructor(master: ByteArray) : AutoCloseable {
    internal val content: ByteArray = hmac(master, "strata-vault content")
    internal val names: ByteArray = hmac(master, "strata-vault names")
    internal val nameNonce: ByteArray = hmac(master, "strata-vault name nonce")

    override fun close() {
        content.fill(0); names.fill(0); nameNonce.fill(0)
    }

    private companion object {
        fun hmac(key: ByteArray, label: String): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(label.toByteArray())
    }
}

/**
 * The vault format (docs/ENCRYPTION.md, "Vaults"): a key file holding a random master key wrapped under a password,
 * file and folder names encrypted with a synthetic nonce, and file contents in 64 KiB AES-256-GCM chunks.
 */
object VaultFormat {
    const val KEY_FILE = "vault.strata"
    const val CHUNK = 64 * 1024
    const val TAG = 16
    /** Magic, version, nonce prefix. */
    const val FILE_HEADER = 13
    /** Longest name, in UTF-8 bytes, that still fits 255 characters once encrypted and encoded. */
    const val MAX_NAME_BYTES = 131

    private val KEY_MAGIC = "SFVK".toByteArray()
    private val FILE_MAGIC = "SFVF".toByteArray()
    private const val VERSION: Byte = 1
    private const val KDF_PBKDF2: Byte = 1
    private const val KEY_HEADER = 4 + 1 + 1 + 4 + 16 // magic, version, kdf, iterations, salt
    private val ITERATIONS = 10_000..10_000_000

    // ---- key file ----

    fun keyFile(iterations: Int, password: CharArray, master: ByteArray, random: SecureRandom = SecureRandom()): ByteArray {
        require(iterations in ITERATIONS)
        val salt = ByteArray(16).also(random::nextBytes)
        val header = ByteBuffer.allocate(KEY_HEADER).put(KEY_MAGIC).put(VERSION).put(KDF_PBKDF2).putInt(iterations).put(salt).array()
        val nonce = ByteArray(12).also(random::nextBytes)
        val kek = FileCrypto.deriveKey(password, salt, iterations)
        val wrapped = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, kek, GCMParameterSpec(TAG * 8, nonce))
            updateAAD(header)
            doFinal(master)
        }
        return header + nonce + wrapped
    }

    /** Unwraps the master key; [WrongPasswordException] when the password (or the file) is wrong. */
    fun unlock(keyFile: ByteArray, password: CharArray): VaultKeys {
        if (keyFile.size != KEY_HEADER + 12 + 32 + TAG || !keyFile.copyOfRange(0, 4).contentEquals(KEY_MAGIC)) {
            throw VfsException("This folder isn't a vault, or it is damaged")
        }
        if (keyFile[4] != VERSION || keyFile[5] != KDF_PBKDF2) throw VfsException("This vault needs a newer version of Strata")
        val b = ByteBuffer.wrap(keyFile, 6, KEY_HEADER - 6)
        val iterations = b.int
        if (iterations !in ITERATIONS) throw VfsException("This vault's key settings aren't supported")
        val salt = ByteArray(16).also { b.get(it) }
        val header = keyFile.copyOfRange(0, KEY_HEADER)
        val nonce = keyFile.copyOfRange(KEY_HEADER, KEY_HEADER + 12)
        val kek = FileCrypto.deriveKey(password, salt, iterations)
        val master = try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, kek, GCMParameterSpec(TAG * 8, nonce))
                updateAAD(header)
                doFinal(keyFile, KEY_HEADER + 12, keyFile.size - KEY_HEADER - 12)
            }
        } catch (e: AEADBadTagException) {
            throw WrongPasswordException()
        }
        try {
            return VaultKeys(master)
        } finally {
            master.fill(0)
        }
    }

    /** Creates a vault in the empty (or new) folder [dir]. */
    fun create(provider: VfsProvider, dir: VfsPath, password: CharArray, iterations: Int = FileCrypto.DEFAULT_ITERATIONS): VaultKeys {
        val existing = provider.stat(dir)
        if (existing == null) provider.createDirectory(dir)
        else if (!existing.isDirectory || provider.list(dir).isNotEmpty()) throw VfsException("Choose a new or empty folder for the vault")
        val master = ByteArray(32).also(SecureRandom()::nextBytes)
        try {
            provider.openOutput(dir.child(KEY_FILE)).use { it.write(keyFile(iterations, password, master)) }
            return VaultKeys(master)
        } finally {
            master.fill(0)
        }
    }

    fun open(provider: VfsProvider, dir: VfsPath, password: CharArray): VaultKeys {
        val bytes = try {
            provider.openInput(dir.child(KEY_FILE)).use { it.readBytes() }
        } catch (e: Exception) {
            throw VfsException("This folder isn't a vault", e)
        }
        return unlock(bytes, password)
    }

    /** Re-wraps the same master key under [new]; the vault's files are untouched. */
    fun changePassword(provider: VfsProvider, dir: VfsPath, old: CharArray, new: CharArray, iterations: Int = FileCrypto.DEFAULT_ITERATIONS) {
        val path = dir.child(KEY_FILE)
        val bytes = provider.openInput(path).use { it.readBytes() }
        val master = unwrapMaster(bytes, old)
        try {
            val next = keyFile(iterations, new, master)
            provider.openOutput(path).use { it.write(next) }
        } finally {
            master.fill(0)
        }
    }

    private fun unwrapMaster(keyFile: ByteArray, password: CharArray): ByteArray {
        unlock(keyFile, password).close() // validates the file and the password
        val b = ByteBuffer.wrap(keyFile, 6, KEY_HEADER - 6)
        val iterations = b.int
        val salt = ByteArray(16).also { b.get(it) }
        val kek = FileCrypto.deriveKey(password, salt, iterations)
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, kek, GCMParameterSpec(TAG * 8, keyFile.copyOfRange(KEY_HEADER, KEY_HEADER + 12)))
            updateAAD(keyFile.copyOfRange(0, KEY_HEADER))
            doFinal(keyFile, KEY_HEADER + 12, keyFile.size - KEY_HEADER - 12)
        }
    }

    // ---- names ----

    /**
     * Deterministic: the nonce is an HMAC of the name, so the same name always encrypts the same way and a path maps to
     * its stored path without listing folders. Lowercase base32 keeps names distinct on case-insensitive storage.
     */
    fun encryptName(keys: VaultKeys, name: String): String {
        val plain = name.toByteArray(Charsets.UTF_8)
        if (plain.size > MAX_NAME_BYTES) throw VfsException("Name is too long for a vault")
        val nonce = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(keys.nameNonce, "HmacSHA256")) }.doFinal(plain).copyOf(12)
        val sealed = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.names, "AES"), GCMParameterSpec(TAG * 8, nonce))
            updateAAD(NAME_AAD)
            doFinal(plain)
        }
        return Base32.encode(nonce + sealed)
    }

    /** The plain name, or null when [stored] isn't one of this vault's names. */
    fun decryptName(keys: VaultKeys, stored: String): String? {
        val raw = Base32.decode(stored) ?: return null
        if (raw.size < 12 + TAG) return null
        return try {
            val plain = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.names, "AES"), GCMParameterSpec(TAG * 8, raw, 0, 12))
                updateAAD(NAME_AAD)
                doFinal(raw, 12, raw.size - 12)
            }
            String(plain, Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    private val NAME_AAD = "strata-vault name v1".toByteArray()

    // ---- contents ----

    /** Plaintext size of a stored file of [stored] bytes, or -1 when that can't be a vault file. */
    fun plainSize(stored: Long): Long {
        val payload = stored - FILE_HEADER
        if (payload < TAG) return -1
        val chunks = (payload + CHUNK + TAG - 1) / (CHUNK + TAG)
        return payload - chunks * TAG
    }

    /** Wraps [out]: what is written is stored encrypted; [OutputStream.close] writes the last chunk. */
    fun encrypt(out: OutputStream, keys: VaultKeys, random: SecureRandom = SecureRandom()): OutputStream {
        val prefix = ByteArray(8).also(random::nextBytes)
        val header = ByteBuffer.allocate(FILE_HEADER).put(FILE_MAGIC).put(VERSION).put(prefix).array()
        out.write(header)
        return Encrypting(out, SecretKeySpec(keys.content, "AES"), header, prefix)
    }

    /**
     * Reads a stored file. [input] starts at byte 0 when [startChunk] is 0, else at the start of that chunk, with
     * [header] read beforehand; [storedSize] tells which chunk is the last one.
     */
    fun decrypt(input: InputStream, keys: VaultKeys, storedSize: Long, startChunk: Long = 0, header: ByteArray? = null): InputStream {
        val din = DataInputStream(input)
        val head = header ?: ByteArray(FILE_HEADER).also {
            try { din.readFully(it) } catch (e: EOFException) { throw IOException("This vault file is damaged") }
        }
        if (!head.copyOfRange(0, 4).contentEquals(FILE_MAGIC) || head[4] != VERSION) throw IOException("This vault file is damaged")
        val payload = storedSize - FILE_HEADER
        val chunks = maxOf(1, (payload + CHUNK + TAG - 1) / (CHUNK + TAG))
        return Decrypting(din, SecretKeySpec(keys.content, "AES"), head, head.copyOfRange(5, 13), startChunk, chunks - 1)
    }

    /** Reads the header of a stored file (for [decrypt] with a start chunk). */
    fun readHeader(input: InputStream): ByteArray = ByteArray(FILE_HEADER).also {
        try { DataInputStream(input).readFully(it) } catch (e: EOFException) { throw IOException("This vault file is damaged") }
    }

    private fun cipher(mode: Int, key: SecretKeySpec, prefix: ByteArray, header: ByteArray, index: Long, final: Boolean): Cipher {
        if (index > Int.MAX_VALUE) throw IOException("File too large for a vault")
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(TAG * 8, ByteBuffer.allocate(12).put(prefix).putInt(index.toInt()).array()))
            updateAAD(ByteBuffer.allocate(header.size + 5).put(header).putInt(index.toInt()).put(if (final) 1 else 0).array())
        }
    }

    private class Encrypting(out: OutputStream, private val key: SecretKeySpec, private val header: ByteArray, private val prefix: ByteArray) : FilterOutputStream(out) {
        private val buf = ByteArray(CHUNK)
        private var filled = 0
        private var index = 0L
        private var closed = false

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            while (left > 0) {
                // A full buffer is only written once more data shows it isn't the last chunk.
                if (filled == CHUNK) emit(final = false)
                val n = minOf(left, CHUNK - filled)
                System.arraycopy(b, o, buf, filled, n)
                filled += n; o += n; left -= n
            }
        }

        private fun emit(final: Boolean) {
            out.write(cipher(Cipher.ENCRYPT_MODE, key, prefix, header, index, final).doFinal(buf, 0, filled))
            index++
            filled = 0
        }

        override fun flush() = out.flush()

        override fun close() {
            if (closed) return
            closed = true
            try {
                emit(final = true)
                out.flush()
            } finally {
                buf.fill(0)
                out.close()
            }
        }
    }

    private class Decrypting(
        private val input: DataInputStream,
        private val key: SecretKeySpec,
        private val header: ByteArray,
        private val prefix: ByteArray,
        private var index: Long,
        private val last: Long,
    ) : InputStream() {
        private var plain = ByteArray(0)
        private var pos = 0
        private var done = false
        private val block = ByteArray(CHUNK + TAG)

        private fun next(): Boolean {
            if (done) return false
            if (index > last) { done = true; return false }
            val final = index == last
            var n = 0
            while (n < block.size) {
                val r = input.read(block, n, block.size - n)
                if (r < 0) break
                n += r
            }
            if (n < TAG || (!final && n < block.size)) throw IOException("This vault file is damaged (cut short)")
            plain = try {
                cipher(Cipher.DECRYPT_MODE, key, prefix, header, index, final).doFinal(block, 0, n)
            } catch (e: AEADBadTagException) {
                throw IOException("This vault file is damaged or was changed")
            }
            if (final && input.read() >= 0) throw IOException("This vault file is damaged (extra data)")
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
}

/** RFC 4648 base32 in lowercase, no padding. */
internal object Base32 {
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz234567"

    fun encode(data: ByteArray): String {
        val out = StringBuilder((data.size * 8 + 4) / 5)
        var buffer = 0
        var bits = 0
        for (b in data) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                out.append(ALPHABET[(buffer shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) out.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return out.toString()
    }

    fun decode(text: String): ByteArray? {
        val out = ByteArrayOutputStream(text.length * 5 / 8)
        var buffer = 0
        var bits = 0
        for (c in text) {
            val v = ALPHABET.indexOf(c)
            if (v < 0) return null
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                out.write((buffer shr (bits - 8)) and 0xFF)
                bits -= 8
            }
        }
        return out.toByteArray()
    }
}
