package dev.strata.files.media

import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import androidx.core.net.toUri
import dev.strata.files.vfs.VfsException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

/** Makes a local audio file the phone's ringtone, notification sound or alarm. */
object Ringtones {
    enum class Kind(val label: String, val type: Int) {
        RINGTONE("Ringtone", RingtoneManager.TYPE_RINGTONE),
        NOTIFICATION("Notification sound", RingtoneManager.TYPE_NOTIFICATION),
        ALARM("Alarm sound", RingtoneManager.TYPE_ALARM),
    }

    /** Changing system sounds needs the "Modify system settings" special access, granted in Settings. */
    fun canChange(context: Context) = Settings.System.canWrite(context)

    fun permissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, "package:${context.packageName}".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** The system's sound settings point at media-store entries, so the file is indexed first. */
    suspend fun set(context: Context, file: File, kind: Kind) {
        if (!canChange(context)) throw VfsException("Allow Strata Files to modify system settings first")
        val uri = suspendCancellableCoroutine<Uri?> { cont ->
            MediaScannerConnection.scanFile(context.applicationContext, arrayOf(file.path), null) { _, uri -> cont.resume(uri) }
        } ?: throw VfsException("Android couldn't add “${file.name}” to its media library")
        RingtoneManager.setActualDefaultRingtoneUri(context, kind.type, uri)
    }
}
