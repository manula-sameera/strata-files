package dev.strata.files.media

import dev.strata.files.vfs.PlaylistItem
import dev.strata.files.vfs.VfsEntry

/** One song in the player queue: a file on any backend, or a web stream from a playlist. */
data class AudioTrack(val title: String, val entry: VfsEntry? = null, val url: String? = null) {
    val id: String get() = entry?.path?.toString() ?: url.orEmpty()

    companion object {
        fun of(entry: VfsEntry) = AudioTrack(entry.name.substringBeforeLast('.'), entry = entry)

        fun of(item: PlaylistItem): AudioTrack {
            val url = item.url
            if (url != null) return AudioTrack(item.title ?: url.substringAfterLast('/').ifEmpty { url }, url = url)
            val path = item.path!!
            return AudioTrack(item.title ?: path.name.substringBeforeLast('.'), entry = VfsEntry(path, isDirectory = false, size = -1, lastModified = 0))
        }
    }
}
