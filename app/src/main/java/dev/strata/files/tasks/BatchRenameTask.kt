// The platform ExifInterface is fine from API 24 on (minSdk is 26); no need for the AndroidX copy.
@file:Suppress("ExifInterface")

package dev.strata.files.tasks

import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import dev.strata.files.AppContainer
import dev.strata.files.rename.BatchRename
import dev.strata.files.rename.RenamePlan
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.FileTypes
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Renames the [plans] that are ready as one task; the task can be undone from the Tasks sheet. */
fun AppContainer.startBatchRename(plans: List<RenamePlan>, onUndo: () -> Unit = {}): Long {
    val n = plans.size
    return tasks.start(TaskKind.OTHER, "Renaming $n item${if (n == 1) "" else "s"}") { ctx ->
        val out = BatchRename.apply(plans, providerFor = vfs::provider, onProgress = ctx::progress)
        labels.movedAll(out.done.mapNotNull { d -> d.newPath.parent?.let { it.child(d.oldName) to d.newPath } })
        if (out.done.isNotEmpty()) {
            ctx.setUndo {
                tasks.start(TaskKind.OTHER, "Undoing rename") {
                    val back = BatchRename.undo(out.done, vfs::provider)
                    labels.movedAll(back.done.mapNotNull { d -> d.newPath.parent?.let { it.child(d.oldName) to d.newPath } })
                    back.result
                }
                onUndo()
            }
        }
        out.result
    }
}

/**
 * When a local photo or video was taken, from EXIF or the video's metadata; null when unknown or not local.
 * Blocking: call on an IO dispatcher.
 */
fun dateTaken(entry: VfsEntry): Long? {
    if (entry.isDirectory || entry.path.scheme != VfsPath.SCHEME_FILE) return null
    return when (FileTypes.category(entry)) {
        FileCategory.IMAGE -> runCatching {
            val exif = ExifInterface(entry.path.path)
            val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            // EXIF times carry no zone: they are the camera's local time.
            raw?.let { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).parse(it.trim())?.time }
        }.getOrNull()
        FileCategory.VIDEO -> runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(entry.path.path)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.let { raw ->
                    SimpleDateFormat("yyyyMMdd'T'HHmmss.SSS'Z'", Locale.ROOT)
                        .apply { timeZone = TimeZone.getTimeZone("UTC") }
                        .parse(raw)?.time
                        // Files without a date report 1904-01-01 (the MP4 epoch).
                        ?.takeIf { it > 0 }
                }
            } finally {
                r.release()
            }
        }.getOrNull()
        else -> null
    }
}
