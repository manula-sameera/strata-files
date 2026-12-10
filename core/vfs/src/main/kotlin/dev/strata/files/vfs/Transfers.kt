package dev.strata.files.vfs

/** Cross-backend copy. Works between any two providers by streaming bytes. */
object Transfers {
    private const val BUFFER = 64 * 1024

    /**
     * Copies [source] (file or directory tree) into [targetDir] on [dst].
     * [onBytes] reports bytes written so far, for progress UI.
     * Returns the path of the new top-level item.
     */
    fun copy(
        src: VfsProvider,
        source: VfsPath,
        dst: VfsProvider,
        targetDir: VfsPath,
        onBytes: (Long) -> Unit = {},
    ): VfsPath {
        val entry = src.stat(source) ?: throw VfsException("not found: $source")
        val target = targetDir.child(entry.name)
        if (source.scheme == targetDir.scheme && source.authority == targetDir.authority &&
            (targetDir.path == source.path || targetDir.path.startsWith(source.path + "/"))
        ) {
            throw VfsException("cannot copy a folder into itself")
        }
        var written = 0L
        fun walk(from: VfsEntry, to: VfsPath) {
            if (from.isDirectory) {
                if (dst.stat(to) == null) dst.createDirectory(to)
                for (child in src.list(from.path)) walk(child, to.child(child.name))
            } else {
                src.openInput(from.path).use { input ->
                    dst.openOutput(to).use { output ->
                        val buf = ByteArray(BUFFER)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            written += n
                            onBytes(written)
                        }
                    }
                }
            }
        }
        walk(entry, target)
        return target
    }
}
