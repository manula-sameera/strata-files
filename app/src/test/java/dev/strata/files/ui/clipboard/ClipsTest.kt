package dev.strata.files.ui.clipboard

import dev.strata.files.archive.ArchiveFileSystem
import dev.strata.files.ui.main.Tab
import dev.strata.files.ui.main.TabKind
import dev.strata.files.vfs.VfsPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClipsTest {
    private val a = VfsPath.local("/a")
    private val b = VfsPath.local("/b")
    private val dir = VfsPath.local("/x")

    private fun clip(id: Long, cut: Boolean, vararg items: VfsPath) = Clip(id, items.toList(), cut, dir)

    @Test fun addingPutsNewestFirst() {
        val r = listOf(clip(1, false, a)).adding(clip(2, false, b))
        assertEquals(listOf(2L, 1L), r.map { it.id })
    }

    @Test fun addingReplacesSameItemsAndMode() {
        val r = listOf(clip(1, false, a, b), clip(2, true, a)).adding(clip(3, false, b, a))
        assertEquals(listOf(3L, 2L), r.map { it.id })
    }

    @Test fun addingKeepsSameItemsWithOtherMode() {
        val r = listOf(clip(1, false, a)).adding(clip(2, true, a))
        assertEquals(listOf(2L, 1L), r.map { it.id })
    }

    @Test fun afterPasteRemovesOnlyGivenIds() {
        val r = listOf(clip(1, false, a), clip(2, true, b), clip(3, false, b)).afterPaste(setOf(1L, 2L))
        assertEquals(listOf(3L), r.map { it.id })
    }

    @Test fun itemCountSums() {
        assertEquals(3, listOf(clip(1, false, a, b), clip(2, true, a)).itemCount)
        assertEquals(0, emptyList<Clip>().itemCount)
    }

    @Test fun pasteTargetOnlyForWritableFolder() {
        fun tab(kind: TabKind, d: VfsPath = dir) = Tab(1, kind, d)
        assertEquals(dir, pasteTarget(tab(TabKind.FOLDER)))
        for (k in listOf(TabKind.HOME, TabKind.NETWORK, TabKind.TOOLS, TabKind.RECENT, TabKind.ANALYZER)) {
            assertNull(k.name, pasteTarget(tab(k)))
        }
        assertNull(pasteTarget(tab(TabKind.FOLDER, VfsPath(ArchiveFileSystem.SCHEME, "x", "/"))))
    }
}
