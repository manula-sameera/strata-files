package dev.strata.files.rename

import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone

class BatchRenameTest {
    @get:Rule val tmp = TemporaryFolder()

    private val utc = TimeZone.getTimeZone("UTC")
    private val dir = VfsPath.local("/photos")
    // 2026-07-14 09:15:22 UTC
    private val july14 = 1_784_020_522_000L

    private fun item(name: String, isDir: Boolean = false, modified: Long = july14, taken: Long? = null, parent: VfsPath = dir) =
        RenameItem(VfsEntry(parent.child(name), isDir, 0, modified), taken)

    private fun names(items: List<RenameItem>, rules: RenameRules, siblings: Map<VfsPath, Collection<String>> = emptyMap()) =
        BatchRename.preview(items, rules.copy(timeZone = utc), siblings).plans.map { it.newName }

    @Test fun templateFieldsAndCounter() {
        val items = listOf(item("IMG_1.jpg", taken = july14 + 86_400_000L), item("IMG_2.JPG"), item("notes"))
        assertEquals(
            listOf("Lisbon_2026-07-15_001.jpg", "Lisbon_2026-07-14_002.JPG", "Lisbon_2026-07-14_003"),
            names(items, RenameRules(template = "Lisbon_{taken}_{n:3}")),
        )
        assertEquals(
            listOf("photos-10-IMG_1.jpg", "photos-15-IMG_2.JPG", "photos-20-notes"),
            names(items, RenameRules(template = "{parent}-{n}-{name}", counterStart = 10, counterStep = 5)),
        )
        assertEquals(listOf("20260714 0915 jpg.jpg"), names(items.take(1), RenameRules(template = "{date:yyyyMMdd HHmm} {ext}")))
        assertEquals(listOf("{IMG_1}.jpg"), names(items.take(1), RenameRules(template = "{{{name}}}")))
    }

    @Test fun findReplaceCaseAndExtension() {
        val items = listOf(item("My Holiday photo.JPEG"), item(".bashrc"), item("archive."), item("Old Folder", isDir = true))
        assertEquals(
            listOf("my trip photo.jpeg", ".bashrc", "archive.", "old folder"),
            names(items, RenameRules(find = "holiday", replace = "trip", case = NameCase.LOWER, extension = ExtensionRule.Lowercase)),
        )
        assertEquals(
            listOf("My-Holiday-photo.jpg", ".bashrc.jpg", "archive.jpg", "Old-Folder"),
            names(items, RenameRules(find = "\\s+", replace = "-", regex = true, extension = ExtensionRule.Replace(".jpg"))),
        )
        assertEquals(listOf("IMG 0412 (copy).jpg"), names(listOf(item("IMG_0412-copy.jpg")),
            RenameRules(find = "(\\w+)_(\\d+)-copy", replace = "$1 $2 (copy)", regex = true)))
        assertEquals(listOf("A $1 b.txt"), names(listOf(item("a x b.txt")), RenameRules(find = "x", replace = "$1", case = NameCase.SENTENCE)))
        assertEquals(listOf("Don't Stop Me"), names(listOf(item("DON'T stop ME", isDir = true)), RenameRules(case = NameCase.TITLE)))
        assertEquals(listOf("report"), names(listOf(item("report.pdf")), RenameRules(extension = ExtensionRule.Remove)))
    }

    @Test fun badRulesAreReported() {
        for ((rules, message) in listOf(
            RenameRules(template = "{size}") to "Unknown field {size}",
            RenameRules(template = "{name") to "A { has no closing }",
            RenameRules(template = "{n:0}") to "Counter width must be 1 to 12",
            RenameRules(find = "(", regex = true) to "Bad regular expression",
            RenameRules(template = "{date:qq}") to "Bad date pattern: qq",
        )) {
            val e = runCatching { BatchRename.preview(listOf(item("a.txt")), rules) }.exceptionOrNull()
            assertTrue("$rules gave $e", e is RenameRuleException && e.message!!.startsWith(message))
        }
    }

    @Test fun problemsAreFlagged() {
        val items = listOf(item("a.jpg"), item("b.jpg"), item("c.jpg"), item("d.jpg"), item("e.jpg"))
        val preview = BatchRename.preview(
            items,
            RenameRules(template = "{name}"),
        )
        assertTrue(preview.plans.all { it.status == RenameStatus.UNCHANGED })

        val p = BatchRename.preview(
            listOf(item("a.jpg"), item("b.jpg"), item("c.jpg"), item("time.jpg")),
            RenameRules(template = "{n}", counterStart = 1).copy(timeZone = utc),
            siblings = mapOf(dir to listOf("a.jpg", "b.jpg", "c.jpg", "time.jpg", "2.jpg", "other.txt")),
        ).plans
        // "2.jpg" belongs to a file outside the batch; 1 and 3 are free; "4.jpg" is free.
        assertEquals(listOf(RenameStatus.OK, RenameStatus.EXISTS, RenameStatus.OK, RenameStatus.OK), p.map { it.status })

        val dup = BatchRename.preview(listOf(item("x1.txt"), item("X2.TXT")), RenameRules(template = "same", extension = ExtensionRule.Lowercase)).plans
        assertEquals(listOf(RenameStatus.DUPLICATE, RenameStatus.DUPLICATE), dup.map { it.status })
        // Case-sensitive storage keeps "same.txt" and "same.TXT" apart... both lowercase here, so still the same.
        val caseOnly = BatchRename.preview(listOf(item("x1.txt"), item("x2.txt")), RenameRules(template = "Same{n}"), caseInsensitive = false).plans
        assertTrue(caseOnly.all { it.status == RenameStatus.OK })

        val bad = BatchRename.preview(listOf(item("a.txt")), RenameRules(template = "{date:HH:mm}").copy(timeZone = utc)).plans.single()
        assertEquals(RenameStatus.INVALID, bad.status)
        assertEquals("Can't contain \\ / : * ? \" < > |", bad.problem)
    }

    @Test fun blockedItemBlocksTheNextOne() {
        // c -> d is blocked by an outside "d"; so c stays, which blocks b -> c, which blocks a -> b.
        val p = BatchRename.preview(
            listOf(item("a", isDir = true), item("b", isDir = true), item("c", isDir = true)),
            RenameRules(find = "^(.)$", regex = true, replace = "x").copy(template = "{name}"),
        )
        assertTrue(p.plans.all { it.status == RenameStatus.DUPLICATE })
        val chain = BatchRename.preview(
            listOf(item("a", isDir = true), item("b", isDir = true), item("c", isDir = true)),
            RenameRules(template = "{name}", find = "", case = NameCase.KEEP).let { it },
        )
        assertTrue(chain.plans.all { it.status == RenameStatus.UNCHANGED })
        val shifted = BatchRename.preview(
            listOf(item("1", isDir = true), item("2", isDir = true), item("3", isDir = true)),
            RenameRules(template = "{n}", counterStart = 2),
            siblings = mapOf(dir to listOf("1", "2", "3", "4")),
        ).plans
        assertEquals(listOf(RenameStatus.EXISTS, RenameStatus.EXISTS, RenameStatus.EXISTS), shifted.map { it.status })
    }

    @Test fun problemWith() {
        assertNull(BatchRename.problemWith("ok name.txt"))
        assertEquals("Name is empty", BatchRename.problemWith(" "))
        assertEquals("Name is not allowed", BatchRename.problemWith(".."))
        assertEquals("Name is too long", BatchRename.problemWith("é".repeat(128)))
        assertEquals("Starts or ends with a space", BatchRename.problemWith("x "))
    }

    @Test fun appliesSwapsCyclesAndCaseChangesOnDisk() = runTest {
        val root = tmp.newFolder("d")
        for (n in listOf("a.txt", "b.txt", "c.txt", "keep.txt", "photo.JPG")) File(root, n).writeText(n)
        val local = LocalFileSystem()
        val dirPath = VfsPath.local(root.absolutePath)
        fun entry(n: String) = RenameItem(local.stat(dirPath.child(n))!!)
        fun plan(from: String, to: String) = RenamePlan(entry(from), to, RenameStatus.OK)

        val out = BatchRename.apply(
            listOf(plan("a.txt", "b.txt"), plan("b.txt", "c.txt"), plan("c.txt", "a.txt"), plan("photo.JPG", "photo.jpg"), plan("keep.txt", "kept.txt")),
            providerFor = { local },
        )
        assertEquals(5, out.result.processed)
        assertTrue(out.result.failures.isEmpty())
        assertEquals("a.txt", File(root, "b.txt").readText())
        assertEquals("b.txt", File(root, "c.txt").readText())
        assertEquals("c.txt", File(root, "a.txt").readText())
        assertEquals("keep.txt", File(root, "kept.txt").readText())
        assertTrue(root.list()!!.contains("photo.jpg"))
        assertTrue(root.list()!!.none { it.startsWith(".strata-rename") })

        val back = BatchRename.undo(out.done, providerFor = { local })
        assertTrue(back.result.failures.isEmpty())
        for (n in listOf("a.txt", "b.txt", "c.txt", "keep.txt")) assertEquals(n, File(root, n).readText())
        assertTrue(root.list()!!.contains("photo.JPG"))
    }

    @Test fun failuresAreReportedAndOthersCarryOn() = runTest {
        val root = tmp.newFolder("e")
        File(root, "one.txt").writeText("1")
        File(root, "two.txt").writeText("2")
        val local = LocalFileSystem()
        val dirPath = VfsPath.local(root.absolutePath)
        val ghost = RenameItem(VfsEntry(dirPath.child("ghost.txt"), false, 0, 0))
        val out = BatchRename.apply(
            listOf(
                RenamePlan(ghost, "spirit.txt", RenameStatus.OK),
                RenamePlan(RenameItem(local.stat(dirPath.child("one.txt"))!!), "uno.txt", RenameStatus.OK),
                RenamePlan(RenameItem(local.stat(dirPath.child("two.txt"))!!), "dos.txt", RenameStatus.EXISTS),
            ),
            providerFor = { local },
        )
        assertEquals(1, out.result.processed)
        assertEquals(1, out.result.failures.size)
        assertTrue(File(root, "uno.txt").exists())
        assertTrue(File(root, "two.txt").exists())
    }
}
