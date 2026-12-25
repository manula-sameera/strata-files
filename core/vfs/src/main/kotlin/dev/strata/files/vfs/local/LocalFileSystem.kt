package dev.strata.files.vfs.local

import dev.strata.files.vfs.FolderAccessException
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.VfsProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Direct java.io access. Needs All-files access (Android 11+) or legacy storage permission. */
class LocalFileSystem : VfsProvider {
    override val scheme: String = VfsPath.SCHEME_FILE

    private fun file(path: VfsPath): File {
        require(path.scheme == scheme) { "not a local path: $path" }
        return File(path.path)
    }

    private fun File.toEntry(path: VfsPath) = VfsEntry(
        path = path,
        isDirectory = isDirectory,
        size = if (isDirectory) 0L else length(),
        lastModified = lastModified(),
        isHidden = name.startsWith(".") || isHidden,
    )

    override fun list(dir: VfsPath): List<VfsEntry> {
        val f = file(dir)
        if (!f.isDirectory) throw VfsException("not a folder: $dir")
        val children = f.listFiles() ?: throw FolderAccessException()
        return children.map { it.toEntry(dir.child(it.name)) }
    }

    override fun stat(path: VfsPath): VfsEntry? = file(path).takeIf { it.exists() }?.toEntry(path)

    override fun createDirectory(path: VfsPath) {
        val f = file(path)
        if (f.exists()) throw VfsException("already exists: ${path.name}")
        if (!f.mkdirs()) throw VfsException("cannot create folder: $path")
    }

    override fun createFile(path: VfsPath) {
        if (!file(path).createNewFile()) throw VfsException("already exists: ${path.name}")
    }

    override fun delete(path: VfsPath, recursive: Boolean) {
        val f = file(path)
        if (!f.exists()) return
        val ok = if (recursive) f.deleteRecursively() else f.delete()
        if (!ok) throw VfsException("cannot delete: $path")
    }

    override fun rename(from: VfsPath, newName: String): VfsPath {
        val parent = from.parent ?: throw VfsException("cannot rename root")
        val target = parent.child(newName)
        if (file(target).exists()) throw VfsException("already exists: $newName")
        if (!file(from).renameTo(file(target))) throw VfsException("cannot rename: $from")
        return target
    }

    override fun setLastModified(path: VfsPath, millis: Long): Boolean = millis > 0 && file(path).setLastModified(millis)

    override fun renameTo(from: VfsPath, to: VfsPath): Boolean {
        val dst = file(to)
        if (dst.exists()) return false
        // Atomic within one volume; returns false across volumes.
        return file(from).renameTo(dst)
    }

    override fun openInput(path: VfsPath): InputStream = FileInputStream(file(path))

    override fun openInput(path: VfsPath, offset: Long): InputStream =
        FileInputStream(file(path)).also { if (offset > 0) it.channel.position(offset) }

    override fun openOutput(path: VfsPath, append: Boolean): OutputStream {
        file(path).parentFile?.mkdirs()
        return FileOutputStream(file(path), append)
    }
}
