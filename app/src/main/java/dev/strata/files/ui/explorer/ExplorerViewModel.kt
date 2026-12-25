package dev.strata.files.ui.explorer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.strata.files.app
import dev.strata.files.archive.ArchiveFileSystem
import dev.strata.files.archive.ArchiveFormat
import dev.strata.files.archive.Archives
import dev.strata.files.archive.PasswordRequiredException
import dev.strata.files.util.PathNames
import java.io.File
import dev.strata.files.data.AppSettings
import dev.strata.files.data.ViewMode
import dev.strata.files.data.FolderView
import dev.strata.files.storage.StorageAccess
import dev.strata.files.tasks.TaskKind
import dev.strata.files.tasks.startDelete
import dev.strata.files.tasks.followMoves
import dev.strata.files.tasks.startBatchRename
import dev.strata.files.rename.RenamePlan
import dev.strata.files.tasks.startDecrypt
import dev.strata.files.tasks.startEncrypt
import dev.strata.files.vfs.FolderAccessException
import dev.strata.files.vfs.ConflictResolver
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.SortOrder
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.PlaylistItem
import dev.strata.files.vfs.Playlists
import dev.strata.files.vfs.VfsException
import dev.strata.files.templates.OfficeTemplate
import dev.strata.files.ui.clipboard.Clip
import dev.strata.files.ui.clipboard.adding
import dev.strata.files.ui.clipboard.afterPaste
import dev.strata.files.ui.clipboard.pasteTarget
import dev.strata.files.ui.main.Tab
import dev.strata.files.ui.main.TabKind
import dev.strata.files.ui.main.closing
import dev.strata.files.ui.main.focusFolderOrAdd
import dev.strata.files.ui.main.focusOrAdd
import dev.strata.files.ui.main.initialTabs
import dev.strata.files.vfs.sortedBy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PasswordPrompt(val archive: File, val retry: () -> Unit)

data class ExplorerState(
    val tabs: List<Tab>,
    val activeId: Long,
    val settings: AppSettings = AppSettings(),
    val selection: Set<VfsPath> = emptySet(),
    val clips: List<Clip> = emptyList(),
    val message: String? = null,
    /** Archive waiting for a password, and what to do once it is given. */
    val passwordPrompt: PasswordPrompt? = null,
    /** The second pane on wide screens: a folder of its own, outside the tab list. Null when not shown. */
    val side: Tab? = null,
) {
    val tab: Tab get() = tabs.first { it.id == activeId }
    val visible: List<VfsEntry> get() = visibleOf(tab)

    fun visibleOf(tab: Tab): List<VfsEntry> {
        val hidden = settings.hiddenPaths.toSet()
        return tab.entries.filter { (settings.showHidden || !it.isHidden) && it.path.toString() !in hidden }.sortedBy(sort)
    }
    /** The current folder's own sort and layout, else the app-wide ones. */
    val sort: SortOrder get() = settings.sortFor(tab.dir.toString())
    val viewMode: ViewMode get() = settings.viewModeFor(tab.dir.toString())
    val hasOwnView: Boolean get() = tab.dir.toString() in settings.folderViews
    val selectedEntries: List<VfsEntry> get() = tab.entries.filter { it.path in selection }
    val isBookmarked: Boolean get() = tab.dir.toString() in settings.bookmarks
}

/** Id of the second pane's tab; real tabs count up from 0. */
const val SIDE_ID = -1L

class ExplorerViewModel(application: Application) : AndroidViewModel(application) {
    private val c = application.app
    private var nextTabId = 2L
    private var nextClipId = 1L

    /** Per-tab, per-folder scroll positions, so going back up returns to where you were. */
    val scrollMemory = ScrollMemory()
    private val home = VfsPath.local(StorageAccess.primaryStoragePath())

    private val _state = MutableStateFlow(ExplorerState(
        tabs = initialTabs(home),
        activeId = 0,
    ))
    val state: StateFlow<ExplorerState> = _state.asStateFlow()

    init {
        viewModelScope.launch { c.settings.settings.collect { s -> _state.update { it.copy(settings = s) } } }
        viewModelScope.launch { c.tasks.finished.collect { refreshAll() } }
        load(1, home)
    }

    // ---- navigation ----

    fun open(dir: VfsPath) {
        if (_state.value.tab.kind != TabKind.FOLDER) {
            // From Home, Recent, Network...: reuse the folder tab already showing [dir] instead of piling up tabs.
            var added: Long? = null
            _state.update { s ->
                val (tabs, active) = s.tabs.focusFolderOrAdd(dir, nextTabId)
                added = if (tabs.size > s.tabs.size) nextTabId else null
                s.copy(tabs = tabs, activeId = active, selection = emptySet())
            }
            // A tab already on [dir] is listed again: the file to reveal may be newer than its listing.
            if (added != null) nextTabId++
            load(_state.value.activeId, dir)
            rememberRecent(dir)
            return
        }
        val id = _state.value.activeId
        // The old folder's entries go: a list built on them would restore the new folder's scroll position against
        // the wrong items (and remember the clamped result). The spinner shows until the new listing arrives.
        _state.update { s ->
            s.copy(selection = emptySet(), tabs = s.tabs.map {
                if (it.id != id) it
                else if (it.dir == dir) it.copy(loading = true, error = null)
                else it.copy(dir = dir, entries = emptyList(), loading = true, error = null)
            })
        }
        load(id, dir)
        rememberRecent(dir)
    }

    /** A file whose folder is being opened by [reveal]: selected and scrolled to once the listing arrives. */
    private var pendingReveal: VfsPath? = null

    /** Opens the folder holding [file], with the file selected and scrolled into view ("Open file location"). */
    fun reveal(file: VfsPath) {
        val dir = file.parent ?: return
        pendingReveal = file
        open(dir)
        // A tab that already shows the folder draws its list at once, so the position has to be there before the reload.
        _state.value.tab.takeIf { it.dir == dir }?.let { scrollTo(file, it) }
        _state.update { it.copy(selection = setOf(file)) }
    }

    /** Remembers a scroll position for [tab] that shows [file], when its listing holds it. */
    private fun scrollTo(file: VfsPath, tab: Tab) {
        val index = _state.value.visibleOf(tab).indexOfFirst { it.path == file }
        // A couple of rows above it, so the file does not sit under the path bar.
        if (index >= 0) scrollMemory.put(tab.id, tab.dir, (index - 2).coerceAtLeast(0) to 0)
    }

    fun openInNewTab(dir: VfsPath) {
        val id = nextTabId++
        _state.update { it.copy(tabs = it.tabs + Tab(id, TabKind.FOLDER, dir), activeId = id, selection = emptySet()) }
        load(id, dir)
    }

    /** Focuses the single tab of [kind] (adding it if missing); FOLDER always adds a new tab. */
    fun openTab(kind: TabKind, dir: VfsPath = home) {
        if (kind == TabKind.FOLDER) { openInNewTab(dir); return }
        _state.update { s ->
            val (tabs, active) = s.tabs.focusOrAdd(kind, nextTabId, dir)
            if (tabs.size > s.tabs.size) nextTabId++
            s.copy(tabs = tabs, activeId = active, selection = emptySet())
        }
    }

    fun switchTab(id: Long) = _state.update { it.copy(activeId = id, selection = emptySet()) }

    fun closeTab(id: Long) {
        _state.update { s ->
            val (rest, active) = s.tabs.closing(id, s.activeId) ?: return@update s
            s.copy(tabs = rest, activeId = active, selection = emptySet())
        }
        if (_state.value.tabs.none { it.id == id }) scrollMemory.dropTab(id)
    }

    /**
     * Clears the selection or goes up one folder. Returns false when there is nothing to do here (a storage
     * volume root, or any non-folder tab), so a screen's own Back handling (or the system) takes over.
     */
    fun back(): Boolean {
        val s = _state.value
        if (s.selection.isNotEmpty()) { clearSelection(); return true }
        if (s.tab.kind != TabKind.FOLDER) return false
        // A storage volume is the top of its tab: above it are only system folders.
        if (PathNames.volumeKind(s.tab.dir) != null) return false
        val parent = PathNames.logicalParent(s.tab.dir) ?: return false
        open(parent)
        return true
    }

    /** Shows the Home tab; false when it is already showing (or gone), so the system handles Back. */
    fun backToHome(): Boolean {
        val s = _state.value
        val homeTab = s.tabs.firstOrNull { it.kind == TabKind.HOME } ?: return false
        if (homeTab.id == s.activeId) return false
        switchTab(homeTab.id)
        return true
    }

    fun refresh() = _state.value.tab.let { load(it.id, it.dir) }

    private fun refreshAll() {
        _state.value.tabs.forEach { load(it.id, it.dir) }
        _state.value.side?.let { loadSide(it.dir) }
    }

    // ---- second pane (wide screens) ----

    /** Set when the user closed the second pane, so it isn't opened again by itself. */
    var sidePaneDismissed = false
        private set

    fun showSidePane(dir: VfsPath = _state.value.tab.dir.takeIf { _state.value.tab.kind == TabKind.FOLDER } ?: home) {
        if (_state.value.side != null) return
        sidePaneDismissed = false
        _state.update { it.copy(side = Tab(SIDE_ID, TabKind.FOLDER, dir)) }
        loadSide(dir)
    }

    fun hideSidePane() {
        sidePaneDismissed = true
        _state.update { it.copy(side = null) }
    }

    fun openSide(dir: VfsPath) {
        _state.update { s -> s.copy(side = s.side?.let { if (it.dir == dir) it.copy(loading = true) else it.copy(dir = dir, entries = emptyList(), loading = true, error = null) }) }
        loadSide(dir)
    }

    /** Up one folder in the second pane; false at the top of a volume. */
    fun sideUp(): Boolean {
        val side = _state.value.side ?: return false
        if (PathNames.volumeKind(side.dir) != null) return false
        openSide(PathNames.logicalParent(side.dir) ?: return false)
        return true
    }

    /** Swaps the folders of the active tab and the second pane. */
    fun swapPanes() {
        val s = _state.value
        val side = s.side ?: return
        if (s.tab.kind != TabKind.FOLDER) return
        val here = s.tab.dir
        open(side.dir)
        openSide(here)
    }

    /** Copies or moves the selection into the second pane's folder, as a task with conflict prompts. */
    fun copySelectionToSide(cut: Boolean) {
        val s = _state.value
        val target = s.side?.dir ?: return
        val items = s.selection.toList()
        if (items.isEmpty()) return
        clearSelection()
        val n = items.size
        val title = "${if (cut) "Moving" else "Copying"} $n item${if (n == 1) "" else "s"} to ${target.name}"
        c.tasks.start(if (cut) TaskKind.MOVE else TaskKind.COPY, title) { ctx ->
            c.analysis.track(ctx.taskId, if (cut) c.analysis.statUnderRoot(items) else emptyList(), hide = false, into = target)
            c.operations.copy(items, target, cut, ctx.resolver, ctx::progress).also { if (cut) c.followMoves(items, target) }
        }
    }

    private fun loadSide(dir: VfsPath) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { c.vfs.list(dir) } }
            _state.update { s ->
                val side = s.side?.takeIf { it.dir == dir } ?: return@update s
                s.copy(side = result.fold(
                    onSuccess = { side.copy(entries = it, loading = false, error = null) },
                    onFailure = { e -> side.copy(entries = emptyList(), loading = false, error = if (e is PasswordRequiredException) "This archive is password protected" else e.message ?: "Cannot open folder", noAccess = e is FolderAccessException) },
                ))
            }
        }
    }

    private fun load(tabId: Long, dir: VfsPath) {
        if (tabId == SIDE_ID) { loadSide(dir); return }
        if (_state.value.tabs.firstOrNull { it.id == tabId }?.kind != TabKind.FOLDER) return
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { c.vfs.list(dir) } }
            pendingReveal?.takeIf { it.parent == dir }?.let { target ->
                pendingReveal = null
                val tab = _state.value.tabs.firstOrNull { it.id == tabId && it.dir == dir }
                val entries = result.getOrNull()
                if (tab != null && entries != null) scrollTo(target, tab.copy(entries = entries))
            }
            _state.update { s ->
                s.copy(
                    tabs = s.tabs.map { t ->
                        if (t.id != tabId || t.dir != dir) t
                        else result.fold(
                            onSuccess = { t.copy(entries = it, loading = false, error = null) },
                            onFailure = { e ->
                                val msg = when (e) {
                                    is PasswordRequiredException -> "This archive is password protected"
                                    else -> e.message ?: "Cannot open folder"
                                }
                                t.copy(entries = emptyList(), loading = false, error = msg, noAccess = e is FolderAccessException)
                            },
                        )
                    },
                    selection = s.selection.filterTo(mutableSetOf()) { p -> result.getOrNull()?.any { it.path == p } ?: false },
                    passwordPrompt = if (result.exceptionOrNull() is PasswordRequiredException && dir.scheme == ArchiveFileSystem.SCHEME) {
                        PasswordPrompt(ArchiveFileSystem.archiveFile(dir)) { load(tabId, dir) }
                    } else {
                        s.passwordPrompt
                    },
                )
            }
        }
    }

    private fun rememberRecent(dir: VfsPath) = viewModelScope.launch {
        c.settings.update { s -> s.copy(recentFolders = (listOf(dir.toString()) + s.recentFolders.filter { it != dir.toString() }).take(20)) }
    }

    // ---- settings shortcuts ----

    /** Changes the folder's own sort when it has one, else the app-wide sort. */
    fun setSort(order: SortOrder) = viewModelScope.launch {
        val dir = _state.value.tab.dir.toString()
        c.settings.update { s ->
            val own = s.folderViews[dir]
            if (own != null) s.copy(folderViews = s.folderViews - dir + (dir to own.copy(sort = order))) else s.copy(sort = order)
        }
    }

    /** Gives the current folder its own sort and layout (starting from the current ones), or drops them. */
    fun toggleOwnView() = viewModelScope.launch {
        val dir = _state.value.tab.dir.toString()
        c.settings.update { s ->
            if (dir in s.folderViews) s.copy(folderViews = s.folderViews - dir)
            else s.copy(folderViews = s.folderViews + (dir to FolderView(s.sort, s.viewMode)))
        }
    }
    /** Links a local folder to an installed app for its badge; a null [pkg] clears the link. */
    fun linkFolderToApp(folder: VfsPath, pkg: String?) = viewModelScope.launch {
        c.settings.setFolderApp(folder.path.trimEnd('/'), pkg)
    }
    fun toggleHidden() = viewModelScope.launch { c.settings.update { it.copy(showHidden = !it.showHidden) } }
    /** Sets the layout of the current folder when it has its own view, else the app-wide layout. */
    fun setViewMode(mode: ViewMode) = viewModelScope.launch {
        val dir = _state.value.tab.dir.toString()
        c.settings.update { s ->
            val own = s.folderViews[dir]
            if (own != null) s.copy(folderViews = s.folderViews - dir + (dir to own.copy(viewMode = mode))) else s.copy(viewMode = mode)
        }
    }

    fun toggleBookmark(dir: VfsPath = _state.value.tab.dir) = viewModelScope.launch {
        val key = dir.toString()
        c.settings.update { s -> s.copy(bookmarks = if (key in s.bookmarks) s.bookmarks - key else s.bookmarks + key) }
    }

    // ---- selection ----

    fun toggleSelect(path: VfsPath) = _state.update {
        it.copy(selection = if (path in it.selection) it.selection - path else it.selection + path)
    }

    fun selectAll() = _state.update { s -> s.copy(selection = s.visible.map { it.path }.toSet()) }
    fun invertSelection() = _state.update { s -> s.copy(selection = s.visible.map { it.path }.toSet() - s.selection) }
    fun clearSelection() = _state.update { it.copy(selection = emptySet()) }
    fun consumeMessage() = _state.update { it.copy(message = null) }
    fun toast(msg: String) = _state.update { it.copy(message = msg) }

    // ---- archives ----

    fun openArchive(file: VfsPath) = open(ArchiveFileSystem.rootOf(file))

    fun dismissPassword() = _state.update { it.copy(passwordPrompt = null) }

    fun submitPassword(password: CharArray) {
        val prompt = _state.value.passwordPrompt ?: return
        c.archives.setPassword(prompt.archive, password)
        _state.update { it.copy(passwordPrompt = null) }
        prompt.retry()
    }

    /**
     * Extracts a whole archive file, or the selected entries when browsing inside an archive.
     * [intoNewFolder] puts the result in a folder named after the archive.
     */
    fun extract(archiveEntry: VfsEntry?, intoNewFolder: Boolean) {
        val s = _state.value
        val inside = s.tab.dir.scheme == ArchiveFileSystem.SCHEME
        val archiveFile = when {
            inside -> ArchiveFileSystem.archiveFile(s.tab.dir)
            archiveEntry != null -> File(archiveEntry.path.path)
            else -> return
        }
        val only = if (inside) s.selection.map { it.path.removePrefix("/") }.toSet().ifEmpty { null } else null
        val baseDir = if (inside) ArchiveFileSystem.archivePath(s.tab.dir).parent!! else s.tab.dir
        val target = if (intoNewFolder) baseDir.child(ArchiveFormat.baseName(archiveFile.name)) else baseDir
        clearSelection()
        viewModelScope.launch {
            val needs = withContext(Dispatchers.IO) { Archives.needsPassword(archiveFile) }
            val pw = c.archives.passwordFor(archiveFile)
            if (needs && pw == null) {
                _state.update { it.copy(passwordPrompt = PasswordPrompt(archiveFile) { extractWith(archiveFile, target, only) }) }
            } else {
                extractWith(archiveFile, target, only)
            }
        }
    }

    private fun extractWith(archive: File, target: VfsPath, only: Set<String>?) {
        c.tasks.start(TaskKind.EXTRACT, "Extracting ${archive.name}") { ctx ->
            try {
                c.archiveOps.extract(archive, c.archives.passwordFor(archive), target, ctx.resolver, only, ctx::progress)
            } catch (e: PasswordRequiredException) {
                _state.update { it.copy(passwordPrompt = PasswordPrompt(archive) { extractWith(archive, target, only) }) }
                throw e
            }
        }
    }

    fun compress(name: String, format: ArchiveFormat, password: CharArray?) {
        val s = _state.value
        val sources = s.selection.toList().ifEmpty { return }
        if (s.tab.dir.scheme != VfsPath.SCHEME_FILE) { toast("Archives can only be created on local storage"); return }
        val fileName = if (name.lowercase().endsWith(".${format.extension}")) name else "$name.${format.extension}"
        val out = File(s.tab.dir.path, fileName)
        if (out.exists()) { toast("$fileName already exists"); return }
        clearSelection()
        c.tasks.start(TaskKind.COMPRESS, "Compressing to $fileName") { ctx ->
            c.archiveOps.compress(sources, out, format, password, onProgress = ctx::progress)
        }
    }

    /** Copies an entry out of an archive into the cache so another app can open it. */
    fun previewArchiveEntry(entry: VfsEntry, onReady: (VfsPath) -> Unit) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = cacheFolder("archive-preview")
                    val out = File(dir, entry.name)
                    c.vfs.provider(entry.path).openInput(entry.path).use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                    VfsPath.local(out.absolutePath)
                }
            }
            result.onSuccess(onReady).onFailure { e -> toast("Can't open: ${e.message}") }
        }
    }

    /**
     * A new folder under [name] in the cache for copies that viewers open. Each request gets its own, so names never
     * clash and an archive opened from inside another stays while its files are looked at. Ones older than 6 hours go.
     */
    private fun cacheFolder(name: String): File {
        val root = File(getApplication<Application>().cacheDir, name)
        root.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 6 * 3600_000L }?.forEach { it.deleteRecursively() }
        return File(root, System.nanoTime().toString()).apply { mkdirs() }
    }

    // ---- network files ----

    /**
     * Copies remote files into the cache (as a cancellable task with progress) so viewers and other apps
     * can open them. The copies are read-only snapshots: edits don't go back to the server.
     */
    fun fetchToCache(entries: List<VfsEntry>, onReady: (List<VfsPath>) -> Unit) {
        val files = entries.filterNot { it.isDirectory }
        if (files.isEmpty()) { toast("Folders can't be opened this way"); return }
        val title = if (files.size == 1) "Downloading ${files[0].name}" else "Downloading ${files.size} files"
        c.tasks.start(TaskKind.COPY, title) { ctx ->
            val target = cacheFolder("remote-open")
            // Search results can hold same-named files from different folders: the second one goes to its own subfolder.
            val seen = HashMap<String, Int>()
            val dirs = files.map { f ->
                val n = seen.merge(f.name.lowercase(), 1, Int::plus)!!
                if (n == 1) target else File(target, "$n").apply { mkdirs() }
            }
            val results = files.indices.groupBy { dirs[it] }.map { (dir, group) ->
                c.operations.copy(group.map { files[it].path }, VfsPath.local(dir.absolutePath), move = false, ConflictResolver.ALWAYS_REPLACE, ctx::progress)
            }
            val result = OperationResult(results.sumOf { it.processed }, results.sumOf { it.skipped }, results.flatMap { it.failures })
            if (result.failures.isEmpty()) {
                val local = files.indices.map { VfsPath.local(File(dirs[it], files[it].name).absolutePath) }
                withContext(Dispatchers.Main) { onReady(local) }
            }
            result
        }
    }

    // ---- operations ----

    fun copySelection(cut: Boolean) {
        val id = nextClipId++
        _state.update {
            if (it.selection.isEmpty()) it
            else it.copy(clips = it.clips.adding(Clip(id, it.selection.toList(), cut, it.tab.dir)), selection = emptySet())
        }
    }

    /** Puts [paths] (listed in [from]) on the clipboard as a cut clip, for screens that select outside the explorer. */
    fun cutPaths(paths: List<VfsPath>, from: VfsPath) = clipPaths(paths, from, cut = true)

    /** Puts [paths] on the clipboard, to copy or ([cut]) to move. */
    fun clipPaths(paths: List<VfsPath>, from: VfsPath, cut: Boolean) {
        if (paths.isEmpty()) return
        val id = nextClipId++
        _state.update { it.copy(clips = it.clips.adding(Clip(id, paths, cut, from))) }
    }

    fun removeClip(id: Long) = _state.update { it.copy(clips = it.clips.afterPaste(setOf(id))) }

    fun clearClips() = _state.update { it.copy(clips = emptyList()) }

    fun paste(clipId: Long) = pasteClips { it.id == clipId }

    fun pasteAll() = pasteClips { true }

    private fun pasteClips(which: (Clip) -> Boolean) {
        val s = _state.value
        val target = pasteTarget(s.tab) ?: return
        val chosen = s.clips.filter(which)
        for (clip in chosen) {
            val n = clip.items.size
            val title = "${if (clip.cut) "Moving" else "Copying"} $n item${if (n == 1) "" else "s"} to ${target.name}"
            c.tasks.start(if (clip.cut) TaskKind.MOVE else TaskKind.COPY, title) { ctx ->
                // The storage analysis drops what a move took out of the analysed folder and counts again the folder
                // the files went to, when that is inside it, once the task ends.
                c.analysis.track(ctx.taskId, if (clip.cut) c.analysis.statUnderRoot(clip.items) else emptyList(), hide = false, into = target)
                c.operations.copy(clip.items, target, clip.cut, ctx.resolver, ctx::progress).also { if (clip.cut) c.followMoves(clip.items, target) }
            }
        }
        val ids = chosen.map { it.id }.toSet()
        _state.update { it.copy(clips = it.clips.afterPaste(ids)) }
    }

    /** Trash when enabled and possible, otherwise permanent delete. */
    fun deleteSelection(permanent: Boolean) {
        val targets = _state.value.selection.toList()
        val entries = _state.value.selectedEntries
        clearSelection()
        delete(targets, entries, permanent)
    }

    /** Deletes [targets] ([entries] are their listed items) and returns the task's id. [onUndo] runs after an undo. */
    fun delete(targets: List<VfsPath>, entries: List<VfsEntry>, permanent: Boolean, onUndo: () -> Unit = {}): Long {
        // Network locations have no recycle bin: deleting there is always permanent (the dialog says so).
        val useTrash = !permanent && _state.value.settings.useTrash && targets.none { PathNames.needsLocalCopy(it) }
        val id = c.startDelete(targets, useTrash, onUndo = { refreshAll(); onUndo() })
        c.analysis.track(id, entries, hide = false)
        return id
    }

    /** Root explorer: remounts the partition holding the current folder (e.g. /system) read-write or read-only. */
    fun remount(writable: Boolean) {
        val dir = _state.value.tab.dir
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { c.rootFs.remount(dir, writable) } }
            toast(r.fold({ "$it mounted ${if (writable) "read-write" else "read-only"}" }, { it.message ?: "Remount failed" }))
            refresh()
        }
    }

    // ---- hidden list ----

    /** Adds the selection to the hidden list: it disappears from listings until unhidden in Tools › Hidden. */
    fun hideSelection() {
        val keys = _state.value.selection.map { it.toString() }
        clearSelection()
        viewModelScope.launch { c.settings.update { s -> s.copy(hiddenPaths = (s.hiddenPaths + keys).distinct()) } }
        toast("${keys.size} hidden · manage in Tools › Hidden")
    }

    // ---- encryption ----

    fun encryptSelection(password: CharArray, deleteOriginal: Boolean) {
        val files = _state.value.selectedEntries
        clearSelection()
        c.startEncrypt(files, password, deleteOriginal)
    }

    fun decryptSelection(password: CharArray) {
        val files = _state.value.selectedEntries
        clearSelection()
        c.startDecrypt(files, password)
    }

    fun createFolder(name: String) = quick("New folder") { val d = _state.value.tab.dir; c.vfs.provider(d).createDirectory(d.child(name)) }
    fun createFile(name: String) = quick("New file") { val d = _state.value.tab.dir; c.vfs.provider(d).createFile(d.child(name)) }
    /** A blank office file; the name's extension picks the format (.odt for OpenDocument), else [fallback]'s is added. */
    fun createDocument(name: String, fallback: OfficeTemplate) = quick("New document") {
        val template = OfficeTemplate.forName(name)
        val fileName = if (template != null) name else "$name.${fallback.extension}"
        val d = _state.value.tab.dir
        val target = d.child(fileName)
        val p = c.vfs.provider(d)
        if (p.stat(target) != null) throw VfsException("“$fileName” already exists")
        p.openOutput(target).use { it.write((template ?: fallback).bytes()) }
    }

    /** An M3U8 playlist of [songs] in the current folder, with relative paths so it keeps working when moved along. */
    fun createPlaylist(name: String, songs: List<VfsEntry>) = quick("New playlist") {
        val fileName = if (Playlists.isPlaylist(name)) name else "$name.m3u8"
        val d = _state.value.tab.dir
        val target = d.child(fileName)
        val p = c.vfs.provider(d)
        if (p.stat(target) != null) throw VfsException("“$fileName” already exists")
        val text = Playlists.writeM3u(songs.map { PlaylistItem(null, it.path, null) }, target)
        p.openOutput(target).use { it.write(text.toByteArray()) }
    }

    val vfs get() = c.vfs

    /** Renames the ready plans of a batch rename as an undoable task. */
    fun batchRename(plans: List<RenamePlan>) {
        clearSelection()
        c.startBatchRename(plans, onUndo = ::refreshAll)
    }

    fun rename(path: VfsPath, newName: String) = quick("Rename") { c.labels.moved(path, c.vfs.provider(path).rename(path, newName)) }

    /** Renames an item listed outside the explorer (search); [onDone] gets its new path or the error. */
    fun renameListed(path: VfsPath, newName: String, onDone: (Result<VfsPath>) -> Unit) {
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { c.vfs.provider(path).rename(path, newName).also { c.labels.moved(path, it) } } }
            refreshAll()
            onDone(r)
        }
    }

    private fun quick(label: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { block() } }
            r.exceptionOrNull()?.let { e -> _state.update { it.copy(message = "$label failed: ${e.message}") } }
            clearSelection()
            refresh()
        }
    }
}
