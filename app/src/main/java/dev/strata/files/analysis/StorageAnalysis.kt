package dev.strata.files.analysis

import dev.strata.files.analyzer.DuplicateGroup
import dev.strata.files.analyzer.ScanOptions
import dev.strata.files.analyzer.ScanReport
import dev.strata.files.analyzer.StorageAnalyzer
import dev.strata.files.tasks.TaskKind
import dev.strata.files.tasks.TaskManager
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import dev.strata.files.analyzer.find
import dev.strata.files.analyzer.without
import dev.strata.files.vfs.isAncestorOrSelfOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class AnalysisState(
    val root: VfsPath? = null,
    /** Task running the scan, while it runs. */
    val taskId: Long? = null,
    val report: ScanReport? = null,
    /** Null until the hashing pass after the scan has finished. */
    val duplicates: List<DuplicateGroup>? = null,
    val error: String? = null,
    /** Entries of running delete tasks (and those they removed), hidden from the lists until the task settles. */
    val hidden: Set<VfsPath> = emptySet(),
)

/**
 * The last storage analysis, kept for the whole process so the screen can be left and reopened while a scan runs.
 * Scans run through [TaskManager], so they show in the Tasks sheet with progress and can be cancelled there.
 */
class StorageAnalysis(private val vfs: Vfs, private val tasks: TaskManager, private val scope: CoroutineScope) {
    private val analyzer = StorageAnalyzer(vfs)
    private val _state = MutableStateFlow(AnalysisState())
    val state: StateFlow<AnalysisState> = _state.asStateFlow()

    fun scan(root: VfsPath) {
        _state.value.taskId?.let { tasks.cancel(it) }
        // Set before starting: a small folder can finish before start() returns.
        _state.value = AnalysisState(root = root, taskId = PENDING)
        val id = tasks.start(TaskKind.OTHER, "Analysing ${PathNames.name(root)}") { ctx ->
            var last = 0L
            fun throttled(p: OperationProgress) {
                val now = System.nanoTime()
                if (now - last > 100_000_000L) { last = now; ctx.progress(p) }
            }
            try {
                val report = analyzer.scan(root, ScanOptions()) { p ->
                    throttled(OperationProgress(currentName = p.current.substringAfterLast('/'), filesDone = p.files, bytesDone = p.bytes))
                }
                _state.update { if (it.root == root) it.copy(report = report) else it }
                val dups = analyzer.findDuplicates(report.sameSizeGroups) { done, total ->
                    throttled(OperationProgress(currentName = "Comparing files", bytesDone = done, bytesTotal = total))
                }
                _state.update { if (it.root == root) it.copy(duplicates = dups, taskId = null) else it }
                OperationResult(report.totalFiles, 0, emptyList())
            } catch (e: Exception) {
                _state.update { if (it.root == root) it.copy(taskId = null, error = if (e is kotlin.coroutines.cancellation.CancellationException) "Scan cancelled" else e.message) else it }
                throw e
            }
        }
        _state.update { if (it.root == root && it.taskId == PENDING) it.copy(taskId = id) else it }
    }

    fun cancel() { _state.value.taskId?.let { tasks.cancel(it) } }

    private companion object { const val PENDING = -1L }

    /**
     * Follows a delete or move task over [entries]: they are hidden from the lists while it runs ([hide]), and when
     * it ends, in any state, those that no longer exist are dropped from the report. Runs in the app scope, so the
     * report is kept right even when the screen that started the task is gone.
     */
    fun track(taskId: Long, entries: List<VfsEntry>, hide: Boolean = true) {
        val root = _state.value.root ?: return
        val mine = entries.filter { root.isAncestorOrSelfOf(it.path) }
        if (mine.isEmpty()) return
        val paths = mine.map { it.path }.toSet()
        if (hide) _state.update { if (it.root == root) it.copy(hidden = it.hidden + paths) else it }
        scope.launch {
            // The list keeps a task's final state (a cleared task counts as ended too).
            tasks.tasks.first { list -> list.firstOrNull { it.id == taskId }?.active != true }
            val gone = withContext(Dispatchers.IO) {
                goneAfterTask(mine, root) { p -> runCatching { vfs.provider(p).stat(p) != null }.getOrNull() }
            }
            val gonePaths = gone.map { it.path }.toSet()
            _state.update { s ->
                if (s.root != root) return@update s
                // Paths that are really gone stay hidden: the open folder's listing may still hold them.
                prune(s, gone).copy(hidden = s.hidden - (paths - gonePaths))
            }
        }
    }

    /** Entries under the scan root among [paths], with their sizes, for [track]ing a task that moves them away. */
    suspend fun statUnderRoot(paths: List<VfsPath>): List<VfsEntry> {
        val root = _state.value.root ?: return emptyList()
        if (_state.value.report == null) return emptyList()
        return withContext(Dispatchers.IO) {
            paths.filter { root.isAncestorOrSelfOf(it) }.mapNotNull { p -> runCatching { vfs.provider(p).stat(p) }.getOrNull() }
        }
    }

    /** Drops deleted paths (and anything below them) from the report so the lists stay accurate without a rescan. */
    private fun prune(s: AnalysisState, entries: Collection<VfsEntry>): AnalysisState {
        if (entries.isEmpty()) return s
        val paths = entries.map { it.path }
        fun gone(p: VfsPath) = paths.any { it.isAncestorOrSelfOf(p) }
        val r = s.report ?: return s
        // Folders are the entries that are nodes in the tree; the rest are files with their own size.
        val folders = paths.filter { r.tree.find(it) != null }
        val files = entries.filter { it.path !in folders }.associate { it.path to it.size }
        val tree = r.tree.without(folders, files)
        return s.copy(
            report = r.copy(
                tree = tree,
                totalFiles = r.totalFiles - (r.tree.files - tree.files),
                totalBytes = r.totalBytes - (r.tree.bytes - tree.bytes),
                largestFiles = r.largestFiles.filterNot { gone(it.path) },
                junk = r.junk.filterNot { gone(it.entry.path) },
                newFiles = r.newFiles.filterNot { gone(it.path) },
            ),
            duplicates = s.duplicates?.map { g -> g.copy(files = g.files.filterNot { gone(it.path) }) }?.filter { it.files.size > 1 },
        )
    }
}
