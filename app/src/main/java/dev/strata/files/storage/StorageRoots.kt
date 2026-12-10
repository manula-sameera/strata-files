package dev.strata.files.storage

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import dev.strata.files.vfs.VfsPath
import java.io.File

enum class RootKind { INTERNAL, SD_CARD, USB, OTHER }

data class StorageRoot(
    val label: String,
    val path: VfsPath,
    val kind: RootKind,
    val totalBytes: Long,
    val freeBytes: Long,
)

/** Mounted storage volumes: internal shared storage, SD cards, USB OTG drives. */
object StorageRoots {
    fun list(context: Context): List<StorageRoot> {
        val sm = context.getSystemService(StorageManager::class.java)
        val roots = sm.storageVolumes.mapNotNull { v ->
            if (v.state != Environment.MEDIA_MOUNTED && v.state != Environment.MEDIA_MOUNTED_READ_ONLY) return@mapNotNull null
            val dir = volumeDir(v) ?: return@mapNotNull null
            val kind = when {
                v.isPrimary -> RootKind.INTERNAL
                v.isRemovable && dir.name.isNotEmpty() && looksLikeUsb(v, context) -> RootKind.USB
                v.isRemovable -> RootKind.SD_CARD
                else -> RootKind.OTHER
            }
            StorageRoot(
                label = v.getDescription(context),
                path = VfsPath.local(dir.absolutePath),
                kind = kind,
                totalBytes = dir.totalSpace,
                freeBytes = dir.usableSpace,
            )
        }
        return roots.ifEmpty {
            val d = Environment.getExternalStorageDirectory()
            listOf(StorageRoot("Internal storage", VfsPath.local(d.absolutePath), RootKind.INTERNAL, d.totalSpace, d.usableSpace))
        }
    }

    /** The volume that contains [path], or null for system paths like /system. */
    fun rootOf(context: Context, path: VfsPath): StorageRoot? =
        list(context).filter { it.path.path == path.path || path.path.startsWith(it.path.path + "/") }
            .maxByOrNull { it.path.path.length }

    private fun volumeDir(v: StorageVolume): File? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            v.directory
        } else {
            // API 26-29: getPath() exists but is hidden.
            runCatching { File(StorageVolume::class.java.getMethod("getPath").invoke(v) as String) }.getOrNull()
        }

    private fun looksLikeUsb(v: StorageVolume, context: Context): Boolean =
        v.getDescription(context).contains("usb", ignoreCase = true)

    /** Standard folders shown as shortcuts in the drawer. */
    fun standardFolders(): List<Pair<String, VfsPath>> = listOf(
        "Download" to Environment.DIRECTORY_DOWNLOADS,
        "DCIM" to Environment.DIRECTORY_DCIM,
        "Pictures" to Environment.DIRECTORY_PICTURES,
        "Music" to Environment.DIRECTORY_MUSIC,
        "Movies" to Environment.DIRECTORY_MOVIES,
        "Documents" to Environment.DIRECTORY_DOCUMENTS,
    ).map { (label, dir) -> label to VfsPath.local(Environment.getExternalStoragePublicDirectory(dir).absolutePath) }
}
