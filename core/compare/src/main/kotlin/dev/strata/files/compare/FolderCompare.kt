package dev.strata.files.compare

import dev.strata.files.vfs.ConflictChoice
import dev.strata.files.vfs.ConflictDecision
import dev.strata.files.vfs.ConflictResolver
import dev.strata.files.vfs.FileOperations
import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.naturalCompare
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest
import java.util.Locale

enum class DiffKind {
    /** Only in the left folder (a folder here means its whole tree). */
    ONLY_LEFT,
    ONLY_RIGHT,
    /** Same size or not, the left copy was modified later. */
    LEFT_NEWER,
    RIGHT_NEWER,
    /** Same time (within the tolerance) but a different size, or different content when contents are compared. */
    DIFFERENT,
    /** A file on one side and a folder of the same name on the other. */
    TYPE_CLASH,
    SAME,
}

/** One name found on either side; [relPath] is relative to the compared folders, with `/` separators. */
data class Diff(val relPath: String, val left: VfsEntry?, val right: VfsEntry?, val kind: DiffKind) {
    val name: String get() = relPath.substringAfterLast('/')
    val isDirectory: Boolean get() = (left ?: right)?.isDirectory == true
}

data class CompareOptions(
    /** Go into folders found on both sides. */
    val recursive: Boolean = true,
    /** Times closer than this count as equal: FAT keeps 2 s, many FTP servers only minutes. */
    val timeToleranceMs: Long = 2_000,
    /** When size and time disagree in a way that can't tell (same size, different time), read both files. */
    val compareContent: Boolean = false,
    val includeHidden: Boolean = false,
    /** Match "Photo.JPG" with "photo.jpg" (shared storage, FAT, SMB and most clouds ignore case). */
    val ignoreCase: Boolean = true,
)

data class CompareResult(
    val left: VfsPath,
    val right: VfsPath,
    val diffs: List<Diff>,
    /** Each folder walked on both sides, by relative path ("" is the top): its real path on the left and right. */
    val folders: Map<String, Pair<VfsPath, VfsPath>> = mapOf("" to (left to right)),
) {
    val changes: List<Diff> get() = diffs.filter { it.kind != DiffKind.SAME }
    fun count(kind: DiffKind) = diffs.count { it.kind == kind }
}

enum class Direction { TO_LEFT, TO_RIGHT }

/** Compares two folders on any backends registered in [vfs], and copies chosen differences across. */
class FolderCompare(private val vfs: Vfs) {

    suspend fun compare(
        left: VfsPath,
        right: VfsPath,
        options: CompareOptions = CompareOptions(),
        onProgress: (OperationProgress) -> Unit = {},
    ): CompareResult {
        if (left == right) throw VfsException("Choose two different folders")
        if (left.contains(right) || right.contains(left)) throw VfsException("One folder is inside the other")
        val out = mutableListOf<Diff>()
        val folders = LinkedHashMap<String, Pair<VfsPath, VfsPath>>()
        var seen = 0
        suspend fun walk(rel: String, l: VfsPath, r: VfsPath) {
            currentCoroutineContext().ensureActive()
            folders[rel] = l to r
            onProgress(OperationProgress(currentName = rel.ifEmpty { l.name }, filesDone = seen))
            val ls = list(l, options)
            val rs = list(r, options)
            fun key(e: VfsEntry) = if (options.ignoreCase) e.name.lowercase(Locale.ROOT) else e.name
            val lm = ls.associateBy(::key)
            val rm = rs.associateBy(::key)
            val keys = (lm.keys + rm.keys).sortedWith { a, b -> naturalCompare(a, b) }
            for (k in keys) {
                val a = lm[k]
                val b = rm[k]
                val name = (a ?: b)!!.name
                val path = if (rel.isEmpty()) name else "$rel/$name"
                seen++
                when {
                    a == null -> out += Diff(path, null, b, DiffKind.ONLY_RIGHT)
                    b == null -> out += Diff(path, a, null, DiffKind.ONLY_LEFT)
                    a.isDirectory != b.isDirectory -> out += Diff(path, a, b, DiffKind.TYPE_CLASH)
                    a.isDirectory -> if (options.recursive) walk(path, a.path, b.path) else out += Diff(path, a, b, DiffKind.SAME)
                    else -> out += Diff(path, a, b, fileKind(a, b, options))
                }
            }
        }
        walk("", left, right)
        onProgress(OperationProgress(filesDone = seen, filesTotal = seen))
        return CompareResult(left, right, out, folders)
    }

    private fun list(dir: VfsPath, options: CompareOptions): List<VfsEntry> =
        vfs.provider(dir).list(dir).filter { options.includeHidden || !it.isHidden }

    private suspend fun fileKind(a: VfsEntry, b: VfsEntry, options: CompareOptions): DiffKind {
        val dt = a.lastModified - b.lastModified
        val sameTime = kotlin.math.abs(dt) <= options.timeToleranceMs || a.lastModified <= 0 || b.lastModified <= 0
        return when {
            a.size == b.size && sameTime -> DiffKind.SAME
            a.size == b.size && options.compareContent -> if (sameContent(a.path, b.path)) DiffKind.SAME else newer(dt)
            sameTime -> DiffKind.DIFFERENT
            else -> newer(dt)
        }
    }

    private fun newer(dt: Long) = if (dt > 0) DiffKind.LEFT_NEWER else DiffKind.RIGHT_NEWER

    private suspend fun sameContent(a: VfsPath, b: VfsPath): Boolean {
        val da = digest(a)
        val db = digest(b)
        return da.contentEquals(db)
    }

    private suspend fun digest(p: VfsPath): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        vfs.provider(p).openInput(p).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest()
    }

    /**
     * Copies [diffs] from one side to the other, keeping their relative folders: what is only on one side is
     * copied over, and a newer or different file replaces the older one. Diffs that can't go in [direction]
     * (only on the target side, same, or a file/folder clash) are skipped and counted.
     */
    suspend fun copy(
        result: CompareResult,
        diffs: List<Diff>,
        direction: Direction,
        onProgress: (OperationProgress) -> Unit = {},
    ): OperationResult {
        val ops = FileOperations(vfs)
        val usable = diffs.filter { d -> sourceOf(d, direction) != null && d.kind != DiffKind.SAME && d.kind != DiffKind.TYPE_CLASH }
        val skipped = diffs.size - usable.size
        var processed = 0
        val failures = mutableListOf<Pair<VfsPath, String>>()
        // One copy per target folder, so each keeps its place in the tree.
        val byFolder = usable.groupBy { it.relPath.substringBeforeLast('/', "") }
        for ((relDir, group) in byFolder) {
            currentCoroutineContext().ensureActive()
            // The folder as it is spelled on the target side, which may differ in case.
            val pair = result.folders[relDir]
            if (pair == null) {
                group.forEach { failures += sourceOf(it, direction)!!.path to "The folder isn't on the other side" }
                continue
            }
            val targetDir = if (direction == Direction.TO_RIGHT) pair.second else pair.first
            // Only chosen items are copied, and the user chose to replace the older copy of each.
            val sources = group.map { sourceOf(it, direction)!! }
            val r = ops.copy(sources.map { it.path }, targetDir, move = false, resolver = REPLACE, onProgress = onProgress)
            processed += r.processed
            failures += r.failures
            // Copies get the time of their source, so comparing again shows them as the same.
            val failed = r.failures.map { it.first }.toSet()
            for (s in sources) if (s.path !in failed) keepTime(s, targetDir.child(s.name))
        }
        return OperationResult(processed, skipped, failures)
    }

    private suspend fun keepTime(src: VfsEntry, dst: VfsPath) {
        currentCoroutineContext().ensureActive()
        val provider = vfs.provider(dst)
        if (src.isDirectory) {
            val children = runCatching { vfs.provider(src.path).list(src.path) }.getOrDefault(emptyList())
            for (c in children) keepTime(c, dst.child(c.name))
        }
        val _ = runCatching { provider.setLastModified(dst, src.lastModified) }
    }

    private fun sourceOf(d: Diff, direction: Direction): VfsEntry? = if (direction == Direction.TO_RIGHT) d.left else d.right

    private fun VfsPath.contains(other: VfsPath): Boolean =
        scheme == other.scheme && authority == other.authority && (isRoot || other.path.startsWith("$path/"))

    private companion object {
        val REPLACE = ConflictResolver { _, _ -> ConflictDecision(ConflictChoice.REPLACE, applyToAll = true) }
    }
}
