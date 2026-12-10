package dev.strata.files.ui.components

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import dev.strata.files.vfs.VfsEntry

fun Context.size(bytes: Long): String = Formatter.formatShortFileSize(this, bytes)

fun Context.relativeDate(millis: Long): String =
    if (System.currentTimeMillis() - millis in 0 until DateUtils.MINUTE_IN_MILLIS) {
        "Just now"
    } else if (System.currentTimeMillis() - millis < DateUtils.DAY_IN_MILLIS * 2) {
        DateUtils.getRelativeTimeSpanString(millis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
    } else {
        DateUtils.formatDateTime(this, millis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
    }

fun Context.entryMeta(e: VfsEntry): String =
    if (e.isDirectory) relativeDate(e.lastModified) else "${size(e.size)} · ${relativeDate(e.lastModified)}"
