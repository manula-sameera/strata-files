package dev.strata.files.crypto

import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

class FileCryptoTest {
    @get:Rule val tmp = TemporaryFolder()

    // Low work factor keeps the tests fast; the app uses DEFAULT_ITERATIONS.
    private val iter = 10_000
    private val pw = "correct horse".toCharArray()
    private val chunk = FileCrypto.CHUNK_SIZE

    private fun data(n: Int) = ByteArray(n) { (it * 31 + 7).toByte() }
    private fun roundTrip(n: Int) {
        val plain = data(n)
        val enc = FileCrypto.encryptBytes(plain, pw, iter)
        val chunks = maxOf(1, (n + chunk - 1) / chunk)
        assertTrue(enc.size >= FileCrypto.HEADER_SIZE + n + 16 * chunks)
        assertArrayEquals(plain, FileCrypto.decrypt(ByteArrayInputStream(enc), pw).readBytes())
    }

    @Test fun roundTripsAtChunkEdges() {
        listOf(0, 1, chunk - 1, chunk, chunk + 1, 3 * chunk, 3 * chunk + 17).forEach(::roundTrip)
    }

    @Test fun exactMultipleHasNoEmptyTrailingChunk() {
        val enc = FileCrypto.encryptBytes(data(2 * chunk), pw, iter)
        assertEquals(FileCrypto.HEADER_SIZE + 2 * (chunk + 16), enc.size)
        assertEquals(FileCrypto.HEADER_SIZE + 16, FileCrypto.encryptBytes(ByteArray(0), pw, iter).size)
    }

    @Test fun headerLayout() {
        val enc = FileCrypto.encryptBytes(data(10), pw, iter)
        assertEquals("SFEN", String(enc, 0, 4, Charsets.US_ASCII))
        assertEquals(1, enc[4].toInt())
        assertEquals(1, enc[5].toInt())
        assertEquals(iter, java.nio.ByteBuffer.wrap(enc, 6, 4).int)
        assertEquals(chunk, java.nio.ByteBuffer.wrap(enc, 26, 4).int)
        assertTrue(FileCrypto.looksEncrypted(enc))
        assertFalse(FileCrypto.looksEncrypted("PK\u0003\u0004zip".toByteArray()))
    }

    @Test fun sameInputDiffersEachTime() {
        val a = FileCrypto.encryptBytes(data(100), pw, iter)
        val b = FileCrypto.encryptBytes(data(100), pw, iter)
        assertFalse(a.contentEquals(b))
    }

    @Test fun wrongPassword() {
        val enc = FileCrypto.encryptBytes(data(5000), pw, iter)
        assertThrows(WrongPasswordException::class.java) {
            val _ = FileCrypto.decrypt(ByteArrayInputStream(enc), "wrong".toCharArray()).readBytes()
        }
    }

    @Test fun tamperingIsDetected() {
        val enc = FileCrypto.encryptBytes(data(3 * chunk), pw, iter)
        fun fails(bytes: ByteArray) = runCatching { FileCrypto.decrypt(ByteArrayInputStream(bytes), pw).readBytes() }.isFailure

        // A flipped bit in a later chunk.
        assertTrue(fails(enc.copyOf().also { it[FileCrypto.HEADER_SIZE + chunk + 100] = (it[FileCrypto.HEADER_SIZE + chunk + 100].toInt() xor 1).toByte() }))
        // Header edited (iterations kept valid): the key changes and the AAD no longer matches.
        assertTrue(fails(enc.copyOf().also { it[33] = (it[33].toInt() xor 1).toByte() }))
        // Truncated at a chunk boundary: the new last chunk was not written as final.
        val cut = enc.copyOf(FileCrypto.HEADER_SIZE + 2 * (chunk + 16))
        assertThrows(DamagedFileException::class.java) { val _ = FileCrypto.decrypt(ByteArrayInputStream(cut), pw).readBytes() }
        // Cut inside a chunk.
        assertTrue(fails(enc.copyOf(enc.size - 5)))
        // Extra bytes appended.
        assertTrue(fails(enc + ByteArray(20)))
        // Chunks swapped.
        val c1 = enc.copyOfRange(FileCrypto.HEADER_SIZE, FileCrypto.HEADER_SIZE + chunk + 16)
        val c2 = enc.copyOfRange(FileCrypto.HEADER_SIZE + chunk + 16, FileCrypto.HEADER_SIZE + 2 * (chunk + 16))
        val swapped = enc.copyOf().also {
            System.arraycopy(c2, 0, it, FileCrypto.HEADER_SIZE, c2.size)
            System.arraycopy(c1, 0, it, FileCrypto.HEADER_SIZE + chunk + 16, c1.size)
        }
        assertTrue(fails(swapped))
    }

    @Test fun rejectsForeignAndHostileHeaders() {
        assertThrows(DamagedFileException::class.java) { FileCrypto.decrypt(ByteArrayInputStream("hello".toByteArray()), pw) }
        val enc = FileCrypto.encryptBytes(data(10), pw, iter)
        // Iteration count far too high: refused before any key derivation.
        val huge = enc.copyOf().also { java.nio.ByteBuffer.wrap(it).putInt(6, Int.MAX_VALUE) }
        assertThrows(DamagedFileException::class.java) { FileCrypto.decrypt(ByteArrayInputStream(huge), pw) }
    }

    /** Decrypts by hand from the documented format, so the spec in the KDoc and docs/ENCRYPTION.md stays true. */
    @Test fun matchesDocumentedFormat() {
        val plain = data(chunk + 5)
        val enc = FileCrypto.encryptBytes(plain, pw, iter, SecureRandom())
        val header = enc.copyOf(38)
        val salt = enc.copyOfRange(10, 26)
        val prefix = enc.copyOfRange(30, 38)
        val key = FileCrypto.deriveKey(pw.copyOf(), salt, iter)
        fun chunkAt(i: Int, off: Int, len: Int, final: Boolean): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, java.nio.ByteBuffer.allocate(12).put(prefix).putInt(i).array()))
            c.updateAAD(java.nio.ByteBuffer.allocate(43).put(header).putInt(i).put(if (final) 1 else 0).array())
            return c.doFinal(enc, off, len)
        }
        val p0 = chunkAt(0, 38, chunk + 16, false)
        val p1 = chunkAt(1, 38 + chunk + 16, enc.size - (38 + chunk + 16), true)
        assertArrayEquals(plain, p0 + p1)
    }

    @Test fun filesOnVfs() = runTest {
        val vfs = Vfs(listOf(LocalFileSystem()))
        val src = File(tmp.root, "photo.jpg").apply { writeBytes(data(200_000)) }
        val enc = VfsPath.local(File(tmp.root, "photo.jpg.senc").path)
        var last = 0L
        FileCrypto.encryptFile(vfs, VfsPath.local(src.path), enc, pw, { last = it.bytesDone }, iterations = iter)
        assertEquals(200_000L, last)
        assertThrows(Exception::class.java) { kotlinx.coroutines.runBlocking { FileCrypto.encryptFile(vfs, VfsPath.local(src.path), enc, pw, iterations = iter) } }

        val out = VfsPath.local(File(tmp.root, "back.jpg").path)
        assertThrows(WrongPasswordException::class.java) { kotlinx.coroutines.runBlocking { FileCrypto.decryptFile(vfs, enc, out, "nope".toCharArray()) } }
        assertFalse("no partial output after a wrong password", File(out.path).exists())
        FileCrypto.decryptFile(vfs, enc, out, pw)
        assertArrayEquals(src.readBytes(), File(out.path).readBytes())

        // Empty files work both ways.
        val empty = File(tmp.root, "e").apply { writeBytes(ByteArray(0)) }
        val eEnc = VfsPath.local(File(tmp.root, "e.senc").path)
        val eOut = VfsPath.local(File(tmp.root, "e2").path)
        FileCrypto.encryptFile(vfs, VfsPath.local(empty.path), eEnc, pw, iterations = iter)
        FileCrypto.decryptFile(vfs, eEnc, eOut, pw)
        assertTrue(File(eOut.path).exists())
        assertEquals(0L, File(eOut.path).length())
    }
}
