package dev.strata.files.net.cloud

import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.VfsProvider
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Cloud drives as a [VfsProvider]. Paths look like `cloud://<account id>/folder/file`; the account id comes
 * from the app's account store, so no tokens or e-mail addresses ever appear in paths.
 *
 * Writes go to a temporary file and are uploaded when the stream is closed.
 */
class CloudFileSystem(
    private val apiFor: (accountId: String) -> CloudApi?,
    private val tempDir: File,
) : VfsProvider {
    override val scheme: String = SCHEME

    private fun api(path: VfsPath): CloudApi =
        apiFor(path.authority) ?: throw VfsException("This cloud account is no longer connected")

    private fun CloudItem.toEntry(base: VfsPath) = VfsEntry(base.copy(path = path), isDirectory, size, modified, name.startsWith("."))

    override fun list(dir: VfsPath): List<VfsEntry> = api(dir).list(dir.path).map { it.toEntry(dir) }

    override fun stat(path: VfsPath): VfsEntry? {
        if (path.isRoot) return VfsEntry(path, true, 0, 0)
        return api(path).stat(path.path)?.toEntry(path)
    }

    override fun createDirectory(path: VfsPath) = api(path).mkdir(path.path)

    override fun createFile(path: VfsPath) {
        if (stat(path) != null) throw VfsException("already exists: ${path.name}")
        openOutput(path).close()
    }

    override fun delete(path: VfsPath, recursive: Boolean) {
        if (path.isRoot) throw VfsException("Can't delete the drive itself")
        api(path).delete(path.path)
    }

    override fun rename(from: VfsPath, newName: String): VfsPath {
        val target = from.parent!!.child(newName)
        if (stat(target) != null) throw VfsException("already exists: $newName")
        api(from).move(from.path, target.path)
        return target
    }

    override fun renameTo(from: VfsPath, to: VfsPath): Boolean {
        if (from.authority != to.authority) return false
        if (stat(to) != null) return false
        api(from).move(from.path, to.path)
        return true
    }

    override fun openInput(path: VfsPath): InputStream = api(path).download(path.path)

    override fun openInput(path: VfsPath, offset: Long): InputStream = api(path).download(path.path, offset.coerceAtLeast(0))

    override fun openOutput(path: VfsPath, append: Boolean): OutputStream {
        if (append) throw VfsException("Cloud files can't be appended to")
        val api = api(path)
        tempDir.mkdirs()
        val temp = File.createTempFile("upload-", ".part", tempDir)
        return object : FilterOutputStream(FileOutputStream(temp)) {
            private var closed = false
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() {
                if (closed) return
                closed = true
                try {
                    super.close()
                    api.upload(path.path, temp)
                } finally {
                    temp.delete()
                }
            }
        }
    }

    companion object {
        const val SCHEME = "cloud"
        fun root(accountId: String) = VfsPath(SCHEME, accountId, "/")
    }
}
