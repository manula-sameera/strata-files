package dev.strata.files.archive

import java.io.Closeable
import java.io.File
import java.io.InputStream

enum class ArchiveFormat(val label: String, val canWrite: Boolean, val canEncrypt: Boolean) {
    ZIP("ZIP", true, true),
    SEVEN_Z("7z", true, false),
    RAR("RAR", false, false),
    TAR("TAR", true, false),
    TAR_GZ("TAR.GZ", true, false),
    TAR_BZ2("TAR.BZ2", true, false),
    TAR_XZ("TAR.XZ", true, false),
    GZ("GZ", false, false),
    BZ2("BZ2", false, false),
    XZ("XZ", false, false),
    ;

    val extension: String get() = when (this) {
        ZIP -> "zip"; SEVEN_Z -> "7z"; RAR -> "rar"; TAR -> "tar"; TAR_GZ -> "tar.gz"
        TAR_BZ2 -> "tar.bz2"; TAR_XZ -> "tar.xz"; GZ -> "gz"; BZ2 -> "bz2"; XZ -> "xz"
    }

    companion object {
        fun detect(name: String): ArchiveFormat? {
            val n = name.lowercase()
            return when {
                n.endsWith(".tar.gz") || n.endsWith(".tgz") -> TAR_GZ
                n.endsWith(".tar.bz2") || n.endsWith(".tbz2") || n.endsWith(".tbz") -> TAR_BZ2
                n.endsWith(".tar.xz") || n.endsWith(".txz") -> TAR_XZ
                n.endsWith(".zip") || n.endsWith(".zipx") || n.endsWith(".jar") -> ZIP
                n.endsWith(".7z") -> SEVEN_Z
                n.endsWith(".rar") -> RAR
                n.endsWith(".tar") -> TAR
                n.endsWith(".gz") -> GZ
                n.endsWith(".bz2") -> BZ2
                n.endsWith(".xz") -> XZ
                else -> null
            }
        }

        /**
         * The format of [file] by name, else by its first bytes: an .apk (or .docx, .cbz...) is a zip under another
         * name. Null when it is no archive we read. Blocking.
         */
        fun of(file: File): ArchiveFormat? = detect(file.name) ?: runCatching {
            val head = ByteArray(262)
            val n = file.inputStream().use { input ->
                var n = 0
                while (n < head.size) { val r = input.read(head, n, head.size - n); if (r < 0) break; n += r }
                n
            }
            fun at(offset: Int, vararg magic: Int) = n >= offset + magic.size && magic.indices.all { head[offset + it] == magic[it].toByte() }
            when {
                at(0, 0x50, 0x4B, 3, 4) || at(0, 0x50, 0x4B, 5, 6) -> ZIP
                at(0, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> SEVEN_Z
                at(0, 0x52, 0x61, 0x72, 0x21, 0x1A, 7) -> RAR
                at(257, 0x75, 0x73, 0x74, 0x61, 0x72) -> TAR
                at(0, 0x1F, 0x8B) -> GZ
                at(0, 0x42, 0x5A, 0x68) -> BZ2
                at(0, 0xFD, 0x37, 0x7A, 0x58, 0x5A, 0) -> XZ
                else -> null
            }
        }.getOrNull()

        /** Name without the archive extension: "photos.tar.gz" -> "photos". */
        fun baseName(name: String): String {
            val f = detect(name) ?: return name.substringBeforeLast('.', name)
            val lower = name.lowercase()
            val ext = listOf(f.extension, "tgz", "tbz2", "tbz", "txz", "zipx", "jar").firstOrNull { lower.endsWith(".$it") } ?: return name
            return name.dropLast(ext.length + 1).ifEmpty { name }
        }
    }
}

/** One item inside an archive. [path] uses `/`, has no leading slash and no `..` segments. */
data class ArchiveEntry(
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    val encrypted: Boolean = false,
) {
    val name: String get() = path.substringAfterLast('/')
}

class PasswordRequiredException(message: String = "This archive is password protected") : Exception(message)

interface ArchiveReader : Closeable {
    val format: ArchiveFormat

    /** Every entry, including folders implied by file paths. */
    fun entries(): List<ArchiveEntry>

    /** Opens one file entry. May rescan the archive for stream-only formats. */
    fun open(entry: ArchiveEntry): InputStream

    /** Visits every file entry in archive order with its data stream. Fastest way to extract all. */
    fun forEachFile(visitor: (ArchiveEntry, InputStream) -> Unit)
}

internal object EntryPaths {
    /** Strips drive letters, leading slashes, `.` and `..` (zip-slip protection) and converts `\` to `/`. */
    fun sanitize(raw: String): String? {
        val parts = raw.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." && it != ".." && !it.endsWith(":") }
        return parts.joinToString("/").ifEmpty { null }
    }

    /** Adds folder entries for parents that the archive lists only implicitly. */
    fun withImpliedFolders(entries: List<ArchiveEntry>): List<ArchiveEntry> {
        val known = entries.associateBy { it.path }.toMutableMap()
        for (e in entries) {
            var p = e.path.substringBeforeLast('/', "")
            while (p.isNotEmpty() && known[p] == null) {
                known[p] = ArchiveEntry(p, isDirectory = true, size = 0, lastModified = e.lastModified)
                p = p.substringBeforeLast('/', "")
            }
        }
        return known.values.toList()
    }
}
