package dev.strata.files.vfs

/**
 * Location of a file on any backend.
 *
 * Examples: `file:///storage/emulated/0/Download`, `smb://nas.local/share/dir`,
 * `sftp://user@host:22/home/user`. [path] always starts with `/` and never ends with one,
 * except for the root itself.
 */
data class VfsPath(
    val scheme: String,
    val authority: String = "",
    val path: String = "/",
) {
    init {
        require(scheme.isNotBlank()) { "scheme must not be blank" }
        require(path.startsWith("/")) { "path must be absolute: $path" }
    }

    val isRoot: Boolean get() = path == "/"

    val name: String get() = if (isRoot) authority.ifEmpty { "/" } else path.substringAfterLast('/')

    val parent: VfsPath?
        get() = if (isRoot) null else copy(path = path.substringBeforeLast('/').ifEmpty { "/" })

    fun child(name: String): VfsPath {
        require(name.isNotEmpty() && '/' !in name && name != "." && name != "..") { "bad child name: $name" }
        return copy(path = if (isRoot) "/$name" else "$path/$name")
    }

    /** Every ancestor from the root down to this path, inclusive. Used for breadcrumbs. */
    fun lineage(): List<VfsPath> = generateSequence(this) { it.parent }.toList().asReversed()

    override fun toString(): String = "$scheme://$authority$path"

    companion object {
        const val SCHEME_FILE = "file"

        fun local(absolutePath: String): VfsPath = VfsPath(SCHEME_FILE, "", normalize(absolutePath))

        fun parse(uri: String): VfsPath {
            val sep = uri.indexOf("://")
            require(sep > 0) { "not a VFS uri: $uri" }
            val scheme = uri.substring(0, sep)
            val rest = uri.substring(sep + 3)
            val slash = rest.indexOf('/')
            val authority = if (slash < 0) rest else rest.substring(0, slash)
            val path = if (slash < 0) "/" else rest.substring(slash)
            return VfsPath(scheme, authority, normalize(path))
        }

        internal fun normalize(raw: String): String {
            val parts = ArrayDeque<String>()
            for (seg in raw.replace('\\', '/').split('/')) {
                when (seg) {
                    "", "." -> Unit
                    ".." -> parts.removeLastOrNull()
                    else -> parts.addLast(seg)
                }
            }
            return "/" + parts.joinToString("/")
        }
    }
}
