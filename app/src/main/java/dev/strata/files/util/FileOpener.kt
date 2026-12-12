package dev.strata.files.util

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import dev.strata.files.vfs.FileTypes
import dev.strata.files.vfs.VfsPath
import java.io.File

/** Hands local files to other apps through a FileProvider content:// URI. */
object FileOpener {
    private fun authority(context: Context) = "${context.packageName}.files"

    fun uriFor(context: Context, path: VfsPath): Uri {
        require(path.scheme == VfsPath.SCHEME_FILE) { "only local files can be shared: $path" }
        return FileProvider.getUriForFile(context, authority(context), File(path.path))
    }

    fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: FileTypes.mimeOf(name)
    }

    /** Opens with the default handler, or a chooser when [chooser] is true. */
    fun open(context: Context, path: VfsPath, chooser: Boolean = false, mimeOverride: String? = null) {
        val uri = uriFor(context, path)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeOverride ?: mimeFor(path.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        start(context, if (chooser) Intent.createChooser(intent, path.name) else intent)
    }

    /** Whether [component] is still an installed, enabled activity (a remembered app may have been uninstalled). */
    fun resolves(context: Context, component: android.content.ComponentName): Boolean =
        runCatching { context.packageManager.getActivityInfo(component, 0).enabled }.getOrDefault(false)

    /** Opens a local file in one chosen app ([component]), as [mime]. */
    fun openWith(context: Context, path: VfsPath, component: android.content.ComponentName, mime: String) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uriFor(context, path), mime)
            .setComponent(component)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        start(context, intent)
    }

    fun share(context: Context, paths: List<VfsPath>) {
        if (paths.isEmpty()) return
        start(context, Intent.createChooser(sendIntent(context, paths), null))
    }

    /** Hands files to the system Bluetooth share target; falls back to the share sheet if there is none. */
    fun sendViaBluetooth(context: Context, paths: List<VfsPath>) {
        if (paths.isEmpty()) return
        // Launch directly: package visibility (Android 11+) would hide the Bluetooth app from a lookup.
        val intent = sendIntent(context, paths).setPackage(BLUETOOTH_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "Bluetooth sharing isn't available here; pick an app", Toast.LENGTH_SHORT).show()
            share(context, paths)
        }
    }

    private const val BLUETOOTH_PACKAGE = "com.android.bluetooth"

    private fun sendIntent(context: Context, paths: List<VfsPath>): Intent {
        val uris = paths.map { uriFor(context, it) }
        val mimes = paths.map { mimeFor(it.name) }.distinct()
        val mime = when {
            mimes.size == 1 -> mimes.single()
            mimes.map { it.substringBefore('/') }.distinct().size == 1 -> mimes.first().substringBefore('/') + "/*"
            else -> "*/*"
        }
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        intent.type = mime
        intent.clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return intent
    }

    private fun start(context: Context, intent: Intent) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "No app can open this file", Toast.LENGTH_SHORT).show()
        }
    }
}
