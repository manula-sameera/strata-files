package dev.strata.files.analysis

import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import org.junit.Assert.assertEquals
import org.junit.Test

class PruneTest {
    private val root = VfsPath.local("/sdcard")
    private fun file(p: String, size: Long = 10) = VfsEntry(VfsPath.local(p), false, size, 0)
    private fun dir(p: String) = VfsEntry(VfsPath.local(p), true, 0, 0)

    @Test fun deletedEntriesAreGone() {
        val a = file("/sdcard/a.bin")
        assertEquals(listOf(a), goneAfterTask(listOf(a), root) { false })
    }

    @Test fun entriesStillThereAreKept() {
        // A partly failed delete: only what really disappeared is pruned.
        val a = file("/sdcard/a.bin")
        val b = file("/sdcard/b.bin")
        assertEquals(listOf(a), goneAfterTask(listOf(a, b), root) { it == b.path })
    }

    @Test fun entriesThatCannotBeCheckedAreKept() {
        val a = file("/sdcard/a.bin")
        assertEquals(emptyList<VfsEntry>(), goneAfterTask(listOf(a), root) { null })
    }

    @Test fun entriesOutsideTheScanRootAreIgnored() {
        val outside = file("/storage/1234-5678/a.bin")
        assertEquals(emptyList<VfsEntry>(), goneAfterTask(listOf(outside), root) { false })
    }

    @Test fun noScanMeansNothingToPrune() {
        assertEquals(emptyList<VfsEntry>(), goneAfterTask(listOf(file("/sdcard/a.bin")), null) { false })
    }

    @Test fun anEntryInsideAGoneFolderIsLeftToTheFolder() {
        val folder = dir("/sdcard/Movies")
        val inside = file("/sdcard/Movies/clip.mp4")
        assertEquals(listOf(folder), goneAfterTask(listOf(inside, folder), root) { false })
    }

    @Test fun duplicatesAreCountedOnce() {
        val a = file("/sdcard/a.bin")
        assertEquals(listOf(a), goneAfterTask(listOf(a, a), root) { false })
    }
}
