package dev.strata.files.vfs

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class ConflictChoice { SKIP, REPLACE, KEEP_BOTH }

data class ConflictDecision(val choice: ConflictChoice, val applyToAll: Boolean = false)

/** Asked when a target already exists. Implementations may suspend to wait for the user. */
fun interface ConflictResolver {
    suspend fun resolve(source: VfsEntry, existing: VfsEntry): ConflictDecision

    companion object {
        val ALWAYS_SKIP = ConflictResolver { _, _ -> ConflictDecision(ConflictChoice.SKIP, true) }
        val ALWAYS_REPLACE = ConflictResolver { _, _ -> ConflictDecision(ConflictChoice.REPLACE, true) }
        val ALWAYS_KEEP_BOTH = ConflictResolver { _, _ -> ConflictDecision(ConflictChoice.KEEP_BOTH, true) }
    }
}

data class OperationProgress(
    val currentName: String = "",
    val filesDone: Int = 0,
    val filesTotal: Int = 0,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
) {
    val fraction: Float get() = when {
        bytesTotal > 0 -> (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f)
        filesTotal > 0 -> (filesDone.toFloat() / filesTotal).coerceIn(0f, 1f)
        else -> 0f
    }
}

data class TreeStats(val files: Int, val folders: Int, val bytes: Long)

data class OperationResult(val processed: Int, val skipped: Int, val failures: List<Pair<VfsPath, String>>)

/**
 * Copy / move / delete across any backends registered in [vfs].
 * Every loop checks for coroutine cancellation, so cancelling the calling job stops the operation.
 */
class FileOperations(private val vfs: Vfs) {

    suspend fun stats(paths: Collection<VfsPath>): TreeStats {
        var files = 0
        var folders = 0
        var bytes = 0L
        suspend fun walk(e: VfsEntry) {
            currentCoroutineContext().ensureActive()
            if (e.isDirectory) {
                folders++
                vfs.provider(e.path).list(e.path).forEach { walk(it) }
            } else {
                files++
                bytes += e.size
            }
        }
        for (p in paths) vfs.provider(p).stat(p)?.let { walk(it) }
        return TreeStats(files, folders, bytes)
    }

    suspend fun copy(
        sources: List<VfsPath>,
        targetDir: VfsPath,
        move: Boolean,
        resolver: ConflictResolver,
        onProgress: (OperationProgress) -> Unit = {},
    ): OperationResult {
        for (s in sources) {
            if (s.isAncestorOrSelfOf(targetDir)) throw VfsException("cannot copy “${s.name}” into itself")
        }
        val totals = stats(sources)
        var progress = OperationProgress(filesTotal = totals.files, bytesTotal = totals.bytes)
        onProgress(progress)
        var sticky: ConflictDecision? = null
        var processed = 0
        var skipped = 0
        val failures = mutableListOf<Pair<VfsPath, String>>()
        val dstProvider = vfs.provider(targetDir)

        suspend fun decide(src: VfsEntry, existing: VfsEntry): ConflictChoice {
            sticky?.let { return it.choice }
            val d = resolver.resolve(src, existing)
            if (d.applyToAll) sticky = d
            return d.choice
        }

        /** Returns true when the source was fully handled and may be removed for a move. */
        suspend fun transfer(src: VfsEntry, dstDir: VfsPath, dstName: String): Boolean {
            currentCoroutineContext().ensureActive()
            var target = dstDir.child(dstName)
            val existing = dstProvider.stat(target)
            val srcProvider = vfs.provider(src.path)

            if (existing != null) {
                // Merging a folder into an existing folder never needs a prompt.
                if (!(src.isDirectory && existing.isDirectory)) {
                    when (decide(src, existing)) {
                        ConflictChoice.SKIP -> {
                            skipped++
                            progress = progress.copy(
                                filesDone = progress.filesDone + (if (src.isDirectory) 0 else 1),
                                bytesDone = progress.bytesDone + src.size,
                            )
                            onProgress(progress)
                            return false
                        }
                        ConflictChoice.REPLACE -> dstProvider.delete(target, recursive = true)
                        ConflictChoice.KEEP_BOTH -> target = uniqueName(dstProvider, dstDir, dstName)
                    }
                }
            } else if (move && srcProvider === dstProvider && srcProvider.renameTo(src.path, target)) {
                // Fast path: same backend rename.
                val sub = if (src.isDirectory) stats(listOf(target)) else TreeStats(1, 0, src.size)
                progress = progress.copy(
                    currentName = src.name,
                    filesDone = progress.filesDone + sub.files,
                    bytesDone = progress.bytesDone + sub.bytes,
                )
                onProgress(progress)
                processed++
                return false // already gone from source
            }

            return try {
                if (src.isDirectory) {
                    if (dstProvider.stat(target) == null) dstProvider.createDirectory(target)
                    var all = true
                    for (child in srcProvider.list(src.path)) {
                        val ok = transfer(child, target, child.name)
                        if (!ok && srcProvider.stat(child.path) != null) all = false
                    }
                    processed++
                    all
                } else {
                    progress = progress.copy(currentName = src.name)
                    onProgress(progress)
                    val base = progress.bytesDone
                    srcProvider.openInput(src.path).use { input ->
                        dstProvider.openOutput(target).use { output ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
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
                    progress = progress.copy(filesDone = progress.filesDone + 1)
                    onProgress(progress)
                    processed++
                    true
                }
            } catch (e: VfsException) {
                failures += src.path to (e.message ?: "error")
                false
            } catch (e: java.io.IOException) {
                failures += src.path to (e.message ?: "I/O error")
                false
            }
        }

        for (s in sources) {
            val entry = vfs.provider(s).stat(s)
            if (entry == null) {
                failures += s to "not found"
                continue
            }
            val ok = transfer(entry, targetDir, entry.name)
            if (move && ok) {
                runCatching { vfs.provider(s).delete(s, recursive = true) }
                    .onFailure { failures += s to "copied but could not remove source: ${it.message}" }
            }
        }
        return OperationResult(processed, skipped, failures)
    }

    suspend fun delete(paths: List<VfsPath>, onProgress: (OperationProgress) -> Unit = {}): OperationResult {
        val failures = mutableListOf<Pair<VfsPath, String>>()
        var done = 0
        for (p in paths) {
            currentCoroutineContext().ensureActive()
            onProgress(OperationProgress(currentName = p.name, filesDone = done, filesTotal = paths.size))
            runCatching { vfs.provider(p).delete(p, recursive = true) }
                .onSuccess { done++ }
                .onFailure { failures += p to (it.message ?: "error") }
        }
        onProgress(OperationProgress(filesDone = done, filesTotal = paths.size))
        return OperationResult(done, 0, failures)
    }

    companion object {
        /** "a.txt" -> "a (1).txt", "a (2).txt"... first name not present in [dir]. */
        fun uniqueName(provider: VfsProvider, dir: VfsPath, name: String): VfsPath {
            val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            val stem = name.substring(0, dot)
            val ext = name.substring(dot)
            var i = 1
            while (true) {
                val candidate = dir.child("$stem ($i)$ext")
                if (provider.stat(candidate) == null) return candidate
                i++
            }
        }
    }
}

fun VfsPath.isAncestorOrSelfOf(other: VfsPath): Boolean =
    scheme == other.scheme && authority == other.authority &&
        (path == other.path || isRoot || other.path.startsWith("$path/"))
