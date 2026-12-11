package dev.strata.files.recent

import android.content.Context
import android.provider.MediaStore
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Recently modified files from MediaStore, newest first. */
object RecentFiles {
    @Suppress("DEPRECATION") // DATA is still the only absolute path column; readable with all-files access.
    suspend fun load(context: Context, limit: Int): List<VfsEntry> = withContext(Dispatchers.IO) {
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(MediaStore.Files.FileColumns.DATA, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.DATE_MODIFIED)
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} != ${MediaStore.Files.FileColumns.MEDIA_TYPE_NONE} OR ${MediaStore.Files.FileColumns.MIME_TYPE} IS NOT NULL"
        val out = mutableListOf<VfsEntry>()
        context.contentResolver.query(uri, projection, selection, null, "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC")?.use { c ->
            while (c.moveToNext() && out.size < limit) {
                val path = c.getString(0) ?: continue
                if ("/." in path || "/Android/" in path) continue
                out += VfsEntry(VfsPath.local(path), isDirectory = false, size = c.getLong(1), lastModified = c.getLong(2) * 1000)
            }
        }
        out
    }
}
