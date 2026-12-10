package dev.strata.files.util

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import dev.strata.files.MainActivity
import dev.strata.files.R
import dev.strata.files.vfs.VfsPath

object Shortcuts {
    /** Asks the launcher to pin a shortcut that opens [folder]. Returns false if the launcher can't. */
    fun pinFolder(context: Context, folder: VfsPath, label: String): Boolean {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
        val intent = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_FOLDER)
            .putExtra(MainActivity.EXTRA_PATH, folder.toString())
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val info = ShortcutInfoCompat.Builder(context, "folder:${folder.toString().hashCode()}")
            .setShortLabel(label.take(24))
            .setLongLabel(label)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(intent)
            .build()
        return ShortcutManagerCompat.requestPinShortcut(context, info, null)
    }
}
