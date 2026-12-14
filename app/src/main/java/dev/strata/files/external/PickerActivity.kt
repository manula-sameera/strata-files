package dev.strata.files.external

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.data.AppSettings
import dev.strata.files.storage.StorageAccess
import dev.strata.files.ui.browser.BrowseMode
import dev.strata.files.ui.browser.FolderBrowser
import dev.strata.files.ui.theme.StrataTheme
import dev.strata.files.util.FileOpener

/**
 * Answers ACTION_GET_CONTENT / ACTION_PICK from other apps ("attach a file"), returning
 * read-only content:// URIs from our FileProvider.
 */
class PickerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (!StorageAccess.hasFullAccess(this)) {
            // Without storage access there is nothing to pick; the user grants it in the main app.
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        val type = intent.type ?: "*/*"
        val multiple = intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
        val mimeFilter: (String) -> Boolean = mimeMatcher(type, intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))

        setContent {
            val settings by app.settings.settings.collectAsStateWithLifecycle(AppSettings())
            StrataTheme(mode = settings.themeMode, dynamic = settings.dynamicColor, accent = settings.accent) {
              dev.strata.files.ui.lock.AppLockGate(picker = true) {
                FolderBrowser(
                    title = if (multiple) "Choose files" else "Choose a file",
                    mode = BrowseMode.Files(multiple, mimeFilter),
                    confirmLabel = "Select",
                    onCancel = { setResult(Activity.RESULT_CANCELED); finish() },
                    onConfirm = { _, files ->
                        val uris = files.map { FileOpener.uriFor(this, it.path) }
                        if (uris.isEmpty()) return@FolderBrowser
                        val result = Intent().setData(uris.first()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        if (uris.size > 1 || multiple) {
                            result.clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
                        }
                        setResult(Activity.RESULT_OK, result)
                        finish()
                    },
                )
              }
            }
        }
    }

    companion object {
        /** "image/ *" style matcher; extra MIME types widen it. */
        fun mimeMatcher(type: String, extra: Array<String>?): (String) -> Boolean {
            val patterns = (listOf(type) + extra.orEmpty()).map { it.lowercase() }
            return { mime ->
                val m = mime.lowercase()
                patterns.any { p ->
                    p == "*/*" || p == m || (p.endsWith("/*") && m.startsWith(p.removeSuffix("*")))
                }
            }
        }
    }
}
