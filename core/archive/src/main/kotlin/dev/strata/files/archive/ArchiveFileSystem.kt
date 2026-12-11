package dev.strata.files.archive

import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.VfsProvider
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import dev.strata.files.vfs.bestEffort

/**
 * Read-only view of a local archive as a folder tree.
 *
 * Paths look like `archive://<url-encoded local archive path>/inner/dir`. Copying out of such a path
 * with the normal file operations extracts selected items.
 */
class ArchiveFileSystem : VfsProvider {
    override val scheme: String = SCHEME

    private data class Index(val stamp: Long, val reader: ArchiveReader, val entries: Map<String, ArchiveEntry>, val children: Map<String, List<ArchiveEntry>>)

    private val passwords = mutableMapOf<String, CharArray>()
    private val cache = object : LinkedHashMap<String, Index>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Index>): Boolean =
            (size > 3).also { if (it) bestEffort { eldest.value.reader.close() } }
    }

    fun setPassword(archive: File, password: CharArray) = synchronized(cache) {
        passwords[archive.absolutePath] = password
        cache.remove(archive.absolutePath)?.reader?.close()
    }

    fun passwordFor(archive: File): CharArray? = synchronized(cache) { passwords[archive.absolutePath] }

    private fun index(path: VfsPath): Index = synchronized(cache) {
        val file = archiveFile(path)
        val key = file.absolutePath
        val stamp = file.lastModified()
        cache[key]?.takeIf { it.stamp == stamp }?.let { return it }
        cache.remove(key)?.reader?.close()
        val reader = Archives.open(file, passwords[key])
        val entries = reader.entries()
        val byPath = entries.associateBy { it.path }
        val children = entries.groupBy { it.path.substringBeforeLast('/', "") }
        Index(stamp, reader, byPath, children).also { cache[key] = it }
    }

    private fun inner(path: VfsPath) = path.path.removePrefix("/")

    private fun ArchiveEntry.toVfs(base: VfsPath) = VfsEntry(base.copy(path = "/$path"), isDirectory, size, lastModified, name.startsWith("."))

    override fun list(dir: VfsPath): List<VfsEntry> {
        val idx = index(dir)
        return (idx.children[inner(dir)] ?: emptyList()).map { it.toVfs(dir) }
    }

    override fun stat(path: VfsPath): VfsEntry? {
        if (path.isRoot) {
            val f = archiveFile(path)
            return if (f.exists()) VfsEntry(path, true, 0, f.lastModified()) else null
        }
        return index(path).entries[inner(path)]?.toVfs(path)
    }

    override fun openInput(path: VfsPath): InputStream {
        val idx = index(path)
        val e = idx.entries[inner(path)] ?: throw VfsException("not found in archive: ${path.path}")
        return synchronized(cache) { idx.reader.open(e) }
    }

    private fun readOnly(): Nothing = throw VfsException("Archives are read-only. Extract first to change files.")
    override fun createDirectory(path: VfsPath) = readOnly()
    override fun createFile(path: VfsPath) = readOnly()
    override fun delete(path: VfsPath, recursive: Boolean) = readOnly()
    override fun rename(from: VfsPath, newName: String): VfsPath = readOnly()
    override fun openOutput(path: VfsPath, append: Boolean): OutputStream = readOnly()

    companion object {
        const val SCHEME = "archive"

        fun rootOf(archive: VfsPath): VfsPath {
            require(archive.scheme == VfsPath.SCHEME_FILE) { "only local archives can be browsed" }
            return VfsPath(SCHEME, URLEncoder.encode(archive.path, "UTF-8"), "/")
        }

        fun archiveFile(path: VfsPath): File = File(URLDecoder.decode(path.authority, "UTF-8"))

        /** The local path of the archive file itself, for breadcrumbs and "back" out of the archive. */
        fun archivePath(path: VfsPath): VfsPath = VfsPath.local(archiveFile(path).absolutePath)
    }
}
