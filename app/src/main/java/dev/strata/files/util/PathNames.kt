package dev.strata.files.util

import dev.strata.files.archive.ArchiveFileSystem
import dev.strata.files.vfs.VfsPath

/** User-facing names for paths whose raw form is not readable (archive roots). */
object PathNames {
    fun name(path: VfsPath): String = when {
        path.scheme == ArchiveFileSystem.SCHEME && path.isRoot -> ArchiveFileSystem.archiveFile(path).name
        path.isRoot && path.scheme == VfsPath.SCHEME_FILE -> "/"
        else -> path.name
    }

    /** Breadcrumb trail. Inside an archive it continues from the archive file's own folder trail. */
    fun lineage(path: VfsPath): List<VfsPath> =
        if (path.scheme == ArchiveFileSystem.SCHEME) {
            ArchiveFileSystem.archivePath(path).parent!!.lineage() + path.lineage()
        } else {
            path.lineage()
        }

    /** Parent for "back": leaving an archive root returns to the folder that holds the archive. */
    fun logicalParent(path: VfsPath): VfsPath? =
        if (path.scheme == ArchiveFileSystem.SCHEME && path.isRoot) ArchiveFileSystem.archivePath(path).parent else path.parent
}
