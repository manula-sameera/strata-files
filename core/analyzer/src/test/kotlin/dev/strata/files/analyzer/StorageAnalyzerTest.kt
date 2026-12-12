package dev.strata.files.analyzer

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

class StorageAnalyzerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val analyzer = StorageAnalyzer(Vfs(listOf(LocalFileSystem())))
    private val day = 24L * 3600 * 1000
    private val now = 1_800_000_000_000L

    private fun file(rel: String, bytes: Int, fill: Int = rel.hashCode(), ageDays: Int = 30): File =
        File(tmp.root, rel).apply {
            parentFile.mkdirs()
            writeBytes(ByteArray(bytes) { (fill + it).toByte() })
            setLastModified(now - ageDays * day)
        }

    private fun dir(rel: String) = File(tmp.root, rel).apply { mkdirs() }
    private val root get() = VfsPath.local(tmp.root.absolutePath)
    // Compare against the normalised VfsPath form so this also holds on Windows (C:\x becomes /C:/x).
    private fun rel(p: VfsPath) = p.path.removePrefix(root.path + "/")

    @Test fun totalsLargestAndNewFiles() = runTest {
        file("DCIM/Camera/a.jpg", 5000)
        file("DCIM/Camera/b.jpg", 3000)
        file("DCIM/notes.txt", 10)
        file("Music/song.mp3", 2000, ageDays = 1)
        file("Download/x.bin", 100, ageDays = 2)
        val r = analyzer.scan(root, ScanOptions(largestCount = 2, largeFileBytes = 2500, now = now))
        assertEquals(5, r.totalFiles)
        assertEquals(10110L, r.totalBytes)
        assertEquals(listOf("DCIM/Camera/a.jpg", "DCIM/Camera/b.jpg"), r.largestFiles.map { rel(it.path) })
        assertEquals(2, r.largeFileCount)
        assertEquals(listOf("Music/song.mp3", "Download/x.bin"), r.newFiles.map { rel(it.path) })
    }

    @Test fun biggestFoldersDescendIntoDominantChild() = runTest {
        file("DCIM/Camera/a.jpg", 9000)
        file("DCIM/other.jpg", 100)
        file("Music/one/a.mp3", 3000)
        file("Music/two/b.mp3", 3000)
        val r = analyzer.scan(root, ScanOptions(now = now))
        assertEquals(listOf("DCIM/Camera" to 9000L, "Music" to 6000L), r.biggestFolders.map { rel(it.path) to it.bytes })
    }

    @Test fun junkKinds() = runTest {
        file("Android/data/com.example/cache/c1", 400)
        file("Android/data/com.example/cache/sub/c2", 100)
        file("Android/data/com.example/files/keep", 50)
        file("DCIM/.thumbnails/t1", 300)
        file("Download/old.apk", 1000)
        file("Download/part.tmp", 7)
        dir("Empty/inner/deeper")
        dir("Music") // standard folder: kept even when empty
        dir("Android/data/com.other/files") // never reported under Android/
        val r = analyzer.scan(root, ScanOptions(now = now))
        val got = r.junk.map { rel(it.entry.path) to it.kind }.toSet()
        assertEquals(
            setOf(
                "Android/data/com.example/cache" to JunkKind.CACHE,
                "DCIM/.thumbnails" to JunkKind.THUMBNAILS,
                "Download/old.apk" to JunkKind.APK,
                "Download/part.tmp" to JunkKind.TEMP,
                "Empty" to JunkKind.EMPTY_FOLDER,
            ),
            got,
        )
        assertEquals(500L, r.junk.first { it.kind == JunkKind.CACHE }.bytes)
        assertEquals(1807L, r.junkBytes)
    }

    @Test fun recycleBinIsSkipped() = runTest {
        file(".strata/trash/files/x", 5000)
        file("a", 1)
        val r = analyzer.scan(root, ScanOptions(now = now))
        assertEquals(1, r.totalFiles)
    }

    @Test fun duplicatesBySizeThenHash() = runTest {
        val big = (StorageAnalyzer.HEAD_BYTES + 5000).toInt()
        file("a/one.bin", big, fill = 1)
        file("b/one-copy.bin", big, fill = 1)
        file("c/one-copy2.bin", big, fill = 1)
        // Same size and same first 16 KiB, different tail: not a duplicate.
        File(tmp.root, "d/near.bin").apply {
            parentFile.mkdirs()
            writeBytes(ByteArray(big) { i -> if (i == big - 1) 99 else (1 + i).toByte() })
        }
        file("small/x.txt", 10, fill = 7)
        file("small/y.txt", 10, fill = 7)
        file("small/z.txt", 10, fill = 8) // same size, different bytes
        file("empty1", 0)
        file("empty2", 0) // empty files are never duplicates
        val r = analyzer.scan(root, ScanOptions(now = now))
        var lastDone = 0L
        val groups = analyzer.findDuplicates(r.sameSizeGroups) { done, total -> assertTrue(done <= total); lastDone = done }
        assertEquals(2, groups.size)
        assertEquals(setOf("a/one.bin", "b/one-copy.bin", "c/one-copy2.bin"), groups[0].files.map { rel(it.path) }.toSet())
        assertEquals(2L * big, groups[0].reclaimableBytes)
        assertEquals(setOf("small/x.txt", "small/y.txt"), groups[1].files.map { rel(it.path) }.toSet())
        assertTrue(lastDone > 0)
    }

    @Test fun scanStopsWhenCancelled() = runTest {
        repeat(50) { file("d$it/f", 10) }
        var seen = 0
        var job: Job? = null
        job = launch {
            analyzer.scan(root, ScanOptions(now = now)) { p ->
                seen = p.folders
                if (p.folders == 5) job?.cancel()
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(5, seen)
    }

    @Test fun unreadableFoldersAreCounted() = runTest {
        val locked = dir("locked")
        File(locked, "f").writeText("x")
        locked.setReadable(false)
        try {
            val r = analyzer.scan(root, ScanOptions(now = now))
            // Root can read anything; only assert when the permission bit was honoured.
            if (!locked.canRead()) assertEquals(1, r.unreadableFolders)
        } finally {
            locked.setReadable(true)
        }
    }

    @Test fun treeHoldsRecursiveSizesSortedBySize() = runTest {
        file("DCIM/Camera/a.jpg", 5000); file("DCIM/b.jpg", 1000); file("Music/s.mp3", 2000); dir("Empty")
        val t = analyzer.scan(root, ScanOptions(now = now)).tree
        assertEquals(8000L, t.bytes); assertEquals(3, t.files); assertEquals(4, t.folders)
        assertEquals(listOf("DCIM", "Music", "Empty"), t.children.map { it.name })
        val dcim = t.children[0]
        assertEquals(6000L, dcim.bytes); assertEquals(2, dcim.files); assertEquals(1, dcim.folders)
        assertEquals("Camera", t.find(dcim.children[0].path)!!.name)
    }

    @Test fun withoutSubtractsFromAncestors() = runTest {
        file("DCIM/Camera/a.jpg", 5000); file("DCIM/Camera/Old/x.jpg", 700); file("DCIM/b.jpg", 1000)
        val t = analyzer.scan(root, ScanOptions(now = now)).tree
        val old = t.children[0].children[0].children[0]
        val b = VfsPath.local(File(tmp.root, "DCIM/b.jpg").absolutePath)
        val pruned = t.without(listOf(old.path), mapOf(b to 1000L))
        assertEquals(5000L, pruned.bytes); assertEquals(1, pruned.files); assertEquals(2, pruned.folders)
        assertEquals(5000L, pruned.children[0].bytes)
        assertTrue(pruned.children[0].children[0].children.isEmpty())
    }

    @Test fun replacingGraftsARescannedFolder() = runTest {
        file("DCIM/Camera/a.jpg", 5000); file("DCIM/b.jpg", 1000); file("Music/s.mp3", 300)
        val t = analyzer.scan(root, ScanOptions(now = now)).tree
        // Files move into DCIM/Camera/New after the scan; only that branch is scanned again.
        file("DCIM/Camera/New/c.jpg", 2000); file("DCIM/Camera/New/d.jpg", 100)
        val camera = VfsPath.local(File(tmp.root, "DCIM/Camera").absolutePath)
        val target = VfsPath.local(File(tmp.root, "DCIM/Camera/New").absolutePath)
        assertEquals(camera, t.deepestFolderOf(target)!!.path)
        val fresh = analyzer.scan(camera, ScanOptions(now = now)).tree
        val grafted = t.replacing(fresh)!!
        assertEquals(8400L, grafted.bytes); assertEquals(5, grafted.files); assertEquals(t.folders + 1, grafted.folders)
        val dcim = grafted.children.first { it.name == "DCIM" }
        assertEquals(8100L, dcim.bytes)
        assertEquals("Camera", dcim.children.single().name)
        assertEquals(7100L, dcim.children.single().bytes)
        assertEquals(null, t.replacing(analyzer.scan(VfsPath.local(tmp.newFolder("elsewhere").absolutePath), ScanOptions(now = now)).tree))
    }

    @Test fun topNKeepsLargest() {
        val t = TopN<Int>(3, naturalOrder())
        listOf(5, 1, 9, 3, 7, 2).forEach(t::offer)
        assertEquals(listOf(9, 7, 5), t.sortedDescending())
    }
}
