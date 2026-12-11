package dev.strata.files.server.http

import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsEntry
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Serves single files from any storage backend (network, cloud, root, archives) to a media player on this phone
 * or to a TV, with byte ranges so players can seek without downloading the whole file first.
 *
 * Only files handed to [publish] are reachable, each under its own random 128-bit id: `/<id>/<name>`. Everything
 * else is a 404, only GET and HEAD exist, and a file stays reachable only until it is withdrawn. Bind it to the
 * loopback address for local players, or to the Wi-Fi address while casting (docs/SECURITY.md).
 */
class StreamServer(
    bindAddress: InetAddress,
    private val vfs: Vfs,
    port: Int = 0,
    maxClients: Int = 6,
) : TokenHttpServer(bindAddress, port, maxClients, "strata-stream") {
    private class Item(val entry: VfsEntry, val mime: String) {
        /** Size from the listing, or looked up on the first request when the caller didn't know it (-1). */
        @Volatile var size: Long = entry.size
    }

    private val items = ConcurrentHashMap<String, Item>()

    /** Files reachable right now. */
    val published: Int get() = items.size

    /** Makes [entry] reachable and returns its URL. The server must be running. A size of -1 is looked up when first served. */
    fun publish(entry: VfsEntry, mime: String = mimeOf(entry.name)): String {
        check(isRunning) { "stream server is not running" }
        require(!entry.isDirectory) { "folders can't be streamed" }
        val id = newToken()
        items[id] = Item(entry, mime)
        return "$origin/$id/${encode(entry.name)}"
    }

    /** Makes the file behind [url] unreachable. Requests already running finish. */
    fun withdraw(url: String) {
        items.remove(url.substringAfter("://").substringAfter('/').substringBefore('/'))
    }

    fun withdrawAll() = items.clear()

    private class OpenFailed(cause: Throwable) : IOException(cause)

    override fun serve(req: Request, out: OutputStream) {
        val segments = req.path.split('/').drop(1)
        // The ids are 128 random bits: a map lookup leaks nothing an attacker could use to guess one.
        val item = segments.takeIf { it.size == 2 }?.let { items[it[0]] }
        if (item == null) {
            respondText(out, 404, "Not found", req.isHead)
            return
        }
        val entry = item.entry
        try {
            if (item.size < 0) {
                item.size = try {
                    vfs.provider(entry.path).stat(entry.path)?.size ?: throw OpenFailed(java.io.FileNotFoundException("Not found"))
                } catch (e: OpenFailed) {
                    throw e
                } catch (e: Exception) {
                    throw OpenFailed(e)
                }
            }
            sendContent(out, req, entry.name, item.mime, item.size, entry.lastModified, download = false) { offset ->
                try {
                    vfs.provider(entry.path).openInput(entry.path, offset)
                } catch (e: Exception) {
                    throw OpenFailed(e)
                }
            }
        } catch (e: OpenFailed) {
            // Nothing was written yet, so the player still gets a proper error.
            respondText(out, 502, e.cause?.message ?: "Can't read the file", req.isHead)
        }
    }
}
