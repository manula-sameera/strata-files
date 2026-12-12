package dev.strata.files.tasks

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import dev.strata.files.vfs.ConflictDecision
import dev.strata.files.vfs.ConflictResolver
import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.VfsEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException

enum class TaskKind { COPY, MOVE, DELETE, TRASH, EXTRACT, COMPRESS, OTHER }
enum class TaskState { RUNNING, DONE, FAILED, CANCELLED }

data class TaskInfo(
    val id: Long,
    val kind: TaskKind,
    val title: String,
    val state: TaskState = TaskState.RUNNING,
    val progress: OperationProgress = OperationProgress(),
    val startedAt: Long = System.currentTimeMillis(),
    val summary: String? = null,
    /** Set when the task can be undone, e.g. a trash operation. */
    val undo: (() -> Unit)? = null,
) {
    val active: Boolean get() = state == TaskState.RUNNING
}

/** A conflict waiting for the user, attached to the task that raised it. */
class PendingConflict(
    val taskId: Long,
    val source: VfsEntry,
    val existing: VfsEntry,
    internal val answer: CompletableDeferred<ConflictDecision>,
)

class TaskContext internal constructor(
    val taskId: Long,
    private val manager: TaskManager,
) {
    fun progress(p: OperationProgress) = manager.updateProgress(taskId, p)

    /** Resolver that shows the conflict card in the Tasks sheet and suspends until the user picks. */
    val resolver: ConflictResolver = ConflictResolver { source, existing -> manager.askConflict(taskId, source, existing) }

    fun setUndo(undo: () -> Unit) = manager.update(taskId) { it.copy(undo = undo) }
}

/**
 * Runs file operations outside any screen's lifetime and keeps a foreground service alive while
 * at least one task runs, so long copies survive leaving the app.
 */
class TaskManager(private val context: Context, private val scope: CoroutineScope) {
    private val ids = AtomicLong(0)
    private val jobs = mutableMapOf<Long, Job>()
    private val conflictLock = Mutex()

    private val _tasks = MutableStateFlow<List<TaskInfo>>(emptyList())
    val tasks: StateFlow<List<TaskInfo>> = _tasks.asStateFlow()

    private val _conflict = MutableStateFlow<PendingConflict?>(null)
    val conflict: StateFlow<PendingConflict?> = _conflict.asStateFlow()

    private val _finished = MutableSharedFlow<TaskInfo>(extraBufferCapacity = 16)
    /** Emits each task once it ends, so screens can refresh. */
    val finished: SharedFlow<TaskInfo> = _finished.asSharedFlow()

    fun start(kind: TaskKind, title: String, block: suspend (TaskContext) -> OperationResult): Long {
        val id = ids.incrementAndGet()
        _tasks.update { it + TaskInfo(id, kind, title) }
        ContextCompat.startForegroundService(context, Intent(context, TaskService::class.java))
        val job = scope.launch(Dispatchers.IO) {
            val end = try {
                val r = block(TaskContext(id, this@TaskManager))
                val state = if (r.failures.isEmpty()) TaskState.DONE else TaskState.FAILED
                val summary = buildString {
                    append("${r.processed} done")
                    if (r.skipped > 0) append(", ${r.skipped} skipped")
                    if (r.failures.isNotEmpty()) append(", ${r.failures.size} failed: ${r.failures.first().second}")
                }
                state to summary
            } catch (e: CancellationException) {
                TaskState.CANCELLED to "Cancelled"
            } catch (e: Exception) {
                TaskState.FAILED to (e.message ?: e.javaClass.simpleName)
            }
            update(id) { it.copy(state = end.first, summary = end.second) }
            progressGate.forget(id)
            _conflict.update { if (it?.taskId == id) null else it }
            synchronized(jobs) { jobs.remove(id) }
            _tasks.value.firstOrNull { it.id == id }?.let { _finished.tryEmit(it) }
        }
        synchronized(jobs) { jobs[id] = job }
        return id
    }

    fun cancel(id: Long) {
        synchronized(jobs) { jobs[id] }?.cancel()
        _conflict.value?.takeIf { it.taskId == id }?.answer?.cancel()
    }

    fun answerConflict(decision: ConflictDecision) {
        _conflict.value?.answer?.complete(decision)
    }

    /** Drops finished tasks from the list. */
    fun clearFinished() = _tasks.update { list -> list.filter { it.active } }

    private val progressGate = ProgressGate(PROGRESS_INTERVAL_MS)

    /** At most ~10 updates a second per task: copies call this per buffer, which would flood the UI and notification. */
    internal fun updateProgress(id: Long, p: OperationProgress) {
        if (progressGate.shouldEmit(id, p, android.os.SystemClock.elapsedRealtime())) update(id) { it.copy(progress = p) }
    }

    internal fun update(id: Long, f: (TaskInfo) -> TaskInfo) =
        _tasks.update { list -> list.map { if (it.id == id) f(it) else it } }

    internal suspend fun askConflict(taskId: Long, source: VfsEntry, existing: VfsEntry): ConflictDecision =
        conflictLock.withLock {
            val pending = PendingConflict(taskId, source, existing, CompletableDeferred())
            _conflict.value = pending
            try {
                pending.answer.await()
            } finally {
                _conflict.update { if (it === pending) null else it }
            }
        }
}

private const val PROGRESS_INTERVAL_MS = 100L

/** Lets a task's progress through at most once per [intervalMs], and always when it reaches the end. */
class ProgressGate(private val intervalMs: Long) {
    private val last = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    fun shouldEmit(id: Long, p: OperationProgress, nowMs: Long): Boolean {
        val complete = (p.bytesTotal > 0 && p.bytesDone >= p.bytesTotal) || (p.bytesTotal == 0L && p.filesTotal > 0 && p.filesDone >= p.filesTotal)
        val prev = last[id]
        if (!complete && prev != null && nowMs - prev < intervalMs) return false
        last[id] = nowMs
        return true
    }

    /** Drops a finished task's entry. */
    fun forget(id: Long) { last.remove(id) }
}
