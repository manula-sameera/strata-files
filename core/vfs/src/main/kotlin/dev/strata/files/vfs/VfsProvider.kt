package dev.strata.files.vfs

import java.io.InputStream
import java.io.OutputStream

data class VfsEntry(
    val path: VfsPath,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    val isHidden: Boolean = path.name.startsWith("."),
) {
    val name: String get() = path.name
    val extension: String get() = if (isDirectory) "" else name.substringAfterLast('.', "").lowercase()
}

open class VfsException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The folder is there, but the app isn't allowed to list it (such as `/` or `Android/data` on this phone). */
class FolderAccessException : VfsException("No permission to open this folder")

/**
 * One storage backend (local disk, root shell, SMB, FTP, SFTP, WebDAV, cloud...).
 * All calls block; callers run them on an IO dispatcher.
 */
interface VfsProvider {
    val scheme: String

    fun list(dir: VfsPath): List<VfsEntry>
    fun stat(path: VfsPath): VfsEntry?
    fun createDirectory(path: VfsPath)
    fun createFile(path: VfsPath)
    fun delete(path: VfsPath, recursive: Boolean = true)
    fun rename(from: VfsPath, newName: String): VfsPath
    fun openInput(path: VfsPath): InputStream

    /**
     * Opens [path] for reading from byte [offset], for streaming and seeking in media players.
     * Backends that can start a read at an offset override this; the default reads and drops the first bytes.
     */
    fun openInput(path: VfsPath, offset: Long): InputStream {
        val input = openInput(path)
        if (offset <= 0) return input
        try {
            Streams.skipFully(input, offset)
        } catch (e: Exception) {
            input.close()
            throw e
        }
        return input
    }
    fun openOutput(path: VfsPath, append: Boolean = false): OutputStream

    /**
     * Same-backend atomic move/rename to [to]. Returns false when the backend cannot do it
     * (different volume, unsupported); callers then fall back to copy + delete.
     */
    fun renameTo(from: VfsPath, to: VfsPath): Boolean = false

    /** Sets the modification time, e.g. to keep a copy's time; returns false when the backend can't. */
    fun setLastModified(path: VfsPath, millis: Long): Boolean = false
}

object Streams {
    /** Skips exactly [count] bytes (InputStream.skipNBytes needs Android 13+). */
    fun skipFully(input: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val n = input.skip(left)
            if (n > 0) {
                left -= n
            } else {
                // skip() may return 0 before the end; read one byte to tell the two apart.
                if (input.read() < 0) throw java.io.EOFException("file is shorter than expected")
                left--
            }
        }
    }
}

/** Routes each [VfsPath] to the provider registered for its scheme. */
class Vfs(providers: Iterable<VfsProvider>) {
    private val byScheme = providers.associateBy { it.scheme }

    fun provider(path: VfsPath): VfsProvider =
        byScheme[path.scheme] ?: throw VfsException("no provider for ${path.scheme}://")

    fun list(dir: VfsPath) = provider(dir).list(dir)
}
