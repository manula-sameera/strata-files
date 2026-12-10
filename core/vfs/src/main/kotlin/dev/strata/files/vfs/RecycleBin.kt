package dev.strata.files.vfs

import java.util.Properties
import java.util.UUID

data class TrashItem(
    val id: String,
    val originalPath: VfsPath,
    val deletedAt: Long,
    val isDirectory: Boolean,
    val size: Long,
) {
    val name: String get() = originalPath.name
}

/**
 * Trash stored on the same volume as the files it holds, so trashing is a rename, not a copy.
 *
 * Layout under [root]: `files/<id>` holds the item, `info/<id>.properties` its original path and time.
 */
class RecycleBin(private val provider: VfsProvider, val root: VfsPath, private val clock: () -> Long = System::currentTimeMillis) {
    private val filesDir = root.child("files")
    private val infoDir = root.child("info")

    private fun ensureDirs() {
        for (d in listOf(root, filesDir, infoDir)) if (provider.stat(d) == null) provider.createDirectory(d)
    }

    /** Moves [path] into the trash. Returns null when the backend cannot rename (caller should delete instead). */
    fun trash(path: VfsPath): TrashItem? {
        val entry = provider.stat(path) ?: throw VfsException("not found: $path")
        ensureDirs()
        val id = UUID.randomUUID().toString()
        val size = if (entry.isDirectory) 0L else entry.size
        if (!provider.renameTo(path, filesDir.child(id))) return null
        val item = TrashItem(id, path, clock(), entry.isDirectory, size)
        val props = Properties().apply {
            setProperty("path", path.toString())
            setProperty("deletedAt", item.deletedAt.toString())
            setProperty("dir", item.isDirectory.toString())
            setProperty("size", size.toString())
        }
        provider.openOutput(infoDir.child("$id.properties")).use { props.store(it, null) }
        return item
    }

    fun list(): List<TrashItem> {
        if (provider.stat(infoDir) == null) return emptyList()
        return provider.list(infoDir).mapNotNull { info ->
            val id = info.name.removeSuffix(".properties")
            runCatching {
                val p = Properties().apply { provider.openInput(info.path).use { load(it) } }
                TrashItem(
                    id = id,
                    originalPath = VfsPath.parse(p.getProperty("path")),
                    deletedAt = p.getProperty("deletedAt").toLong(),
                    isDirectory = p.getProperty("dir").toBoolean(),
                    size = p.getProperty("size").toLong(),
                )
            }.getOrNull()
        }.sortedByDescending { it.deletedAt }
    }

    /** Puts the item back. If the original name is taken, restores as "name (1)". Returns the restored path. */
    fun restore(item: TrashItem): VfsPath {
        val parent = item.originalPath.parent ?: throw VfsException("bad original path")
        if (provider.stat(parent) == null) provider.createDirectory(parent)
        val target = if (provider.stat(item.originalPath) == null) item.originalPath
        else FileOperations.uniqueName(provider, parent, item.name)
        if (!provider.renameTo(filesDir.child(item.id), target)) throw VfsException("cannot restore ${item.name}")
        provider.delete(infoDir.child("${item.id}.properties"), recursive = false)
        return target
    }

    fun purge(item: TrashItem) {
        provider.delete(filesDir.child(item.id), recursive = true)
        provider.delete(infoDir.child("${item.id}.properties"), recursive = false)
    }

    fun empty() {
        list().forEach { purge(it) }
    }

    /** Removes items older than [maxAgeMillis]. */
    fun purgeOlderThan(maxAgeMillis: Long) {
        val cutoff = clock() - maxAgeMillis
        list().filter { it.deletedAt < cutoff }.forEach { purge(it) }
    }
}
