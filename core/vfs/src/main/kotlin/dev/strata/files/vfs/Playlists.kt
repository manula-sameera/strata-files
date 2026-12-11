package dev.strata.files.vfs

/** One entry of a playlist: a file next to (or below) the playlist, an absolute path, or a web stream. */
data class PlaylistItem(val title: String?, val path: VfsPath?, val url: String?, val durationSeconds: Long = -1) {
    init {
        require((path == null) != (url == null)) { "an item is either a file or a URL" }
    }
}

/**
 * M3U / M3U8 (extended or plain) and PLS playlists. Relative entries are resolved against the playlist's folder
 * on the same backend, so a playlist on a NAS plays the songs on that NAS. Entries that try to leave the backend
 * root, other URL schemes (`file:`, `content:`) and blank lines are dropped.
 */
object Playlists {
    val EXTENSIONS = setOf("m3u", "m3u8", "pls")

    fun isPlaylist(name: String) = name.substringAfterLast('.', "").lowercase() in EXTENSIONS

    fun parse(text: String, playlist: VfsPath): List<PlaylistItem> {
        val body = text.removePrefix("\uFEFF")
        val dir = playlist.parent ?: playlist
        return if (playlist.name.lowercase().endsWith(".pls") || body.trimStart().startsWith("[playlist]", ignoreCase = true)) {
            parsePls(body, dir)
        } else {
            parseM3u(body, dir)
        }
    }

    private fun parseM3u(text: String, dir: VfsPath): List<PlaylistItem> {
        val items = mutableListOf<PlaylistItem>()
        var title: String? = null
        var duration = -1L
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> {}
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val info = line.substring(8)
                    duration = info.substringBefore(',').substringBefore(' ').trim().toDoubleOrNull()?.toLong() ?: -1
                    title = info.substringAfter(',', "").trim().ifEmpty { null }
                }
                line.startsWith("#") -> {}
                else -> {
                    resolve(line, dir, title, duration)?.let(items::add)
                    title = null
                    duration = -1
                }
            }
        }
        return items
    }

    private fun parsePls(text: String, dir: VfsPath): List<PlaylistItem> {
        val values = mutableMapOf<String, String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            val eq = line.indexOf('=')
            if (eq > 0) values[line.substring(0, eq).trim().lowercase()] = line.substring(eq + 1).trim()
        }
        return values.keys.filter { it.startsWith("file") }
            .mapNotNull { it.removePrefix("file").toIntOrNull() }
            .sorted()
            .mapNotNull { n ->
                val duration = values["length$n"]?.toLongOrNull()?.takeIf { it >= 0 } ?: -1
                resolve(values.getValue("file$n"), dir, values["title$n"]?.ifEmpty { null }, duration)
            }
    }

    private fun resolve(entry: String, dir: VfsPath, title: String?, duration: Long): PlaylistItem? {
        val lower = entry.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) return PlaylistItem(title, null, entry, duration)
        if (Regex("^[a-z][a-z0-9+.-]*:", RegexOption.IGNORE_CASE).containsMatchIn(entry) && !Regex("^[a-z]:[\\\\/]", RegexOption.IGNORE_CASE).containsMatchIn(entry)) {
            return null // other schemes: nothing we can play from here
        }
        val slashed = entry.replace('\\', '/')
        // Windows drive paths (C:/Music/a.mp3) can't be reached from the phone.
        if (Regex("^[a-z]:/", RegexOption.IGNORE_CASE).containsMatchIn(slashed)) return null
        val segments = slashed.split('/').filter { it.isNotEmpty() && it != "." }
        var path = if (slashed.startsWith("/")) VfsPath(dir.scheme, dir.authority, "/") else dir
        for (s in segments) {
            path = if (s == "..") path.parent ?: return null else path.child(s)
        }
        return PlaylistItem(title, path, null, duration)
    }

    /**
     * Extended M3U8 for [items], with paths relative to [playlist]'s folder when they are inside it and absolute
     * otherwise. Items on another backend can't be referenced and are left out.
     */
    fun writeM3u(items: List<PlaylistItem>, playlist: VfsPath): String {
        val dir = playlist.parent ?: playlist
        val sb = StringBuilder("#EXTM3U\n")
        for (item in items) {
            val target = when {
                item.url != null -> item.url
                item.path!!.scheme != dir.scheme || item.path.authority != dir.authority -> continue
                dir.isAncestorOrSelfOf(item.path) && item.path != dir -> item.path.path.removePrefix(dir.path).trimStart('/')
                else -> item.path.path
            }
            val title = item.title ?: item.path?.name?.substringBeforeLast('.')
            if (title != null) sb.append("#EXTINF:").append(item.durationSeconds).append(',').append(title.replace('\n', ' ')).append('\n')
            sb.append(target).append('\n')
        }
        return sb.toString()
    }
}
