package dev.strata.files.ui.search

import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath

/** Whether this path is [folder] itself or something inside it. */
private fun VfsPath.isAtOrUnder(folder: VfsPath): Boolean = generateSequence(this) { it.parent }.any { it == folder }

/**
 * The entries without those that lie inside another one of them: search can list a folder and its files side by
 * side, and copying, moving or deleting the folder already covers them.
 */
fun List<VfsEntry>.topmost(): List<VfsEntry> {
    val folders = filter { it.isDirectory }.mapTo(HashSet()) { it.path }
    if (folders.isEmpty()) return this
    return filter { e -> generateSequence(e.path.parent) { it.parent }.none { it in folders } }
}

/** The entries left once [gone] no longer exist, with everything that was inside them. */
fun List<VfsEntry>.without(gone: Set<VfsPath>): List<VfsEntry> =
    if (gone.isEmpty()) this else filter { e -> generateSequence(e.path) { it.parent }.none { it in gone } }

/** The entries after [from] was renamed to [to]: it and everything inside it get their new paths. */
fun List<VfsEntry>.renamed(from: VfsPath, to: VfsPath): List<VfsEntry> = map { e ->
    if (e.path.isAtOrUnder(from)) e.copy(path = to.copy(path = to.path + e.path.path.removePrefix(from.path))) else e
}

/** The folder all of these are in, or null when they come from different folders. */
fun List<VfsEntry>.commonFolder(): VfsPath? = map { it.path.parent }.distinct().singleOrNull()
