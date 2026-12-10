package dev.strata.files.external

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.data.AppSettings
import dev.strata.files.storage.StorageAccess
import dev.strata.files.tasks.TaskKind
import dev.strata.files.ui.browser.BrowseMode
import dev.strata.files.ui.browser.FolderBrowser
import dev.strata.files.ui.theme.StrataTheme
import dev.strata.files.vfs.FileOperations
import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Share target: "Save to Strata Files" copies shared files (or text) into a folder the user picks. */
class SaveToActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (!StorageAccess.hasFullAccess(this)) {
            Toast.makeText(this, "Open Strata Files once to grant file access", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        if (uris.isEmpty() && text.isNullOrEmpty()) { finish(); return }

        setContent {
            val settings by app.settings.settings.collectAsStateWithLifecycle(AppSettings())
            StrataTheme(mode = settings.themeMode, dynamic = settings.dynamicColor, accent = settings.accent) {
                FolderBrowser(
                    title = if (uris.isEmpty()) "Save text to…" else "Save ${uris.size} item${if (uris.size == 1) "" else "s"} to…",
                    mode = BrowseMode.Folder,
                    confirmLabel = "Save here",
                    onCancel = { finish() },
                    onConfirm = { folder, _ ->
                        save(folder, uris, text)
                        Toast.makeText(this, "Saving to ${folder.name}", Toast.LENGTH_SHORT).show()
                        finish()
                    },
                )
            }
        }
    }

    private fun save(folder: VfsPath, uris: List<Uri>, text: String?) {
        val c = app
        val resolver = applicationContext.contentResolver
        val names = uris.map { displayName(it) }
        c.tasks.start(TaskKind.COPY, "Saving to ${folder.name}") { ctx ->
            val provider = c.vfs.provider(folder)
            val failures = mutableListOf<Pair<VfsPath, String>>()
            var done = 0
            if (uris.isEmpty() && text != null) {
                val target = FileOperations.uniqueName(provider, folder, "shared-text-${System.currentTimeMillis()}.txt")
                provider.openOutput(target).use { it.write(text.toByteArray()) }
                return@start OperationResult(1, 0, emptyList())
            }
            uris.forEachIndexed { i, uri ->
                currentCoroutineContext().ensureActive()
                val name = names[i]
                ctx.progress(OperationProgress(name, i, uris.size))
                val existing = provider.stat(folder.child(name))
                val target = if (existing == null) folder.child(name) else FileOperations.uniqueName(provider, folder, name)
                runCatching {
                    val input = resolver.openInputStream(uri) ?: error("cannot read $name")
                    input.use { i2 -> provider.openOutput(target).use { o -> i2.copyTo(o) } }
                }.onSuccess { done++ }.onFailure { failures += target to (it.message ?: "error") }
            }
            ctx.progress(OperationProgress(filesDone = done, filesTotal = uris.size))
            OperationResult(done, 0, failures)
        }
    }

    private fun displayName(uri: Uri): String {
        val fromProvider = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        val raw = fromProvider ?: uri.lastPathSegment ?: "shared-${System.currentTimeMillis()}"
        return raw.substringAfterLast('/').replace(Regex("[\\\\:*?\"<>|]"), "_").ifBlank { "shared-file" }
    }
}
