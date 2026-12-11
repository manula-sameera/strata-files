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
import kotlinx.coroutines.flow.MutableStateFlow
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
)

/**
 * The last storage analysis, kept for the whole process so the screen can be left and reopened while a scan runs.
 * Scans run through [TaskManager], so they show in the Tasks sheet with progress and can be cancelled there.
 */
class StorageAnalysis(vfs: Vfs, private val tasks: TaskManager) {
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

    /** Drops deleted paths (and anything below them) from the report so the lists stay accurate without a rescan. */
    fun forget(entries: Collection<VfsEntry>) = _state.update { s ->
        val paths = entries.map { it.path }
        fun gone(p: VfsPath) = paths.any { it.isAncestorOrSelfOf(p) }
        val r = s.report ?: return@update s
        // Folders are the entries that are nodes in the tree; the rest are files with their own size.
        val folders = paths.filter { r.tree.find(it) != null }
        val files = entries.filter { it.path !in folders }.associate { it.path to it.size }
        s.copy(
            report = r.copy(
                tree = r.tree.without(folders, files),
                largestFiles = r.largestFiles.filterNot { gone(it.path) },
                junk = r.junk.filterNot { gone(it.entry.path) },
                newFiles = r.newFiles.filterNot { gone(it.path) },
            ),
            duplicates = s.duplicates?.map { g -> g.copy(files = g.files.filterNot { gone(it.path) }) }?.filter { it.files.size > 1 },
        )
    }
}
