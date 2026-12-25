package dev.strata.files.ui.main

import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath

enum class TabKind { HOME, FOLDER, RECENT, NETWORK, TOOLS, ANALYZER }

/**
 * One page of the tab pager. For ANALYZER [dir] is the scanned root; for the other non-folder kinds it is
 * the primary storage root.
 */
data class Tab(
    val id: Long,
    val kind: TabKind,
    val dir: VfsPath,
    val entries: List<VfsEntry> = emptyList(),
    val loading: Boolean = kind == TabKind.FOLDER,
    val error: String? = null,
    /** With [error]: the app may not list this folder, though root could. */
    val noAccess: Boolean = false,
)

/**
 * Focuses or adds a tab of [kind]. Every kind but FOLDER is single-instance; ANALYZER keeps its tab but
 * takes the new [dir]. Returns the new list and the id to make active.
 */
fun List<Tab>.focusOrAdd(kind: TabKind, newId: Long, dir: VfsPath): Pair<List<Tab>, Long> {
    if (kind == TabKind.FOLDER) return (this + Tab(newId, kind, dir)) to newId
    val existing = firstOrNull { it.kind == kind } ?: return (this + Tab(newId, kind, dir)) to newId
    if (kind != TabKind.ANALYZER) return this to existing.id
    return map { if (it.id == existing.id) it.copy(dir = dir) else it } to existing.id
}

/**
 * Opening [dir] from a tab that is not a folder: focus the FOLDER tab already showing [dir], else add one
 * with [newId]. Returns the new list and the id to make active.
 */
fun List<Tab>.focusFolderOrAdd(dir: VfsPath, newId: Long): Pair<List<Tab>, Long> {
    val existing = firstOrNull { it.kind == TabKind.FOLDER && it.dir == dir }
    return if (existing != null) this to existing.id else (this + Tab(newId, TabKind.FOLDER, dir)) to newId
}

/** The list without [id] and the id to show next, or null when it is the last tab. */
fun List<Tab>.closing(id: Long, activeId: Long): Pair<List<Tab>, Long>? {
    if (size <= 1) return null
    val idx = indexOfFirst { it.id == id }
    if (idx < 0) return null
    val rest = filterNot { it.id == id }
    val active = if (activeId == id) rest[(idx - 1).coerceAtLeast(0)].id else activeId
    return rest to active
}

/** Swiping between tabs is off while items are selected or a text field has focus. */
fun swipeAllowed(selectionEmpty: Boolean, textFieldFocused: Boolean): Boolean = selectionEmpty && !textFieldFocused

/** Home first, then one folder tab; the Home tab (id 0) is the nominal start. */
fun initialTabs(home: VfsPath): List<Tab> = listOf(Tab(0, TabKind.HOME, home), Tab(1, TabKind.FOLDER, home))
