package dev.strata.files.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.strata.files.vfs.SortKey
import dev.strata.files.vfs.SortOrder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class ViewMode { LIST, GRID }
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Sort and layout a folder keeps for itself, instead of the app-wide ones. */
data class FolderView(val sort: SortOrder, val viewMode: ViewMode)

data class AppSettings(
    val sort: SortOrder = SortOrder(),
    val showHidden: Boolean = false,
    val viewMode: ViewMode = ViewMode.LIST,
    val thumbnails: Boolean = true,
    val useTrash: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    /** Index into [dev.strata.files.ui.theme.AccentColors]. */
    val accent: Int = 0,
    /** Newline-separated VFS URIs, in user order. */
    val bookmarks: List<String> = emptyList(),
    val recentFolders: List<String> = emptyList(),
    /** Root explorer; off unless the user turns it on and `su` grants access. */
    val rootEnabled: Boolean = false,
    /** VFS URIs the user chose to hide from listings (Tools › Hidden). */
    val hiddenPaths: List<String> = emptyList(),
    /** Folders (VFS URIs) with their own sort and layout. */
    val folderViews: Map<String, FolderView> = emptyMap(),
    /** Folders (paths) the user linked to an installed app: path to package name. */
    val folderApps: Map<String, String> = emptyMap(),
    /** Remembered "always open with" per file type ([dev.strata.files.vfs.FileCategory] name → "builtin" or package/activity). */
    val openDefaults: Map<String, String> = emptyMap(),
) {
    fun sortFor(dir: String): SortOrder = folderViews[dir]?.sort ?: sort
    fun viewModeFor(dir: String): ViewMode = folderViews[dir]?.viewMode ?: viewMode

    companion object {
        /** Folders remembered at most; the oldest settings go first. */
        const val MAX_FOLDER_VIEWS = 300
    }
}

private val Context.store by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {
    private object K {
        val sortKey = stringPreferencesKey("sort_key")
        val sortDesc = booleanPreferencesKey("sort_desc")
        val foldersFirst = booleanPreferencesKey("folders_first")
        val showHidden = booleanPreferencesKey("show_hidden")
        val viewMode = stringPreferencesKey("view_mode")
        val thumbnails = booleanPreferencesKey("thumbnails")
        val useTrash = booleanPreferencesKey("use_trash")
        val themeMode = stringPreferencesKey("theme_mode")
        val dynamicColor = booleanPreferencesKey("dynamic_color")
        val accent = intPreferencesKey("accent")
        val bookmarks = stringPreferencesKey("bookmarks")
        val recent = stringPreferencesKey("recent")
        val rootEnabled = booleanPreferencesKey("root_enabled")
        val hiddenPaths = stringPreferencesKey("hidden_paths")
        val folderViews = stringPreferencesKey("folder_views")
        val folderApps = stringPreferencesKey("folder_apps")
        val openDefaults = stringPreferencesKey("open_defaults")
    }

    val settings: Flow<AppSettings> = context.store.data.map { it.toSettings() }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.store.edit { prefs ->
            val next = transform(prefs.toSettings())
            prefs[K.sortKey] = next.sort.key.name
            prefs[K.sortDesc] = next.sort.descending
            prefs[K.foldersFirst] = next.sort.foldersFirst
            prefs[K.showHidden] = next.showHidden
            prefs[K.viewMode] = next.viewMode.name
            prefs[K.thumbnails] = next.thumbnails
            prefs[K.useTrash] = next.useTrash
            prefs[K.themeMode] = next.themeMode.name
            prefs[K.dynamicColor] = next.dynamicColor
            prefs[K.accent] = next.accent
            prefs[K.bookmarks] = next.bookmarks.joinToString("\n")
            prefs[K.recent] = next.recentFolders.joinToString("\n")
            prefs[K.rootEnabled] = next.rootEnabled
            prefs[K.hiddenPaths] = next.hiddenPaths.joinToString("\n")
            // One folder per line: uri, sort key, descending, folders first, view mode (tab-separated).
            prefs[K.folderViews] = next.folderViews.entries.toList().takeLast(AppSettings.MAX_FOLDER_VIEWS).joinToString("\n") { (dir, v) ->
                listOf(dir, v.sort.key.name, v.sort.descending, v.sort.foldersFirst, v.viewMode.name).joinToString("\t")
            }
            // One folder per line: path, package name (tab-separated).
            prefs[K.folderApps] = next.folderApps.entries.toList().takeLast(AppSettings.MAX_FOLDER_VIEWS).joinToString("\n") { (dir, pkg) -> "$dir\t$pkg" }
            // One file kind per line: kind, target (tab-separated).
            prefs[K.openDefaults] = next.openDefaults.entries.joinToString("\n") { (kind, target) -> "$kind\t$target" }
        }
    }

    /** Remembers (or with null forgets) the app a file type opens with; [kind] is a FileCategory name. */
    suspend fun setOpenDefault(kind: String, target: String?) = update { s ->
        s.copy(openDefaults = if (target == null) s.openDefaults - kind else s.openDefaults + (kind to target))
    }

    /** Links [dir] to an installed app, or clears the link when [pkg] is null. */
    suspend fun setFolderApp(dir: String, pkg: String?) = update { s ->
        s.copy(folderApps = if (pkg == null) s.folderApps - dir else s.folderApps - dir + (dir to pkg))
    }

    private fun Preferences.toSettings() = AppSettings(
        sort = SortOrder(
            key = this[K.sortKey]?.let { runCatching { SortKey.valueOf(it) }.getOrNull() } ?: SortKey.NAME,
            descending = this[K.sortDesc] ?: false,
            foldersFirst = this[K.foldersFirst] ?: true,
        ),
        showHidden = this[K.showHidden] ?: false,
        viewMode = this[K.viewMode]?.let { runCatching { ViewMode.valueOf(it) }.getOrNull() } ?: ViewMode.LIST,
        thumbnails = this[K.thumbnails] ?: true,
        useTrash = this[K.useTrash] ?: true,
        themeMode = this[K.themeMode]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.SYSTEM,
        dynamicColor = this[K.dynamicColor] ?: true,
        accent = this[K.accent] ?: 0,
        bookmarks = this[K.bookmarks].splitLines(),
        recentFolders = this[K.recent].splitLines(),
        rootEnabled = this[K.rootEnabled] ?: false,
        hiddenPaths = this[K.hiddenPaths].splitLines(),
        folderViews = this[K.folderViews].splitLines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 5) return@mapNotNull null
            val key = runCatching { SortKey.valueOf(f[1]) }.getOrNull() ?: return@mapNotNull null
            val mode = runCatching { ViewMode.valueOf(f[4]) }.getOrNull() ?: return@mapNotNull null
            f[0] to FolderView(SortOrder(key, f[2].toBoolean(), f[3].toBoolean()), mode)
        }.toMap(LinkedHashMap()),
        folderApps = this[K.folderApps].splitLines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 2 || f[0].isEmpty() || f[1].isEmpty()) null else f[0] to f[1]
        }.toMap(LinkedHashMap()),
        openDefaults = this[K.openDefaults].splitLines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 2 || f[0].isEmpty() || f[1].isEmpty()) null else f[0] to f[1]
        }.toMap(),
    )

    private fun String?.splitLines() = this?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
}
