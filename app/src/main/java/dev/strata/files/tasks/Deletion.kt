package dev.strata.files.tasks

import dev.strata.files.AppContainer
import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.RecycleBin
import dev.strata.files.vfs.TrashItem
import dev.strata.files.vfs.VfsPath

/**
 * Deletes [targets] as a task. With [useTrash], items go to the recycle bin of their volume and the task can be
 * undone; that only works for local files, so anything else (network, root, archives) is deleted permanently.
 * Callers say so in their confirmation dialog. [onUndo] runs after an undo so screens can refresh.
 */
fun AppContainer.startDelete(targets: List<VfsPath>, useTrash: Boolean, onUndo: () -> Unit = {}): Long {
    val n = targets.size
    val plural = if (n == 1) "item" else "items"
    val trash = useTrash && targets.all { it.scheme == VfsPath.SCHEME_FILE }
    if (!trash) {
        return tasks.start(TaskKind.DELETE, "Deleting $n $plural") { ctx -> operations.delete(targets, ctx::progress).also { labels.removed(targets.filter { vfs.provider(it).let { p -> runCatching { p.stat(it) }.getOrNull() == null } }) } }
    }
    return tasks.start(TaskKind.TRASH, "Moving $n $plural to trash") { ctx ->
        val trashed = mutableListOf<Pair<RecycleBin, TrashItem>>()
        val failures = mutableListOf<Pair<VfsPath, String>>()
        targets.forEachIndexed { i, p ->
            ctx.progress(OperationProgress(p.name, i, n))
            val bin = recycleBinFor(p)
            // Never fall back to a permanent delete silently: report it so the user can choose.
            val item = runCatching { bin?.trash(p) }.getOrElse { failures += p to (it.message ?: "error"); null }
            when {
                item != null && bin != null -> trashed += bin to item
                failures.none { it.first == p } -> failures += p to "can't use the recycle bin here; use Delete permanently"
            }
        }
        if (trashed.isNotEmpty()) {
            ctx.setUndo {
                trashed.forEach { (bin, item) -> try { bin.restore(item) } catch (_: Exception) { } }
                onUndo()
            }
        }
        OperationResult(n - failures.size, 0, failures)
    }
}

/**
 * After a move of [items] into [target]: labels follow each item that left its old place and is now in [target]
 * under the same name (a "keep both" copy gets a new name and keeps none). Blocking; call from a task.
 */
fun AppContainer.followMoves(items: List<VfsPath>, target: VfsPath) {
    for (item in items) {
        val to = target.child(item.name)
        val gone = runCatching { vfs.provider(item).stat(item) == null }.getOrDefault(false)
        val there = runCatching { vfs.provider(to).stat(to) != null }.getOrDefault(false)
        if (gone && there) labels.moved(item, to)
    }
}
