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
    /** Category of the Direct Share targets, as declared in `res/xml/shortcuts.xml`. */
    private const val SAVE_TO_CATEGORY = "dev.strata.files.category.SAVE_TO"
    private const val SAVE_PREFIX = "save:"

    /** Share-sheet targets shown at most; the system shows only a handful per app anyway. */
    private const val MAX_SAVE_TARGETS = 4

    /** Asks the launcher to pin a shortcut that opens [folder]. Returns false if the launcher can't. */
    fun pinFolder(context: Context, folder: VfsPath, label: String): Boolean {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
        val info = ShortcutInfoCompat.Builder(context, "folder:${folder.toString().hashCode()}")
            .setShortLabel(label.take(24))
            .setLongLabel(label)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(openFolderIntent(context, folder))
            .build()
        return ShortcutManagerCompat.requestPinShortcut(context, info, null)
    }

    /**
     * Publishes [folders] (newest first) as "Save to <folder>" Direct Share targets, so the share sheet offers
     * them in its top row; older targets are dropped. Not shown in the launcher's long-press menu.
     */
    fun publishSaveTargets(context: Context, folders: List<VfsPath>) {
        val wanted = folders.distinct().take(MAX_SAVE_TARGETS)
        val ids = wanted.map { SAVE_PREFIX + it }.toSet()
        runCatching {
            val stale = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }.filter { it.startsWith(SAVE_PREFIX) && it !in ids }
            if (stale.isNotEmpty()) ShortcutManagerCompat.removeDynamicShortcuts(context, stale)
            // Oldest first, so the newest ends up ranked first.
            wanted.withIndex().reversed().forEach { (rank, folder) ->
                ShortcutManagerCompat.pushDynamicShortcut(context, saveTarget(context, folder, rank))
            }
        }
    }

    /** The folder a "Save to" Direct Share target stands for, from the shortcut id the share sheet passes on. */
    fun saveTargetFolder(shortcutId: String?): VfsPath? =
        shortcutId?.takeIf { it.startsWith(SAVE_PREFIX) }?.let { runCatching { VfsPath.parse(it.removePrefix(SAVE_PREFIX)) }.getOrNull() }

    private fun saveTarget(context: Context, folder: VfsPath, rank: Int): ShortcutInfoCompat {
        val name = PathNames.name(folder)
        return ShortcutInfoCompat.Builder(context, SAVE_PREFIX + folder)
            .setShortLabel(name.take(24))
            .setLongLabel("Save to $name")
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_shortcut_save))
            // A shortcut needs an intent; opening it outside the share sheet opens the folder.
            .setIntent(openFolderIntent(context, folder))
            .setCategories(setOf(SAVE_TO_CATEGORY))
            .setLongLived(true)
            .setRank(rank)
            .setExcludedFromSurfaces(ShortcutInfoCompat.SURFACE_LAUNCHER)
            .build()
    }

    private fun openFolderIntent(context: Context, folder: VfsPath) = Intent(context, MainActivity::class.java)
        .setAction(MainActivity.ACTION_OPEN_FOLDER)
        .putExtra(MainActivity.EXTRA_PATH, folder.toString())
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
}
