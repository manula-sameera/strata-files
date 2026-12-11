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
)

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
        onProgress: (OperationProgress) -> Unit = {},
    ): BackupResult {
        val dst = vfs.provider(target)
        if (dst.stat(target) == null) dst.createDirectory(target)
        val names = sources.map { it.name }
        if (names.toSet().size != names.size) throw VfsException("Two source folders have the same name")

        val failures = mutableListOf<Pair<String, String>>()
        val todo = mutableListOf<Planned>()
        val seen = HashSet<String>()
        var unchanged = 0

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
        // Forget files that are gone from the source (their copies stay in the backup).
        if (failures.isEmpty()) state.keys.retainAll(seen)
        return BackupResult(copied, unchanged, bytes, failures)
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
