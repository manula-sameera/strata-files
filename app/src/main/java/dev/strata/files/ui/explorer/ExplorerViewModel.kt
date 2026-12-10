package dev.strata.files.ui.explorer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.strata.files.storage.StorageAccess
import dev.strata.files.vfs.SortOrder
import dev.strata.files.vfs.Transfers
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import dev.strata.files.vfs.sortedBy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Clipboard(val items: List<VfsPath>, val cut: Boolean)

data class ExplorerState(
    val dir: VfsPath,
    val entries: List<VfsEntry> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val sort: SortOrder = SortOrder(),
    val showHidden: Boolean = false,
    val selection: Set<VfsPath> = emptySet(),
    val clipboard: Clipboard? = null,
    val message: String? = null,
) {
    val visible: List<VfsEntry> get() = entries.filter { showHidden || !it.isHidden }.sortedBy(sort)
}

class ExplorerViewModel : ViewModel() {
    private val vfs = Vfs(listOf(LocalFileSystem()))
    private val home = VfsPath.local(StorageAccess.primaryStoragePath())

    private val _state = MutableStateFlow(ExplorerState(dir = home))
    val state: StateFlow<ExplorerState> = _state.asStateFlow()

    init { open(home) }

    fun open(dir: VfsPath) {
        _state.update { it.copy(dir = dir, loading = true, error = null, selection = emptySet()) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { vfs.list(dir) } }
            _state.update { s ->
                if (s.dir != dir) s // user already navigated elsewhere
                else result.fold(
                    onSuccess = { s.copy(entries = it, loading = false) },
                    onFailure = { s.copy(entries = emptyList(), loading = false, error = it.message) },
                )
            }
        }
    }

    fun refresh() = open(_state.value.dir)

    /** Returns false when already at the root, so the system can handle Back. */
    fun up(): Boolean {
        val s = _state.value
        if (s.selection.isNotEmpty()) { clearSelection(); return true }
        val parent = s.dir.parent ?: return false
        open(parent)
        return true
    }

    fun setSort(order: SortOrder) = _state.update { it.copy(sort = order) }
    fun toggleHidden() = _state.update { it.copy(showHidden = !it.showHidden) }

    fun toggleSelect(path: VfsPath) = _state.update {
        it.copy(selection = if (path in it.selection) it.selection - path else it.selection + path)
    }

    fun selectAll() = _state.update { s -> s.copy(selection = s.visible.map { it.path }.toSet()) }
    fun clearSelection() = _state.update { it.copy(selection = emptySet()) }
    fun consumeMessage() = _state.update { it.copy(message = null) }

    fun copySelection(cut: Boolean) = _state.update {
        it.copy(clipboard = Clipboard(it.selection.toList(), cut), selection = emptySet())
    }

    fun paste() {
        val s = _state.value
        val clip = s.clipboard ?: return
        runOp("Paste") {
            for (item in clip.items) {
                val provider = vfs.provider(item)
                if (clip.cut) provider.move(item, s.dir)
                else Transfers.copy(provider, item, vfs.provider(s.dir), s.dir)
            }
            if (clip.cut) _state.update { it.copy(clipboard = null) }
        }
    }

    fun createFolder(name: String) = runOp("New folder") {
        val dir = _state.value.dir
        vfs.provider(dir).createDirectory(dir.child(name))
    }

    fun createFile(name: String) = runOp("New file") {
        val dir = _state.value.dir
        vfs.provider(dir).createFile(dir.child(name))
    }

    fun rename(path: VfsPath, newName: String) = runOp("Rename") {
        vfs.provider(path).rename(path, newName)
    }

    fun deleteSelection() {
        val targets = _state.value.selection.toList()
        runOp("Delete") { targets.forEach { vfs.provider(it).delete(it) } }
    }

    private fun runOp(label: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { block() } }
            r.exceptionOrNull()?.let { e -> _state.update { it.copy(message = "$label failed: ${e.message}") } }
            _state.update { it.copy(selection = emptySet()) }
            refresh()
        }
    }
}
