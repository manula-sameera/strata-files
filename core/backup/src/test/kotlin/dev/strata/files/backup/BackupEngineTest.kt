package dev.strata.files.backup

import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone

class BackupEngineTest {
    @get:Rule val tmp = TemporaryFolder()

    private val engine = BackupEngine(Vfs(listOf(LocalFileSystem())))
    private val src by lazy { tmp.newFolder("Camera") }
    private val docs by lazy { tmp.newFolder("Docs") }
    private val dst by lazy { tmp.newFolder("backup") }
    private fun p(f: File) = VfsPath.local(f.path)

    private fun write(dir: File, rel: String, text: String, mtime: Long = 1_700_000_000_000L) =
        File(dir, rel).apply { parentFile.mkdirs(); writeText(text); setLastModified(mtime) }

    @Test fun firstRunCopiesEverythingThenOnlyChanges() = runTest {
        write(src, "a.jpg", "aaaa")
        write(src, "sub/b.jpg", "bb")
        write(docs, "c.txt", "c")
        write(src, ".strata/trash/x", "skip")
        val state = HashMap<String, FileState>()
        val r1 = engine.run(listOf(p(src), p(docs)), p(dst), state)
        assertEquals(3, r1.copied)
        assertEquals(7L, r1.bytesCopied)
        assertEquals("bb", File(dst, "Camera/sub/b.jpg").readText())
        assertEquals("c", File(dst, "Docs/c.txt").readText())
        assertTrue(!File(dst, "Camera/.strata").exists())
        assertEquals(setOf("Camera/a.jpg", "Camera/sub/b.jpg", "Docs/c.txt"), state.keys)

        // Nothing changed: nothing copied.
        val r2 = engine.run(listOf(p(src), p(docs)), p(dst), state)
        assertEquals(0, r2.copied)
        assertEquals(3, r2.unchanged)

        // One file edited (same size, new time), one added, one deleted from the source.
        write(src, "a.jpg", "AAAA", mtime = 1_700_000_100_000L)
        write(src, "new.jpg", "n")
        File(docs, "c.txt").delete()
        val r3 = engine.run(listOf(p(src), p(docs)), p(dst), state)
        assertEquals(2, r3.copied)
        assertEquals("AAAA", File(dst, "Camera/a.jpg").readText())
        assertTrue("deleted files stay in the backup", File(dst, "Docs/c.txt").exists())
        assertEquals(setOf("Camera/a.jpg", "Camera/sub/b.jpg", "Camera/new.jpg"), state.keys)
    }

    @Test fun recopiesWhenTargetCopyIsMissingOrWrong() = runTest {
        write(src, "a.jpg", "aaaa")
        val state = HashMap<String, FileState>()
        engine.run(listOf(p(src)), p(dst), state)
        File(dst, "Camera/a.jpg").delete()
        assertEquals(1, engine.run(listOf(p(src)), p(dst), state).copied)
        File(dst, "Camera/a.jpg").writeText("x")
        assertEquals(1, engine.run(listOf(p(src)), p(dst), state).copied)
        assertEquals("aaaa", File(dst, "Camera/a.jpg").readText())
    }

    @Test fun reportsFailuresAndKeepsGoing() = runTest {
        write(src, "a.jpg", "aaaa")
        write(src, "b.jpg", "bb")
        File(dst, "Camera/a.jpg").mkdirs() // a folder where the file should go
        val state = HashMap<String, FileState>()
        val r = engine.run(listOf(p(src), p(File(tmp.root, "missing"))), p(dst), state)
        assertEquals(1, r.copied)
        assertEquals(setOf("Camera/a.jpg", "missing"), r.failures.map { it.first }.toSet())
        assertEquals(setOf("Camera/b.jpg"), state.keys)
    }

    @Test fun cancelKeepsProgressSoFar() = runTest {
        repeat(20) { write(src, "f$it", "x".repeat(10)) }
        val state = HashMap<String, FileState>()
        var job: Job? = null
        job = launch {
            engine.run(listOf(p(src)), p(dst), state) { pr -> if (pr.filesDone == 5) job?.cancel() }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(state.size in 5..6)
        val before = state.size
        val r = engine.run(listOf(p(src)), p(dst), state)
        assertEquals("the next run copies only what's left", 20 - before, r.copied)
        assertEquals(20, state.size)
    }

    @Test fun stateRoundTrip() {
        val m = mapOf("Camera/a b.jpg" to FileState(5, 10), "Docs/x" to FileState(0, 1))
        assertEquals(m, BackupState.decode(BackupState.encode(m)))
        assertEquals(emptyMap<String, FileState>(), BackupState.decode("garbage\n1\tx\ty\n"))
    }

    @Test fun nextRunTimes() {
        val utc = TimeZone.getTimeZone("UTC")
        val now = 1_767_268_800_000L // 2026-01-01 12:00 UTC, a Thursday
        assertEquals(14 * 3600_000L, BackupSchedule.delayUntil(now, 2, 0, utc)) // tomorrow 02:00
        assertEquals(3600_000L, BackupSchedule.delayUntil(now, 13, 0, utc))
        // Next Sunday 02:00 = 3 days later at 02:00.
        assertEquals((2 * 24 + 14) * 3600_000L, BackupSchedule.delayUntil(now, 2, 0, utc, dayOfWeek = 7))
        // Thursday 13:00 is still ahead today.
        assertEquals(3600_000L, BackupSchedule.delayUntil(now, 13, 0, utc, dayOfWeek = 4))
    }
}
