package dev.strata.files.backup

import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.VfsProvider
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/** What a source file looked like when it was last copied. */
data class FileState(val size: Long, val modified: Long)

data class BackupResult(
    val copied: Int,
    /** Files already up to date in the target. */
    val unchanged: Int,
    val bytesCopied: Long,
    val failures: List<Pair<String, String>>,
    /** Mirror: files and folders removed from the target. */
    val deleted: Int = 0,
    /** Two-way: files copied from the target back to the source (included in [copied]). */
    val copiedBack: Int = 0,
)

enum class BackupMode {
    /** New and changed files go to the target; nothing is ever deleted. */
    COPY,
    /** As [COPY], then whatever is in the target but no longer in the source is deleted. */
    MIRROR,
    /** Changes on either side go to the other; when both changed the newer file wins. Nothing is deleted. */
    TWO_WAY,
}

/**
 * Incremental one-way backup of folders to a target folder on any backend.
 *
 * Each source folder is copied to `target/<source folder name>/`. A file is copied when it is missing from the
 * target, when the target copy has a different size, or when its size or modification time differs from the
 * [state] recorded at its last successful copy. Files deleted from the source stay in the backup; nothing in the
 * source is ever changed. [state] (keys `<source name>/<relative path>`) is updated as files are copied, so a
 * cancelled run keeps its progress; the caller persists it with [BackupState].
 */
class BackupEngine(private val vfs: Vfs, private val skipDirNames: Set<String> = setOf(".strata")) {

    private class Planned(val source: VfsEntry, val targetDir: VfsPath, val key: String)

    suspend fun run(
        sources: List<VfsPath>,
        target: VfsPath,
        state: MutableMap<String, FileState>,
        mode: BackupMode = BackupMode.COPY,
        onProgress: (OperationProgress) -> Unit = {},
    ): BackupResult {
        if (mode == BackupMode.TWO_WAY) return sync(sources, target, state, onProgress)
        val dst = vfs.provider(target)
        if (dst.stat(target) == null) dst.createDirectory(target)
        val names = sources.map { it.name }
        if (names.toSet().size != names.size) throw VfsException("Two source folders have the same name")

        val failures = mutableListOf<Pair<String, String>>()
        val todo = mutableListOf<Planned>()
        val seen = HashSet<String>()
        var unchanged = 0
        // Mirror: target entries with no source counterpart, deleted once everything else went well.
        val extras = mutableListOf<VfsPath>()

        // Plan: walk each source next to its target folder, listing every target folder once.
        suspend fun plan(dir: VfsEntry, targetDir: VfsPath, prefix: String) {
            currentCoroutineContext().ensureActive()
            onProgress(OperationProgress(currentName = dir.name))
            val children = try {
                vfs.provider(dir.path).list(dir.path)
            } catch (e: Exception) {
                failures += prefix to (e.message ?: "cannot read folder")
                return
            }
            val existing: Map<String, VfsEntry> = runCatching { dst.list(targetDir) }.getOrDefault(emptyList()).associateBy { it.name }
            if (mode == BackupMode.MIRROR) {
                if (children.isEmpty() && existing.isNotEmpty() && prefix.indexOf('/') < 0) {
                    // An empty source folder (an unmounted card, a folder emptied by mistake) never empties the backup.
                    failures += prefix to "source folder is empty; nothing was deleted from the backup"
                } else {
                    val names = children.map { it.name }.toSet()
                    existing.values.filter { it.name !in names && it.name !in skipDirNames }.forEach { extras += it.path }
                }
            }
            for (c in children) {
                val key = "$prefix/${c.name}"
                if (c.isDirectory) {
                    if (c.name in skipDirNames) continue
                    plan(c, targetDir.child(c.name), key)
                } else {
                    seen += key
                    val there = existing[c.name]
                    val before = state[key]
                    val same = there != null && !there.isDirectory && there.size == c.size &&
                        before != null && before.size == c.size && before.modified == c.lastModified
                    if (same) unchanged++ else todo += Planned(c, targetDir, key)
                }
            }
        }
        for (s in sources) {
            val entry = vfs.provider(s).stat(s)
            if (entry == null || !entry.isDirectory) {
                failures += s.name to "source folder not found"
                continue
            }
            plan(entry, target.child(s.name), s.name)
        }

        val totalBytes = todo.sumOf { it.source.size }
        var progress = OperationProgress(filesTotal = todo.size, bytesTotal = totalBytes)
        onProgress(progress)
        var copied = 0
        var bytes = 0L
        val made = HashSet<VfsPath>()
        for (p in todo) {
            currentCoroutineContext().ensureActive()
            progress = progress.copy(currentName = p.source.name)
            onProgress(progress)
            val base = progress.bytesDone
            try {
                ensureDir(dst, p.targetDir, made)
                val out = p.targetDir.child(p.source.name)
                if (dst.stat(out)?.isDirectory == true) throw VfsException("a folder named ${p.source.name} is in the way")
                var done = 0L
                vfs.provider(p.source.path).openInput(p.source.path).use { input ->
                    dst.openOutput(out).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            progress = progress.copy(bytesDone = base + done)
                            onProgress(progress)
                        }
                    }
                }
                state[p.key] = FileState(p.source.size, p.source.lastModified)
                copied++
                bytes += done
            } catch (e: VfsException) {
                failures += p.key to (e.message ?: "error")
            } catch (e: IOException) {
                failures += p.key to (e.message ?: "I/O error")
            }
            progress = progress.copy(filesDone = progress.filesDone + 1, bytesDone = base + p.source.size)
            onProgress(progress)
        }
        // Mirror deletes only after a clean run: a source that couldn't be read must not empty its backup.
        var deleted = 0
        if (mode == BackupMode.MIRROR && failures.isEmpty()) {
            for (x in extras) {
                currentCoroutineContext().ensureActive()
                onProgress(progress.copy(currentName = x.name))
                try {
                    dst.delete(x, recursive = true)
                    deleted++
                } catch (e: Exception) {
                    failures += x.name to (e.message ?: "could not delete")
                }
            }
        }
        // Forget files that are gone from the source (their copies stay in the backup).
        if (failures.isEmpty()) state.keys.retainAll(seen)
        return BackupResult(copied, unchanged, bytes, failures, deleted = deleted)
    }

    /**
     * Two-way: each source folder and its `target/<name>` are kept in step. [state] remembers both sides of every file
     * after it was last in step (`key` for the source, `TARGET_PREFIX + key` for the target), so a side that changed
     * since is copied over the one that didn't; when both changed, the later modification time wins. A file missing
     * on one side is copied there (deletions don't travel). A file on one side and a folder on the other is reported.
     */
    private suspend fun sync(
        sources: List<VfsPath>,
        target: VfsPath,
        state: MutableMap<String, FileState>,
        onProgress: (OperationProgress) -> Unit,
    ): BackupResult {
        val dst = vfs.provider(target)
        if (dst.stat(target) == null) dst.createDirectory(target)
        val names = sources.map { it.name }
        if (names.toSet().size != names.size) throw VfsException("Two source folders have the same name")
        val failures = mutableListOf<Pair<String, String>>()
        val seen = HashSet<String>()
        var unchanged = 0
        // (from, to directory, key, true when going back to the source)
        val todo = mutableListOf<Triple<VfsEntry, VfsPath, Pair<String, Boolean>>>()

        fun changed(e: VfsEntry, before: FileState?) = before == null || before.size != e.size || before.modified != e.lastModified

        suspend fun walk(left: VfsPath, right: VfsPath, prefix: String) {
            currentCoroutineContext().ensureActive()
            onProgress(OperationProgress(currentName = left.name))
            // A folder only on one side is walked too, with nothing on the other.
            val ls = if (vfs.provider(left).stat(left) == null) emptyList() else try { vfs.provider(left).list(left) } catch (e: Exception) { failures += prefix to (e.message ?: "cannot read folder"); return }
            val rs = if (dst.stat(right) == null) emptyList() else try { dst.list(right) } catch (e: Exception) { failures += prefix to (e.message ?: "cannot read folder"); return }
            val lm = ls.filter { it.name !in skipDirNames }.associateBy { it.name }
            val rm = rs.filter { it.name !in skipDirNames }.associateBy { it.name }
            for (name in (lm.keys + rm.keys).sorted()) {
                val l = lm[name]
                val r = rm[name]
                val key = "$prefix/$name"
                when {
                    l != null && r != null && l.isDirectory != r.isDirectory -> failures += key to "a file on one side is a folder on the other"
                    (l ?: r)!!.isDirectory -> walk(left.child(name), right.child(name), key)
                    else -> {
                        seen += key
                        when {
                            r == null -> todo += Triple(l!!, right, key to false)
                            l == null -> todo += Triple(r, left, key to true)
                            else -> {
                                val lc = changed(l, state[key])
                                val rc = changed(r, state[TARGET_PREFIX + key])
                                when {
                                    !lc && !rc -> unchanged++
                                    // Never synced, same size and time: already in step.
                                    state[key] == null && l.size == r.size && kotlin.math.abs(l.lastModified - r.lastModified) <= 2_000 -> {
                                        state[key] = FileState(l.size, l.lastModified); state[TARGET_PREFIX + key] = FileState(r.size, r.lastModified); unchanged++
                                    }
                                    lc && !rc -> todo += Triple(l, right, key to false)
                                    rc && !lc -> todo += Triple(r, left, key to true)
                                    l.lastModified >= r.lastModified -> todo += Triple(l, right, key to false)
                                    else -> todo += Triple(r, left, key to true)
                                }
                            }
                        }
                    }
                }
            }
        }
        for (s in sources) {
            val entry = vfs.provider(s).stat(s)
            if (entry == null || !entry.isDirectory) { failures += s.name to "source folder not found"; continue }
            walk(s, target.child(s.name), s.name)
        }

        var progress = OperationProgress(filesTotal = todo.size, bytesTotal = todo.sumOf { it.first.size })
        onProgress(progress)
        var copied = 0
        var back = 0
        var bytes = 0L
        val made = HashSet<VfsPath>()
        for ((from, toDir, info) in todo) {
            currentCoroutineContext().ensureActive()
            val (key, toSource) = info
            progress = progress.copy(currentName = from.name)
            onProgress(progress)
            try {
                val toProvider = vfs.provider(toDir)
                ensureDir(toProvider, toDir, made)
                val out = toDir.child(from.name)
                vfs.provider(from.path).openInput(from.path).use { input -> toProvider.openOutput(out).use { input.copyTo(it, 64 * 1024) } }
                toProvider.setLastModified(out, from.lastModified)
                // Both sides as they are now, so the next run sees no change.
                val now = toProvider.stat(out) ?: throw VfsException("the copy of ${from.name} is missing")
                val (l, r) = if (toSource) now to from else from to now
                state[key] = FileState(l.size, l.lastModified)
                state[TARGET_PREFIX + key] = FileState(r.size, r.lastModified)
                copied++
                if (toSource) back++
                bytes += from.size
            } catch (e: VfsException) {
                failures += key to (e.message ?: "error")
            } catch (e: IOException) {
                failures += key to (e.message ?: "I/O error")
            }
            progress = progress.copy(filesDone = progress.filesDone + 1, bytesDone = progress.bytesDone + from.size)
            onProgress(progress)
        }
        if (failures.isEmpty()) state.keys.retainAll(seen + seen.map { TARGET_PREFIX + it })
        return BackupResult(copied, unchanged, bytes, failures, copiedBack = back)
    }

    companion object {
        /** Prefix of the [FileState] keys that remember the target side in two-way runs. */
        const val TARGET_PREFIX = "\u0001target/"
    }

    private fun ensureDir(p: VfsProvider, dir: VfsPath, made: MutableSet<VfsPath>) {
        if (dir in made) return
        dir.parent?.let { ensureDir(p, it, made) }
        val e = p.stat(dir)
        if (e == null) p.createDirectory(dir) else if (!e.isDirectory) throw VfsException("a file named ${dir.name} is in the way")
        made += dir
    }
}

/** Plain-text form of a backup's [FileState] map: one `size<TAB>modified<TAB>key` line per file. */
object BackupState {
    fun encode(state: Map<String, FileState>): String =
        state.entries.sortedBy { it.key }.joinToString("") { (k, v) -> "${v.size}\t${v.modified}\t$k\n" }

    fun decode(text: String): MutableMap<String, FileState> {
        val out = HashMap<String, FileState>()
        text.lineSequence().forEach { line ->
            val f = line.split('\t', limit = 3)
            if (f.size == 3) {
                val size = f[0].toLongOrNull()
                val mod = f[1].toLongOrNull()
                if (size != null && mod != null && f[2].isNotEmpty()) out[f[2]] = FileState(size, mod)
            }
        }
        return out
    }
}

/** When scheduled backups run. */
object BackupSchedule {
    /**
     * Milliseconds from [now] to the next [hour]:[minute] in [zone] (today if still ahead, else tomorrow).
     * For a weekly job [dayOfWeek] (1 = Monday ... 7 = Sunday) picks the day.
     */
    fun delayUntil(now: Long, hour: Int, minute: Int, zone: java.util.TimeZone = java.util.TimeZone.getDefault(), dayOfWeek: Int? = null): Long {
        val cal = java.util.Calendar.getInstance(zone).apply {
            timeInMillis = now
            set(java.util.Calendar.HOUR_OF_DAY, hour)
            set(java.util.Calendar.MINUTE, minute)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        if (dayOfWeek != null) {
            // Calendar: Sunday = 1 ... Saturday = 7. ISO: Monday = 1 ... Sunday = 7.
            val want = dayOfWeek % 7 + 1
            while (cal.get(java.util.Calendar.DAY_OF_WEEK) != want || cal.timeInMillis <= now) cal.add(java.util.Calendar.DAY_OF_MONTH, 1)
        } else if (cal.timeInMillis <= now) {
            cal.add(java.util.Calendar.DAY_OF_MONTH, 1)
        }
        return cal.timeInMillis - now
    }
}
