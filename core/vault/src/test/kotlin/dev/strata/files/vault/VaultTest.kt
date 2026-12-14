package dev.strata.files.vault

import dev.strata.files.crypto.WrongPasswordException
import dev.strata.files.vfs.ConflictResolver
import dev.strata.files.vfs.FileOperations
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.random.Random

class VaultTest {
    @get:Rule val tmp = TemporaryFolder()

    private val local = LocalFileSystem()
    private val vfs: Vfs by lazy { Vfs(listOf(local, vaults)) }
    private lateinit var vaults: VaultFileSystem
    private val pw = "correct horse".toCharArray()
    // Fast key derivation for tests; real vaults use the default 600,000.
    private val iterations = 10_000

    private fun newVault(): Pair<File, VfsPath> {
        vaults = VaultFileSystem(Vfs(listOf(local)))
        val dir = File(tmp.root, "Private.vault")
        val keys = VaultFormat.create(local, VfsPath.local(dir.path), pw, iterations)
        vaults.mount("v1", VfsPath.local(dir.path), keys)
        return dir to VfsPath(VaultFileSystem.SCHEME, "v1", "/")
    }

    private fun bytes(n: Int) = Random(n).nextBytes(n)

    @Test fun contentsRoundTripAtChunkEdges() {
        val (dir, root) = newVault()
        val c = VaultFormat.CHUNK
        for (n in listOf(0, 1, c - 1, c, c + 1, 3 * c, 3 * c + 7)) {
            val p = root.child("f$n.bin")
            val data = bytes(n)
            vaults.openOutput(p).use { it.write(data) }
            assertArrayEquals("size $n", data, vaults.openInput(p).use { it.readBytes() })
            assertEquals(n.toLong(), vaults.stat(p)!!.size)
            // Every offset reads the rest of the file, across chunk boundaries too.
            for (off in listOf(0L, 1L, c - 1L, c.toLong(), c + 5L, n.toLong()).filter { it <= n }) {
                assertArrayEquals("size $n offset $off", data.copyOfRange(off.toInt(), n), vaults.openInput(p, off).use { it.readBytes() })
            }
        }
        // Nothing readable is stored: names and contents are encrypted.
        val stored = dir.walkTopDown().filter { it.isFile }.map { it.name }.toList()
        assertTrue(VaultFormat.KEY_FILE in stored)
        assertTrue(stored.none { it.startsWith("f") && it.endsWith(".bin") })
    }

    @Test fun foldersNamesRenameAndList() {
        val (dir, root) = newVault()
        vaults.createDirectory(root.child("Tax 2026"))
        vaults.openOutput(root.child("Tax 2026").child("Receipt ÄÖ.pdf")).use { it.write("pdf".toByteArray()) }
        vaults.createFile(root.child("empty.txt"))
        File(dir, "stray-file.txt").writeText("not ours")
        assertEquals(setOf("Tax 2026", "empty.txt"), vaults.list(root).map { it.name }.toSet())
        assertTrue(vaults.stat(root.child("Tax 2026"))!!.isDirectory)
        assertEquals(0L, vaults.stat(root.child("empty.txt"))!!.size)

        val renamed = vaults.rename(root.child("Tax 2026"), "Taxes")
        assertEquals("pdf", vaults.openInput(renamed.child("Receipt ÄÖ.pdf")).use { String(it.readBytes()) })
        assertNull(vaults.stat(root.child("Tax 2026")))
        assertTrue(vaults.renameTo(renamed.child("Receipt ÄÖ.pdf"), root.child("moved.pdf")))
        assertEquals(3L, vaults.stat(root.child("moved.pdf"))!!.size)
        vaults.delete(renamed, recursive = true)
        assertEquals(setOf("moved.pdf", "empty.txt"), vaults.list(root).map { it.name }.toSet())

        // Stored names are lowercase base32, so case-insensitive storage can't merge two of them.
        val storedNames = dir.list()!!.filter { it != VaultFormat.KEY_FILE && it != "stray-file.txt" }
        assertTrue(storedNames.all { n -> n.all { it in 'a'..'z' || it in '2'..'7' } })
        val e = runCatching { vaults.createFile(root.child("x".repeat(VaultFormat.MAX_NAME_BYTES + 1))) }.exceptionOrNull()
        assertTrue(e is VfsException)
        vaults.createFile(root.child("x".repeat(VaultFormat.MAX_NAME_BYTES)))
        assertTrue(dir.list()!!.all { it.length <= 255 })
    }

    @Test fun lockedVaultsRefuseEverything() {
        val (_, root) = newVault()
        vaults.openOutput(root.child("a")).use { it.write(1) }
        vaults.lock("v1")
        for (call in listOf({ vaults.list(root) }, { vaults.stat(root.child("a")) }, { vaults.openInput(root.child("a")) })) {
            val e = runCatching { call() }.exceptionOrNull()
            assertTrue(e is VfsException && e.message == "This vault is locked")
        }
    }

    @Test fun passwordsAndKeyFile() {
        val (dir, root) = newVault()
        vaults.openOutput(root.child("secret.txt")).use { it.write("s".toByteArray()) }
        val folder = VfsPath.local(dir.path)
        try {
            VaultFormat.open(local, folder, "wrong".toCharArray()); fail()
        } catch (_: WrongPasswordException) { }
        VaultFormat.changePassword(local, folder, pw, "new pass".toCharArray(), iterations)
        try {
            VaultFormat.open(local, folder, pw); fail()
        } catch (_: WrongPasswordException) { }
        val keys = VaultFormat.open(local, folder, "new pass".toCharArray())
        vaults.mount("v1", folder, keys)
        assertEquals("s", vaults.openInput(root.child("secret.txt")).use { String(it.readBytes()) })
        // A non-empty folder can't become a vault; a folder without a key file isn't one.
        assertTrue(runCatching { VaultFormat.create(local, folder, pw, iterations) }.exceptionOrNull() is VfsException)
        assertTrue(runCatching { VaultFormat.open(local, VfsPath.local(tmp.newFolder("plain").path), pw) }.exceptionOrNull() is VfsException)
    }

    @Test fun tamperingAndTruncationAreCaught() {
        val (dir, root) = newVault()
        val data = bytes(3 * VaultFormat.CHUNK + 10)
        vaults.openOutput(root.child("big")).use { it.write(data) }
        val stored = dir.listFiles()!!.first { it.name != VaultFormat.KEY_FILE }
        val original = stored.readBytes()
        fun expectFailure(what: String, bytes: ByteArray) {
            stored.writeBytes(bytes)
            try {
                vaults.openInput(root.child("big")).use { it.readBytes() }
                fail(what)
            } catch (_: IOException) { }
        }
        expectFailure("flipped byte", original.copyOf().also { it[VaultFormat.FILE_HEADER + 100] = (it[VaultFormat.FILE_HEADER + 100] + 1).toByte() })
        expectFailure("dropped last chunk", original.copyOf(original.size - 26))
        expectFailure("cut at a chunk edge", original.copyOf(VaultFormat.FILE_HEADER + 2 * (VaultFormat.CHUNK + VaultFormat.TAG)))
        expectFailure("extra data", original + byteArrayOf(1, 2, 3))
        val swapped = original.copyOf()
        val a = VaultFormat.FILE_HEADER
        val len = VaultFormat.CHUNK + VaultFormat.TAG
        System.arraycopy(original, a + len, swapped, a, len)
        System.arraycopy(original, a, swapped, a + len, len)
        expectFailure("swapped chunks", swapped)
        stored.writeBytes(original)
        assertArrayEquals(data, vaults.openInput(root.child("big")).use { it.readBytes() })
    }

    @Test fun copyInAndOutWithFileOperations() = runTest {
        val (_, root) = newVault()
        val outside = tmp.newFolder("outside")
        File(outside, "photo.jpg").writeBytes(bytes(200_000))
        File(outside, "album/inner.txt").apply { parentFile.mkdirs(); writeText("inner") }
        val ops = FileOperations(vfs)
        val r = ops.copy(listOf(VfsPath.local(File(outside, "photo.jpg").path), VfsPath.local(File(outside, "album").path)), root, move = false, ConflictResolver.ALWAYS_REPLACE)
        assertTrue(r.failures.isEmpty())
        assertEquals(200_000L, vaults.stat(root.child("photo.jpg"))!!.size)
        val back = tmp.newFolder("back")
        ops.copy(listOf(root.child("album")), VfsPath.local(back.path), move = false, ConflictResolver.ALWAYS_REPLACE)
        assertEquals("inner", File(back, "album/inner.txt").readText())
        assertFalse(runCatching { vaults.openOutput(root.child("x"), append = true) }.isSuccess)
    }

    @Test fun base32RoundTrip() {
        for (n in 0..40) {
            val b = bytes(n)
            assertArrayEquals(b, Base32.decode(Base32.encode(b)))
        }
        assertNull(Base32.decode("ABC"))
        assertEquals(-1L, VaultFormat.plainSize(5))
    }
}
