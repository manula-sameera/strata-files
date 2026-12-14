package dev.strata.files.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.view.View
import android.widget.RemoteViews
import dev.strata.files.MainActivity
import dev.strata.files.R
import dev.strata.files.app
import dev.strata.files.storage.StorageRoots
import dev.strata.files.util.PathNames
import dev.strata.files.util.Shortcuts
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

/** Home-screen widget with used and total space of each mounted volume (design canvas: "Widgets and tiles"). */
class StorageWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = build(context)
        ids.forEach { manager.updateAppWidget(it, views) }
    }

    companion object {
        private val ROWS = listOf(
            Triple(R.id.widget_vol_1, R.id.widget_vol_1_name, R.id.widget_vol_1_used) to R.id.widget_vol_1_bar,
            Triple(R.id.widget_vol_2, R.id.widget_vol_2_name, R.id.widget_vol_2_used) to R.id.widget_vol_2_bar,
            Triple(R.id.widget_vol_3, R.id.widget_vol_3_name, R.id.widget_vol_3_used) to R.id.widget_vol_3_bar,
        )

        private fun build(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_storage)
            val roots = runCatching { StorageRoots.list(context) }.getOrDefault(emptyList())
            ROWS.forEachIndexed { i, (ids, bar) ->
                val root = roots.getOrNull(i)
                if (root == null) {
                    views.setViewVisibility(ids.first, View.GONE)
                    return@forEachIndexed
                }
                val used = (root.totalBytes - root.freeBytes).coerceAtLeast(0)
                views.setViewVisibility(ids.first, View.VISIBLE)
                views.setTextViewText(ids.second, root.label)
                views.setTextViewText(
                    ids.third,
                    context.getString(R.string.widget_used_of, Formatter.formatShortFileSize(context, used), Formatter.formatShortFileSize(context, root.totalBytes)),
                )
                views.setProgressBar(bar, 1000, if (root.totalBytes > 0) (used * 1000 / root.totalBytes).toInt() else 0, false)
                views.setOnClickPendingIntent(ids.first, folderIntent(context, root.path, 100 + i))
            }
            return views
        }

        /** Redraws every storage widget, e.g. after a task freed or used space. */
        fun refresh(context: Context) = refreshAll(context, StorageWidget::class.java) { build(context) }
    }
}

/** Home-screen widget with up to eight bookmarked folders; tapping one opens it in Strata. */
class FoldersWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        context.app.appScope.launch {
            try {
                val views = build(context)
                ids.forEach { manager.updateAppWidget(it, views) }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val CELLS = listOf(
            R.id.widget_folder_1 to R.id.widget_folder_1_name, R.id.widget_folder_2 to R.id.widget_folder_2_name,
            R.id.widget_folder_3 to R.id.widget_folder_3_name, R.id.widget_folder_4 to R.id.widget_folder_4_name,
            R.id.widget_folder_5 to R.id.widget_folder_5_name, R.id.widget_folder_6 to R.id.widget_folder_6_name,
            R.id.widget_folder_7 to R.id.widget_folder_7_name, R.id.widget_folder_8 to R.id.widget_folder_8_name,
        )

        private suspend fun build(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_folders)
            val folders = context.app.settings.settings.first().bookmarks
                .mapNotNull { runCatching { VfsPath.parse(it) }.getOrNull() }
                .take(CELLS.size)
            views.setViewVisibility(R.id.widget_folders_empty, if (folders.isEmpty()) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widget_folders_row_1, if (folders.isEmpty()) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_folders_row_2, if (folders.size > 4) View.VISIBLE else View.GONE)
            CELLS.forEachIndexed { i, (cell, name) ->
                val folder = folders.getOrNull(i)
                // INVISIBLE keeps the grid's columns even when a row is part full.
                views.setViewVisibility(cell, if (folder == null) View.INVISIBLE else View.VISIBLE)
                if (folder != null) {
                    views.setTextViewText(name, PathNames.name(folder))
                    views.setOnClickPendingIntent(cell, folderIntent(context, folder, i))
                }
            }
            views.setOnClickPendingIntent(R.id.widget_folders_empty, PendingIntent.getActivity(
                context, 99, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
            ))
            return views
        }

        /** Redraws every folders widget, e.g. after bookmarks changed. */
        fun refresh(context: Context) {
            context.app.appScope.launch { val v = build(context); refreshAll(context, FoldersWidget::class.java) { v } }
        }
    }
}

private fun folderIntent(context: Context, folder: VfsPath, requestCode: Int): PendingIntent =
    PendingIntent.getActivity(
        context, requestCode, Shortcuts.openFolderIntent(context, folder),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

private fun refreshAll(context: Context, cls: Class<out AppWidgetProvider>, views: () -> RemoteViews) {
    val manager = AppWidgetManager.getInstance(context)
    val ids = runCatching { manager.getAppWidgetIds(ComponentName(context, cls)) }.getOrNull() ?: return
    if (ids.isEmpty()) return
    val v = views()
    ids.forEach { manager.updateAppWidget(it, v) }
}
