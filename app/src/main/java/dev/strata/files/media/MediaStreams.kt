package dev.strata.files.media

import android.net.Uri
import androidx.core.net.toUri
import dev.strata.files.server.http.StreamServer
import dev.strata.files.util.FileOpener
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import java.io.File
import java.net.InetAddress

/**
 * Gives the built-in players a URI for any file. Local files play directly; files on servers, cloud drives, root
 * paths and inside archives are streamed through a [StreamServer] on the loopback address, so playback starts at
 * once and seeking fetches only the bytes it needs.
 *
 * Each file gets its own random URL. The most recent [MAX_PUBLISHED] stay reachable, so background audio keeps
 * playing after the player screen closes; older ones are withdrawn.
 */
class MediaStreams(private val vfs: Vfs) {
    private var server: StreamServer? = null
    private val published = ArrayDeque<String>()

    @Synchronized
    fun uriFor(entry: VfsEntry): Uri {
        if (entry.path.scheme == VfsPath.SCHEME_FILE) return Uri.fromFile(File(entry.path.path))
        val s = server?.takeIf { it.isRunning } ?: StreamServer(InetAddress.getLoopbackAddress(), vfs).also {
            it.start()
            server = it
            published.clear()
        }
        val url = s.publish(entry, FileOpener.mimeFor(entry.name))
        published.addLast(url)
        while (published.size > MAX_PUBLISHED) s.withdraw(published.removeFirst())
        return url.toUri()
    }

    companion object {
        const val MAX_PUBLISHED = 500

        /** Files the players can stream instead of downloading first. */
        fun canStream(path: VfsPath) = path.scheme != VfsPath.SCHEME_FILE
    }
}
