package dev.strata.files.compare

import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FolderCompareTest {
    @get:Rule val tmp = TemporaryFolder()

    private val compare = FolderCompare(Vfs(listOf(LocalFileSystem())))
    private val t0 = 1_780_000_000_000L

    private fun file(root: File, rel: String, text: String, time: Long = t0) = File(root, rel).apply {
        parentFile.mkdirs()
        writeText(text)
        setLastModified(time)
    }

    private fun path(f: File) = VfsPath.local(f.absolutePath)

    private fun setup(): Pair<File, File> {
        val l = tmp.newFolder("left")
        val r = tmp.newFolder("right")
        file(l, "same.txt", "abc"); file(r, "same.txt", "abc", t0 + 1_000) // within 2 s
        file(l, "onlyLeft.txt", "x")
        file(r, "onlyRight.txt", "y")
        file(l, "newer.txt", "new", t0 + 60_000); file(r, "newer.txt", "old")
        file(l, "older.txt", "old"); file(r, "older.txt", "newer", t0 + 60_000)
        file(l, "size.txt", "four"); file(r, "size.txt", "five5")
        file(l, "sub/deep.txt", "d"); file(r, "sub/deep.txt", "d")
        file(l, "sub/inner/only.txt", "i")
        file(l, "Case.JPG", "c"); file(r, "case.jpg", "c")
        file(l, "clash", "file"); File(r, "clash").mkdirs()
        File(l, "emptyDir").mkdirs()
        file(l, ".hidden", "h")
        return l to r
    }

    @Test fun findsEveryKindOfDifference() = runTest {
        val (l, r) = setup()
        val res = compare.compare(path(l), path(r))
        val kinds = res.diffs.associate { it.relPath to it.kind }
        assertEquals(DiffKind.SAME, kinds["same.txt"])
        assertEquals(DiffKind.ONLY_LEFT, kinds["onlyLeft.txt"])
        assertEquals(DiffKind.ONLY_RIGHT, kinds["onlyRight.txt"])
        assertEquals(DiffKind.LEFT_NEWER, kinds["newer.txt"])
        assertEquals(DiffKind.RIGHT_NEWER, kinds["older.txt"])
        assertEquals(DiffKind.DIFFERENT, kinds["size.txt"])
        assertEquals(DiffKind.SAME, kinds["sub/deep.txt"])
        assertEquals(DiffKind.ONLY_LEFT, kinds["sub/inner"]) // a folder on one side is one row
        assertEquals(DiffKind.SAME, kinds["Case.JPG"])
        assertEquals(DiffKind.TYPE_CLASH, kinds["clash"])
        assertEquals(DiffKind.ONLY_LEFT, kinds["emptyDir"])
        assertTrue(".hidden" !in kinds)
        assertEquals(setOf("", "sub"), res.folders.keys)

        val strict = compare.compare(path(l), path(r), CompareOptions(ignoreCase = false, includeHidden = true, recursive = false))
        val k2 = strict.diffs.associate { it.relPath to it.kind }
        assertEquals(DiffKind.ONLY_LEFT, k2["Case.JPG"])
        assertEquals(DiffKind.ONLY_RIGHT, k2["case.jpg"])
        assertEquals(DiffKind.ONLY_LEFT, k2[".hidden"])
        assertEquals(DiffKind.SAME, k2["sub"])
    }

    @Test fun contentCompareSettlesSameSizeDifferentTime() = runTest {
        val l = tmp.newFolder("l2"); val r = tmp.newFolder("r2")
        file(l, "a.bin", "12345"); file(r, "a.bin", "12345", t0 + 3_600_000)
        file(l, "b.bin", "12345"); file(r, "b.bin", "54321", t0 + 3_600_000)
        val quick = compare.compare(path(l), path(r)).diffs.associate { it.relPath to it.kind }
        assertEquals(DiffKind.RIGHT_NEWER, quick["a.bin"])
        val deep = compare.compare(path(l), path(r), CompareOptions(compareContent = true)).diffs.associate { it.relPath to it.kind }
        assertEquals(DiffKind.SAME, deep["a.bin"])
        assertEquals(DiffKind.RIGHT_NEWER, deep["b.bin"])
    }

    @Test fun refusesNestedOrSameFolders() = runTest {
        val l = tmp.newFolder("outer")
        File(l, "inner").mkdirs()
        for ((a, b) in listOf(path(l) to path(l), path(l) to path(File(l, "inner")), path(File(l, "inner")) to path(l))) {
            val e = runCatching { compare.compare(a, b) }.exceptionOrNull()
            assertTrue("$a vs $b gave $e", e is VfsException)
        }
    }

    @Test fun copiesChosenDifferencesIntoTheRightFolders() = runTest {
        val (l, r) = setup()
        val res = compare.compare(path(l), path(r))
        val toRight = compare.copy(res, res.changes, Direction.TO_RIGHT)
        // onlyLeft, newer, size, sub/inner, emptyDir go right; older (right newer) also replaces when chosen;
        // onlyRight has nothing on the left and the file/folder clash is never touched.
        assertEquals(2, toRight.skipped)
        assertTrue(toRight.failures.isEmpty())
        assertEquals("x", File(r, "onlyLeft.txt").readText())
        assertEquals("new", File(r, "newer.txt").readText())
        assertEquals("old", File(r, "older.txt").readText())
        assertEquals("four", File(r, "size.txt").readText())
        assertEquals("i", File(r, "sub/inner/only.txt").readText())
        assertTrue(File(r, "emptyDir").isDirectory)
        assertTrue(File(r, "clash").isDirectory)

        val again = compare.compare(path(l), path(r))
        assertEquals(listOf("clash", "onlyRight.txt"), again.changes.map { it.relPath }.sorted())

        val back = compare.copy(again, again.changes, Direction.TO_LEFT)
        assertEquals(1, back.skipped)
        assertEquals("y", File(l, "onlyRight.txt").readText())
    }

    @Test fun copiesIntoTheFolderAsSpelledOnTheTargetSide() = runTest {
        val l = tmp.newFolder("l3"); val r = tmp.newFolder("r3")
        file(l, "Photos/new.jpg", "n")
        File(r, "photos").mkdirs()
        val res = compare.compare(path(l), path(r))
        compare.copy(res, res.changes, Direction.TO_RIGHT)
        assertTrue(File(r, "photos/new.jpg").exists())
        assertEquals(listOf("photos"), r.list()!!.toList())
    }
}
