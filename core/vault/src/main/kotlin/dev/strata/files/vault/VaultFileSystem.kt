package dev.strata.files.vault

import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.VfsProvider
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * `vault://<vault id>/path`: browse, read and write a vault's files as plain files while it is unlocked. Every call
 * maps the path to its stored path (each name encrypted) under the vault's folder on the backend that holds it, so
 * a vault works on local storage, SD cards, servers and cloud drives alike. A locked vault refuses every call.
 */
class VaultFileSystem(private val vfs: Vfs) : VfsProvider {
    override val scheme = SCHEME

    private class Open(val root: VfsPath, val keys: VaultKeys)

    private val open = ConcurrentHashMap<String, Open>()

    /** Makes vault [id], kept in [root], usable with [keys] until [lock]. */
    fun mount(id: String, root: VfsPath, keys: VaultKeys) {
        open.put(id, Open(root, keys))?.keys?.close()
    }

    fun lock(id: String) {
        open.remove(id)?.keys?.close()
    }

    fun lockAll() = open.keys.toList().forEach(::lock)

    fun isOpen(id: String) = open.containsKey(id)

    private fun vault(path: VfsPath): Open = open[path.authority] ?: throw VfsException("This vault is locked")

    /** The stored path of [path]. */
    fun storedPath(path: VfsPath): VfsPath {
        val v = vault(path)
        return path.lineage().drop(1).fold(v.root) { p, seg -> p.child(VaultFormat.encryptName(v.keys, seg.name)) }
    }

    private fun backing(path: VfsPath): VfsProvider = vfs.provider(vault(path).root)

    private fun entryOf(path: VfsPath, stored: VfsEntry): VfsEntry = VfsEntry(
        path = path,
        isDirectory = stored.isDirectory,
        size = if (stored.isDirectory) 0 else VaultFormat.plainSize(stored.size).coerceAtLeast(0),
        lastModified = stored.lastModified,
    )

    override fun list(dir: VfsPath): List<VfsEntry> {
        val v = vault(dir)
        return backing(dir).list(storedPath(dir)).mapNotNull { e ->
            // The key file and anything that isn't one of this vault's names (stray files) are not shown.
            val name = VaultFormat.decryptName(v.keys, e.name) ?: return@mapNotNull null
            entryOf(dir.child(name), e)
        }
    }

    override fun stat(path: VfsPath): VfsEntry? {
        val v = vault(path)
        if (path.isRoot) return backing(path).stat(v.root)?.let { VfsEntry(path, true, 0, it.lastModified) }
        return backing(path).stat(storedPath(path))?.let { entryOf(path, it) }
    }

    override fun createDirectory(path: VfsPath) = backing(path).createDirectory(storedPath(path))

    override fun createFile(path: VfsPath) {
        val stored = storedPath(path)
        if (backing(path).stat(stored) != null) throw VfsException("“${path.name}” already exists")
        openOutput(path).close()
    }

    override fun delete(path: VfsPath, recursive: Boolean) {
        if (path.isRoot) throw VfsException("Delete the vault's folder to delete the vault")
        backing(path).delete(storedPath(path), recursive)
    }

    override fun rename(from: VfsPath, newName: String): VfsPath {
        if (from.isRoot) throw VfsException("Rename the vault from Tools › Vaults")
        val v = vault(from)
        backing(from).rename(storedPath(from), VaultFormat.encryptName(v.keys, newName))
        return from.parent!!.child(newName)
    }

    override fun renameTo(from: VfsPath, to: VfsPath): Boolean {
        if (from.authority != to.authority || to.scheme != SCHEME || from.isRoot) return false
        return backing(from).renameTo(storedPath(from), storedPath(to))
    }

    override fun openInput(path: VfsPath): InputStream = openInput(path, 0)

    override fun openInput(path: VfsPath, offset: Long): InputStream {
        val v = vault(path)
        val stored = storedPath(path)
        val provider = backing(path)
        val size = provider.stat(stored)?.size ?: throw VfsException("“${path.name}” was not found")
        if (offset <= 0) return VaultFormat.decrypt(provider.openInput(stored), v.keys, size)
        // Start at the chunk holding [offset]: read the header, then open the backend at that chunk.
        val chunk = offset / VaultFormat.CHUNK
        val header = provider.openInput(stored).use { VaultFormat.readHeader(it) }
        val input = provider.openInput(stored, VaultFormat.FILE_HEADER + chunk * (VaultFormat.CHUNK + VaultFormat.TAG))
        val plain = VaultFormat.decrypt(input, v.keys, size, chunk, header)
        try {
            dev.strata.files.vfs.Streams.skipFully(plain, offset - chunk * VaultFormat.CHUNK)
        } catch (e: Exception) {
            plain.close()
            throw e
        }
        return plain
    }

    override fun openOutput(path: VfsPath, append: Boolean): OutputStream {
        if (append) throw VfsException("Vault files can't be appended to")
        val v = vault(path)
        return VaultFormat.encrypt(backing(path).openOutput(storedPath(path)), v.keys)
    }

    override fun setLastModified(path: VfsPath, millis: Long): Boolean = backing(path).setLastModified(storedPath(path), millis)

    companion object {
        const val SCHEME = "vault"
    }
}
