package dev.strata.files.backup

import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BackupModesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val engine = BackupEngine(Vfs(listOf(LocalFileSystem())))
    private val src by lazy { tmp.newFolder("Camera") }
    private val dst by lazy { tmp.newFolder("backup") }
    private val t0 = 1_700_000_000_000L
    private fun p(f: File) = VfsPath.local(f.path)

    private fun write(dir: File, rel: String, text: String, mtime: Long = t0) =
        File(dir, rel).apply { parentFile.mkdirs(); writeText(text); setLastModified(mtime) }

    @Test fun mirrorDeletesExtrasAfterACleanRun() = runTest {
        write(src, "keep.jpg", "k")
        write(src, "sub/in.jpg", "i")
        val state = HashMap<String, FileState>()
        engine.run(listOf(p(src)), p(dst), state, mode = BackupMode.MIRROR)
        write(dst, "Camera/stale.jpg", "s")
        write(dst, "Camera/oldDir/x.jpg", "x")
        write(dst, "Camera/sub/gone.jpg", "g")
        write(dst, "Camera/.strata/keep", "y")
        write(dst, "Other/untouched.txt", "u")
        val r = engine.run(listOf(p(src)), p(dst), state, mode = BackupMode.MIRROR)
        assertEquals(3, r.deleted)
        assertTrue(r.failures.isEmpty())
        assertFalse(File(dst, "Camera/stale.jpg").exists())
        assertFalse(File(dst, "Camera/oldDir").exists())
        assertFalse(File(dst, "Camera/sub/gone.jpg").exists())
        assertTrue(File(dst, "Camera/sub/in.jpg").exists())
        assertTrue(File(dst, "Camera/.strata/keep").exists())
        assertTrue("other folders in the target are not ours", File(dst, "Other/untouched.txt").exists())

        // Copy mode never deletes.
        write(dst, "Camera/stale.jpg", "s")
        assertEquals(0, engine.run(listOf(p(src)), p(dst), state).deleted)
        assertTrue(File(dst, "Camera/stale.jpg").exists())
    }

    @Test fun mirrorNeverEmptiesTheBackupForAnEmptyOrMissingSource() = runTest {
        write(src, "a.jpg", "a")
        val state = HashMap<String, FileState>()
        engine.run(listOf(p(src)), p(dst), state, mode = BackupMode.MIRROR)
        File(src, "a.jpg").delete()
        val r = engine.run(listOf(p(src)), p(dst), state, mode = BackupMode.MIRROR)
        assertEquals(0, r.deleted)
        assertEquals(1, r.failures.size)
        assertTrue(File(dst, "Camera/a.jpg").exists())

        src.deleteRecursively()
        val r2 = engine.run(listOf(p(src)), p(dst), state, mode = BackupMode.MIRROR)
        assertEquals(0, r2.deleted)
        assertTrue(File(dst, "Camera/a.jpg").exists())
    }

    @Test fun twoWayCopiesChangesBothWaysAndSettles() = runTest {
        write(src, "phone.txt", "p")
        write(src, "both.txt", "v1")
        write(dst, "Camera/nas.txt", "n")
        write(dst, "Camera/deep/nas2.txt", "n2")
        val state = HashMap<String, FileState>()
        val r1 = engine.run(listOf(p(src)), p(dst), state, mode = BackupMode.TWO_WAY)
        assertTrue(r1.failures.isEmpty())
        assertEquals(4, r1.copied)
        assertEquals(2, r1.copiedBack)
        assertEquals("n2", File(src, "deep/nas2.txt").readText())
        assertEquals("p", File(dst, "Camera/phone.txt").readText())

        // Nothing changed: the next run copies nothing in either direction.
        val r2 = engine.run(listOf(p(src)), p(dst), state, mode = BackupMode.TWO_WAY)
        assertEquals(0, r2.copied)
        assertEquals(4, r2.unchanged)

        // Changed on the target only: goes back to the phone, even though the phone's copy is "newer".
        write(dst, "Camera/both.txt", "v2-nas", mtime = t0 - 50_000)
        // Changed on both: the later one wins.
        write(src, "phone.txt", "p-phone", mtime = t0 + 10_000)
        write(dst, "Camera/phone.txt", "p-nas", mtime = t0 + 20_000)
        val r3 = engine.run(listOf(p(src)), p(dst), state, mode = BackupMode.TWO_WAY)
        assertEquals(2, r3.copied)
        assertEquals("v2-nas", File(src, "both.txt").readText())
        assertEquals("p-nas", File(src, "phone.txt").readText())

        // Deleted on one side: copied back, never deleted on the other.
        File(src, "both.txt").delete()
        engine.run(listOf(p(src)), p(dst), state, mode = BackupMode.TWO_WAY)
        assertEquals("v2-nas", File(src, "both.txt").readText())
        assertEquals(0, engine.run(listOf(p(src)), p(dst), state, mode = BackupMode.TWO_WAY).copied)
    }

    @Test fun twoWayReportsFileFolderClashes() = runTest {
        write(src, "x/inner.txt", "i")
        write(dst, "Camera/x", "file")
        val r = engine.run(listOf(p(src)), p(dst), HashMap(), mode = BackupMode.TWO_WAY)
        assertEquals(1, r.failures.size)
        assertEquals("file", File(dst, "Camera/x").readText())
    }
}
