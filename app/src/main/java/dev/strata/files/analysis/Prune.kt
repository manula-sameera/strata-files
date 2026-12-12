package dev.strata.files.analysis

import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.isAncestorOrSelfOf

/**
 * After a delete or move task ends (whatever its state), which of its [entries] to drop from the scan of [root]:
 * those under the root that no longer exist. [exists] answers true, false, or null when it could not tell; an entry
 * that may still be there is kept. An entry inside a folder that is gone too is left out: the folder covers it.
 */
fun goneAfterTask(entries: List<VfsEntry>, root: VfsPath?, exists: (VfsPath) -> Boolean?): List<VfsEntry> {
    if (root == null) return emptyList()
    val gone = entries.distinctBy { it.path }
        .filter { root.isAncestorOrSelfOf(it.path) && exists(it.path) == false }
    return gone.filter { e -> gone.none { it !== e && it.path != e.path && it.path.isAncestorOrSelfOf(e.path) } }
}
