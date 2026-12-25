package dev.strata.files.vfs

import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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

    @Test fun ancestry() {
        assertTrue(VfsPath.local("/a").isAncestorOrSelfOf(VfsPath.local("/a/b")))
        assertFalse(VfsPath.local("/a").isAncestorOrSelfOf(VfsPath.local("/ab")))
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

class FileTypesTest {
    @Test fun categories() {
        assertEquals(FileCategory.IMAGE, FileTypes.categoryOf("A.JPG"))
        assertEquals(FileCategory.ARCHIVE, FileTypes.categoryOf("x.tar.gz"))
        assertEquals("application/gzip", FileTypes.mimeOf("x.tar.gz"))
        assertEquals(FileCategory.OTHER, FileTypes.categoryOf("noext"))
    }
}

class ChecksumsTest {
    @Test fun knownVectors() {
        val r = Checksums.compute("abc".byteInputStream(), HashAlgorithm.entries)
        assertEquals("900150983cd24fb0d6963f7d28e17f72", r[HashAlgorithm.MD5])
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", r[HashAlgorithm.SHA1])
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", r[HashAlgorithm.SHA256])
    }
}

class LocalOperationsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fs = LocalFileSystem()
    private val vfs = Vfs(listOf(fs))
    private val ops = FileOperations(vfs)
    private val root get() = VfsPath.local(tmp.root.absolutePath)

    @Test fun lockedFolderSaysNoPermission() {
        val locked = tmp.newFolder("locked")
        // Has no effect for root (or on Windows): nothing to test there.
        assumeTrue(locked.setReadable(false) && locked.listFiles() == null)
        try {
            assertThrows(FolderAccessException::class.java) { fs.list(root.child("locked")) }
        } finally {
            locked.setReadable(true)
        }
    }

    private fun write(p: VfsPath, bytes: Int) = fs.openOutput(p).use { it.write(ByteArray(bytes)) }

    @Test fun createListRenameDelete() {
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

    @Test fun openInputAtOffset() {
        val f = root.child("data.bin")
        fs.openOutput(f).use { it.write(ByteArray(1000) { i -> i.toByte() }) }
        assertEquals(990.toByte(), fs.openInput(f, 990).use { it.readBytes() }.first())
        assertEquals(10, fs.openInput(f, 990).use { it.readBytes() }.size)
        // The default implementation (skip) gives the same bytes.
        val skipping = object : VfsProvider by fs {
            override fun openInput(path: VfsPath, offset: Long) = super<VfsProvider>.openInput(path, offset)
        }
        assertEquals(fs.openInput(f, 500).use { it.readBytes() }.toList(), skipping.openInput(f, 500).use { it.readBytes() }.toList())
    }

    @Test fun copyTreeReportsProgressAndRefusesSelfNesting() = runTest {
        val src = root.child("src")
        fs.createDirectory(src.child("nested"))
        write(src.child("nested").child("x.bin"), 1000)
        fs.createDirectory(root.child("dst"))

        var last = OperationProgress()
        val r = ops.copy(listOf(src), root.child("dst"), move = false, ConflictResolver.ALWAYS_SKIP) { last = it }
        assertEquals(1000L, last.bytesDone)
        assertEquals(1, last.filesDone)
        assertTrue(r.failures.isEmpty())
        assertEquals(1000L, fs.stat(root.child("dst").child("src").child("nested").child("x.bin"))!!.size)

        assertThrows(VfsException::class.java) {
            kotlinx.coroutines.runBlocking { ops.copy(listOf(src), src.child("nested"), false, ConflictResolver.ALWAYS_SKIP) }
        }
    }

    @Test fun conflictsSkipReplaceKeepBoth() = runTest {
        fs.createDirectory(root.child("a"))
        fs.createDirectory(root.child("b"))
        write(root.child("a").child("f.txt"), 10)
        write(root.child("b").child("f.txt"), 3)

        ops.copy(listOf(root.child("a").child("f.txt")), root.child("b"), false, ConflictResolver.ALWAYS_SKIP)
        assertEquals(3L, fs.stat(root.child("b").child("f.txt"))!!.size)

        ops.copy(listOf(root.child("a").child("f.txt")), root.child("b"), false, ConflictResolver.ALWAYS_KEEP_BOTH)
        assertEquals(10L, fs.stat(root.child("b").child("f (1).txt"))!!.size)

        ops.copy(listOf(root.child("a").child("f.txt")), root.child("b"), false, ConflictResolver.ALWAYS_REPLACE)
        assertEquals(10L, fs.stat(root.child("b").child("f.txt"))!!.size)
    }

    @Test fun moveUsesRenameAndRemovesSource() = runTest {
        fs.createDirectory(root.child("a"))
        fs.createDirectory(root.child("b"))
        write(root.child("a").child("m.bin"), 7)
        ops.copy(listOf(root.child("a").child("m.bin")), root.child("b"), move = true, ConflictResolver.ALWAYS_SKIP)
        assertNull(fs.stat(root.child("a").child("m.bin")))
        assertEquals(7L, fs.stat(root.child("b").child("m.bin"))!!.size)
    }

    @Test fun moveSkippedConflictKeepsSource() = runTest {
        fs.createDirectory(root.child("a"))
        fs.createDirectory(root.child("b"))
        write(root.child("a").child("m.bin"), 7)
        write(root.child("b").child("m.bin"), 1)
        ops.copy(listOf(root.child("a").child("m.bin")), root.child("b"), move = true, ConflictResolver.ALWAYS_SKIP)
        assertNotNull(fs.stat(root.child("a").child("m.bin")))
    }

    @Test fun recycleBinRoundTrip() {
        val bin = RecycleBin(fs, root.child(".strata").child("trash"))
        write(root.child("keep.txt"), 4)
        val item = bin.trash(root.child("keep.txt"))!!
        assertNull(fs.stat(root.child("keep.txt")))
        assertEquals(listOf("keep.txt"), bin.list().map { it.name })

        write(root.child("keep.txt"), 1) // name now taken
        val restored = bin.restore(item)
        assertEquals("keep (1).txt", restored.name)
        assertTrue(bin.list().isEmpty())
    }

    @Test fun searchGlobAndCategory() = runTest {
        fs.createDirectory(root.child("d").child("deep"))
        write(root.child("d").child("deep").child("Photo1.JPG"), 5)
        write(root.child("d").child("notes.txt"), 5)
        write(root.child(".hidden.jpg"), 5)
        val search = FileSearch(vfs)

        val glob = search.search(root, SearchQuery(text = "photo*.jpg")).toList().map { it.name }
        assertEquals(listOf("Photo1.JPG"), glob)

        val images = search.search(root, SearchQuery(categories = setOf(FileCategory.IMAGE), includeHidden = true))
            .toList().map { it.name }.sorted()
        assertEquals(listOf(".hidden.jpg", "Photo1.JPG"), images)
    }
}
