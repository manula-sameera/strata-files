package dev.strata.files.util

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.strata.files.vfs.VfsPath
import java.io.File

/** Turns a URI another app gave us into a local file we can browse or view. */
object IncomingFiles {
    class Local(val path: VfsPath, val isCopy: Boolean)

    fun toLocal(context: Context, uri: Uri): Local {
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            return Local(VfsPath.local(uri.path ?: error("bad file uri")), isCopy = false)
        }
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "incoming"
        val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val dir = File(context.cacheDir, "incoming").apply { mkdirs() }
        // Keep the cache small: only the latest few incoming files.
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(5)?.forEach { it.deleteRecursively() }
        val out = File(dir, safe)
        context.contentResolver.openInputStream(uri)?.use { i -> out.outputStream().use { o -> i.copyTo(o) } } ?: error("cannot read $uri")
        return Local(VfsPath.local(out.absolutePath), isCopy = true)
    }
}
