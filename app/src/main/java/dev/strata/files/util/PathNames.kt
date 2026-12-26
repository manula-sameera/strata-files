package dev.strata.files.util

import android.content.Context
import dev.strata.files.archive.ArchiveFileSystem
import dev.strata.files.net.Protocol
import dev.strata.files.net.cloud.CloudFileSystem
import dev.strata.files.root.RootFileSystem
import dev.strata.files.storage.RootKind
import dev.strata.files.storage.StorageRoots
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.isAncestorOrSelfOf

/** User-facing names for paths whose raw form is not readable (volume roots, archive roots). */
object PathNames {
    private const val VAULT_SCHEME = dev.strata.files.vault.VaultFileSystem.SCHEME

    /** Volume root path -> label ("Internal storage", "SD card"). Refreshed by [refresh]. */
    @Volatile private var volumes: Map<VfsPath, String> = emptyMap()
    @Volatile private var volumeKinds: Map<VfsPath, RootKind> = emptyMap()

    fun refresh(context: Context) {
        val roots = StorageRoots.list(context)
        volumes = roots.associate { it.path to it.label }
        volumeKinds = roots.associate { it.path to it.kind }
    }

    /** Root of the known storage volume holding [path] (from the cached volume list: no system call), or null. */
    fun volumeRootOf(path: VfsPath): VfsPath? =
        volumes.keys.filter { it.isAncestorOrSelfOf(path) }.maxByOrNull { it.path.length }

    /** The kind of storage volume whose root is exactly [path], or null when it is not a volume root. */
    fun volumeKind(path: VfsPath): RootKind? = volumeKinds[path]

    /** Display name of a saved network location by id; set by the application. */
    @Volatile var locationName: (String) -> String? = { null }

    /** Display name of a connected cloud account by id; set by the application. */
    @Volatile var cloudName: (String) -> String? = { null }
    @Volatile var vaultName: (String) -> String? = { null }

    fun isRemote(path: VfsPath): Boolean = Protocol.ofScheme(path.scheme) != null || path.scheme == CloudFileSystem.SCHEME

    /** Network and root files can't be handed to viewers or other apps directly: they go through a cache copy. */
    fun needsLocalCopy(path: VfsPath): Boolean = isRemote(path) || path.scheme == RootFileSystem.SCHEME || path.scheme == VAULT_SCHEME

    fun name(path: VfsPath): String = when {
        path.scheme == ArchiveFileSystem.SCHEME && path.isRoot -> ArchiveFileSystem.archiveFile(path).name
        path.isRoot && path.scheme == CloudFileSystem.SCHEME -> cloudName(path.authority) ?: "Cloud drive"
        path.isRoot && path.scheme == VAULT_SCHEME -> vaultName(path.authority) ?: "Vault"
        path.isRoot && isRemote(path) -> locationName(path.authority) ?: "Network location"
        path in volumes -> volumes.getValue(path)
        path.isRoot && path.scheme == VfsPath.SCHEME_FILE -> "/"
        path.isRoot && path.scheme == RootFileSystem.SCHEME -> "Root"
        else -> path.name
    }

    /**
     * Breadcrumb trail. Starts at the storage volume ("Internal storage" rather than / storage / emulated / 0);
     * inside an archive it continues from the archive file's own folder trail.
     */
    fun lineage(path: VfsPath): List<VfsPath> {
        val full = if (path.scheme == ArchiveFileSystem.SCHEME) {
            lineage(ArchiveFileSystem.archivePath(path).parent!!) + path.lineage()
        } else {
            path.lineage()
        }
        val volumeIndex = full.indexOfLast { it in volumes }
        return if (volumeIndex > 0) full.drop(volumeIndex) else full
    }

    /** Parent for "back": leaving an archive root returns to the folder that holds the archive. */
    fun logicalParent(path: VfsPath): VfsPath? =
        if (path.scheme == ArchiveFileSystem.SCHEME && path.isRoot) ArchiveFileSystem.archivePath(path).parent else path.parent

    /** Parent for pickers, or null at the top: above a storage volume are only system folders apps can't read. */
    fun parentInVolume(path: VfsPath): VfsPath? = if (volumeKind(path) != null) null else logicalParent(path)
}
