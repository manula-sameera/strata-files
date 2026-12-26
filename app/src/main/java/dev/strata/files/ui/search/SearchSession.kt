package dev.strata.files.ui.search

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.strata.files.AppContainer
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.SearchQuery
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One open search: its query, results, selection and scroll position. It outlives [SearchScreen], so a file opened
 * from the results can cover the screen and Back finds them as they were; a search still running goes on meanwhile.
 * Used from the main thread. [close] ends it.
 */
class SearchSession(
    val root: VfsPath,
    initialCategories: Set<FileCategory>,
    private val c: AppContainer,
    parent: CoroutineScope,
) {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private var job: Job? = null

    var text by mutableStateOf("")
        private set
    var categories by mutableStateOf(initialCategories)
        private set
    var minSize by mutableStateOf<Long?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    val results = mutableStateListOf<VfsEntry>()
    var selected by mutableStateOf(emptySet<VfsPath>())
    val listState = LazyListState()

    /** The keyboard opens with a new search, not when coming back to one. */
    var focusRequested = false

    /** Counts searches, so items of an earlier one are not put back into the results of the next. */
    private var searchNo = 0

    /** Deletes started here, by task id: their items are checked again when the task ends. */
    private val deletes = mutableMapOf<Long, suspend () -> Unit>()

    init {
        scope.launch { c.tasks.finished.collect { task -> deletes.remove(task.id)?.invoke() } }
        search()
    }

    fun close() = scope.cancel()

    fun changeText(value: String) { if (value != text) { text = value; search() } }
    fun toggleCategory(value: FileCategory) { categories = if (value in categories) categories - value else categories + value; search() }
    fun toggleMinSize(value: Long) { minSize = if (minSize == value) null else value; search() }

    private fun search() {
        job?.cancel()
        val no = ++searchNo
        results.clear()
        selected = emptySet()
        running = false
        listState.requestScrollToItem(0)
        if (text.isBlank() && categories.isEmpty() && minSize == null) return
        job = scope.launch {
            delay(250) // debounce typing
            running = true
            try {
                // Items on the Hidden list (Tools › Hidden), and everything inside a hidden folder, stay out of results.
                val hidden = c.settings.settings.first().hiddenPaths.toSet()
                c.search.search(root, SearchQuery(text = text.trim(), categories = categories, minSize = minSize))
                    .filter { e -> hidden.isEmpty() || generateSequence(e.path) { it.parent }.none { it.toString() in hidden } }
                    .flowOn(Dispatchers.IO)
                    .collect { if (results.size < 2000) results.add(it) }
            } finally {
                if (no == searchNo) running = false
            }
        }
    }

    fun toggle(p: VfsPath) { selected = if (p in selected) selected - p else selected + p }
    fun selectAll() { selected = results.mapTo(HashSet()) { it.path } }
    fun invertSelection() { selected = results.mapTo(HashSet()) { it.path } - selected }
    fun clearSelection() { selected = emptySet() }

    fun renamed(from: VfsPath, to: VfsPath) = show(results.toList().renamed(from, to))

    /**
     * Follows a delete of [items]. [start] starts it with an action to run after an undo, and returns the task's id.
     * The results change once the task ends, by what is really gone.
     */
    fun delete(items: List<VfsEntry>, start: (onUndo: () -> Unit) -> Long) {
        clearSelection()
        val covered = results.filter { r -> items.any { i -> generateSequence(r.path) { it.parent }.any { it == i.path } } }
        val from = searchNo
        val id = start { scope.launch { recheck(covered, from) } }
        deletes[id] = { recheck(covered, from) }
    }

    /** Drops the [items] (found by search [from]) that are gone from the results and puts back those an undo restored. */
    private suspend fun recheck(items: List<VfsEntry>, from: Int) {
        val gone = withContext(Dispatchers.IO) {
            // An item that can't be checked (server out of reach) counts as still there.
            items.filter { e -> runCatching { c.vfs.provider(e.path).stat(e.path) == null }.getOrDefault(false) }
        }.mapTo(HashSet()) { it.path }
        val listed = results.mapTo(HashSet()) { it.path }
        val restored = if (from == searchNo) items.filter { it.path !in gone && it.path !in listed } else emptyList()
        show(results.toList().without(gone) + restored)
        selected = selected - gone
    }

    private fun show(entries: List<VfsEntry>) { results.clear(); results.addAll(entries) }
}
