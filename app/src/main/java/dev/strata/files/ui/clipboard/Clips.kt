package dev.strata.files.ui.clipboard

import dev.strata.files.archive.ArchiveFileSystem
import dev.strata.files.ui.main.Tab
import dev.strata.files.ui.main.TabKind
import dev.strata.files.vfs.VfsPath

/** Items copied or cut together; [from] is the folder they came from. */
data class Clip(val id: Long, val items: List<VfsPath>, val cut: Boolean, val from: VfsPath)

/** Newest first; a clip with the same item set and mode replaces the older one. */
fun List<Clip>.adding(clip: Clip): List<Clip> =
    listOf(clip) + filterNot { it.cut == clip.cut && it.items.toSet() == clip.items.toSet() }

/** Pasted clips are gone, copy and cut alike. */
fun List<Clip>.afterPaste(ids: Set<Long>): List<Clip> = filterNot { it.id in ids }

val List<Clip>.itemCount: Int get() = sumOf { it.items.size }

/** Where a paste would land: the active tab's folder when it is writable, else null. */
fun pasteTarget(active: Tab): VfsPath? =
    if (active.kind == TabKind.FOLDER && active.dir.scheme != ArchiveFileSystem.SCHEME) active.dir else null
