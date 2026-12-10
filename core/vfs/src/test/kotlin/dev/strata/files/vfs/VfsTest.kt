package dev.strata.files.vfs

import dev.strata.files.vfs.local.LocalFileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VfsPathTest {
    @Test fun parseAndPrint() {
        val p = VfsPath.parse("smb://nas.local/share/a/../b/")
        assertEquals("smb", p.scheme)
        assertEquals("nas.local", p.authority)
        assertEquals("/share/b", p.path)
        assertEquals("smb://nas.local/share/b", p.toString())
    }

    @Test fun lineageFromRoot() {
        val names = VfsPath.local("/storage/emulated/0").lineage().map { it.path }
        assertEquals(listOf("/", "/storage", "/storage/emulated", "/storage/emulated/0"), names)
    }

    @Test fun rootHasNoParent() = assertNull(VfsPath.local("/").parent)

    @Test fun childRejectsTraversal() {
        assertThrows(IllegalArgumentException::class.java) { VfsPath.local("/a").child("..") }
    }
}

class SortingTest {
    private fun e(name: String, dir: Boolean = false, size: Long = 0) =
        VfsEntry(VfsPath.local("/$name"), dir, size, 0)

    @Test fun naturalOrderFoldersFirst() {
        val sorted = listOf(e("file10"), e("File2"), e("zdir", dir = true), e("adir", dir = true))
            .sortedBy(SortOrder()).map { it.name }
        assertEquals(listOf("adir", "zdir", "File2", "file10"), sorted)
    }

    @Test fun sizeDescending() {
        val sorted = listOf(e("a", size = 1), e("b", size = 3), e("c", size = 2))
            .sortedBy(SortOrder(SortKey.SIZE, descending = true)).map { it.name }
        assertEquals(listOf("b", "c", "a"), sorted)
    }
}

class LocalFileSystemTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fs = LocalFileSystem()

    @Test fun createListRenameDelete() {
        val root = VfsPath.local(tmp.root.absolutePath)
        fs.createDirectory(root.child("docs"))
        fs.openOutput(root.child("docs").child("a.txt")).use { it.write("hello".toByteArray()) }

        val listed = fs.list(root.child("docs"))
        assertEquals(listOf("a.txt"), listed.map { it.name })
        assertEquals(5L, listed.single().size)

        val renamed = fs.rename(root.child("docs").child("a.txt"), "b.txt")
        assertEquals("b.txt", fs.stat(renamed)!!.name)

        fs.delete(root.child("docs"))
        assertNull(fs.stat(root.child("docs")))
    }

    @Test fun copyTreeAndRefuseSelfNesting() {
        val root = VfsPath.local(tmp.root.absolutePath)
        val src = root.child("src")
        fs.createDirectory(src.child("nested"))
        fs.openOutput(src.child("nested").child("x.bin")).use { it.write(ByteArray(1000)) }
        fs.createDirectory(root.child("dst"))

        var progress = 0L
        val copied = Transfers.copy(fs, src, fs, root.child("dst")) { progress = it }
        assertEquals(1000L, progress)
        assertTrue(fs.stat(copied.child("nested").child("x.bin"))!!.size == 1000L)

        assertThrows(VfsException::class.java) { Transfers.copy(fs, src, fs, src.child("nested")) }
    }
}
