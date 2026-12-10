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

class VfsException(message: String, cause: Throwable? = null) : Exception(message, cause)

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
    fun openOutput(path: VfsPath, append: Boolean = false): OutputStream

    /** Same-backend move. Default is copy then delete; backends override with a native rename. */
    fun move(from: VfsPath, toDir: VfsPath): VfsPath {
        val target = toDir.child(from.name)
        Transfers.copy(this, from, this, toDir)
        delete(from, recursive = true)
        return target
    }
}

/** Routes each [VfsPath] to the provider registered for its scheme. */
class Vfs(providers: Iterable<VfsProvider>) {
    private val byScheme = providers.associateBy { it.scheme }

    fun provider(path: VfsPath): VfsProvider =
        byScheme[path.scheme] ?: throw VfsException("no provider for ${path.scheme}://")

    fun list(dir: VfsPath) = provider(dir).list(dir)
}
