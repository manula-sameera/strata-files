package dev.strata.files.ui.search

import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchResultsTest {
    private fun file(p: String) = VfsEntry(VfsPath.local(p), false, 1, 0)
    private fun folder(p: String) = VfsEntry(VfsPath.local(p), true, 0, 0)
    private fun List<VfsEntry>.paths() = map { it.path.path }

    @Test fun topmostDropsWhatASelectedFolderHolds() {
        val r = listOf(folder("/a/cat"), file("/a/cat/x/cat.jpg"), file("/a/cat.jpg"), file("/a/cats/cat.jpg"))
        assertEquals(listOf("/a/cat", "/a/cat.jpg", "/a/cats/cat.jpg"), r.topmost().paths())
    }

    @Test fun withoutDropsTheContentsOfAGoneFolder() {
        val r = listOf(folder("/a/cat"), file("/a/cat/cat.jpg"), file("/a/cats/cat.jpg"))
        assertEquals(listOf("/a/cats/cat.jpg"), r.without(setOf(VfsPath.local("/a/cat"))).paths())
    }

    @Test fun renamedFolderCarriesItsContents() {
        val r = listOf(folder("/a/cat"), file("/a/cat/cat.jpg"), file("/a/cats/cat.jpg"))
        assertEquals(listOf("/a/dog", "/a/dog/cat.jpg", "/a/cats/cat.jpg"), r.renamed(VfsPath.local("/a/cat"), VfsPath.local("/a/dog")).paths())
    }

    @Test fun commonFolderOnlyWhenShared() {
        assertEquals(VfsPath.local("/a"), listOf(file("/a/1"), file("/a/2")).commonFolder())
        assertNull(listOf(file("/a/1"), file("/b/2")).commonFolder())
    }
}
