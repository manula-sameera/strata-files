package dev.strata.files.archive

import dev.strata.files.vfs.ConflictResolver
import dev.strata.files.vfs.FileOperations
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
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class ArchiveTest {
    @get:Rule val tmp = TemporaryFolder()
    private val local = LocalFileSystem()
    private val archives = ArchiveFileSystem()
    private val vfs = Vfs(listOf(local, archives))
    private val ops = ArchiveOperations(vfs)

    private val payload = Random(7).nextBytes(200_000)

    private fun sourceTree(): VfsPath {
        val root = File(tmp.root, "src/project").apply { mkdirs() }
        File(root, "docs").mkdirs()
        File(root, "docs/readme.txt").writeText("hello archive")
        File(root, "data.bin").writeBytes(payload)
        File(root, "empty").mkdirs()
        return VfsPath.local(root.absolutePath)
    }

    private suspend fun roundTrip(format: ArchiveFormat, password: CharArray? = null) {
        val src = sourceTree()
        val out = File(tmp.root, "out.${format.extension}")
        ops.compress(listOf(src), out, format, password)
        assertTrue(out.length() > 0)

        val dest = VfsPath.local(File(tmp.root, "x-${format.name}").absolutePath)
        val r = ops.extract(out, password, dest, ConflictResolver.ALWAYS_REPLACE)
        assertTrue(r.failures.toString(), r.failures.isEmpty())
        assertEquals("hello archive", File(dest.path, "project/docs/readme.txt").readText())
        assertArrayEquals(payload, File(dest.path, "project/data.bin").readBytes())
        assertTrue(File(dest.path, "project/empty").isDirectory)
    }

    @Test fun zipRoundTrip() = runTest { roundTrip(ArchiveFormat.ZIP) }
    @Test fun sevenZipRoundTrip() = runTest { roundTrip(ArchiveFormat.SEVEN_Z) }
    @Test fun tarGzRoundTrip() = runTest { roundTrip(ArchiveFormat.TAR_GZ) }
    @Test fun tarXzRoundTrip() = runTest { roundTrip(ArchiveFormat.TAR_XZ) }
    @Test fun tarBz2RoundTrip() = runTest { roundTrip(ArchiveFormat.TAR_BZ2) }

    @Test fun encryptedZipNeedsPassword() = runTest {
        roundTrip(ArchiveFormat.ZIP, "s3cret".toCharArray())
        val out = File(tmp.root, "out.zip")
        assertTrue(Archives.needsPassword(out))
        assertThrows(PasswordRequiredException::class.java) {
            kotlinx.coroutines.runBlocking {
                ops.extract(out, null, VfsPath.local(File(tmp.root, "nopw").absolutePath), ConflictResolver.ALWAYS_REPLACE)
            }
        }
    }

    @Test fun browseAndCopyOutOfArchive() = runTest {
        val src = sourceTree()
        val zip = File(tmp.root, "b.zip")
        ops.compress(listOf(src), zip, ArchiveFormat.ZIP)
        val root = ArchiveFileSystem.rootOf(VfsPath.local(zip.absolutePath))

        assertEquals(listOf("project"), archives.list(root).map { it.name })
        val inner = archives.list(root.child("project")).map { it.name }.sorted()
        assertEquals(listOf("data.bin", "docs", "empty"), inner)
        assertEquals(zip.absolutePath, ArchiveFileSystem.archiveFile(root).absolutePath)

        val target = VfsPath.local(tmp.newFolder("picked").absolutePath)
        FileOperations(vfs).copy(listOf(root.child("project").child("docs")), target, move = false, ConflictResolver.ALWAYS_SKIP)
        assertEquals("hello archive", File(target.path, "docs/readme.txt").readText())
    }

    @Test fun zipSlipEntriesStayInsideTarget() = runTest {
        val evil = File(tmp.root, "evil.zip")
        ZipOutputStream(evil.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("../../escape.txt")); z.write("x".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("/abs/ok.txt")); z.write("y".toByteArray()); z.closeEntry()
        }
        val dest = File(tmp.root, "safe")
        ops.extract(evil, null, VfsPath.local(dest.absolutePath), ConflictResolver.ALWAYS_REPLACE)
        assertFalse(File(tmp.root.parentFile, "escape.txt").exists())
        assertTrue(File(dest, "escape.txt").exists())
        assertTrue(File(dest, "abs/ok.txt").exists())
    }

    @Test fun baseNames() {
        assertEquals("photos", ArchiveFormat.baseName("photos.tar.gz"))
        assertEquals("a.b", ArchiveFormat.baseName("a.b.zip"))
        assertEquals(ArchiveFormat.TAR_XZ, ArchiveFormat.detect("X.TXZ"))
    }
}
