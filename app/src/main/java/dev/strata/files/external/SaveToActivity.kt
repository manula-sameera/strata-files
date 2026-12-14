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
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import dev.strata.files.data.AppSettings
import dev.strata.files.util.Shortcuts
import androidx.core.content.pm.ShortcutManagerCompat
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.map
import androidx.lifecycle.lifecycleScope
import dev.strata.files.vfs.VfsException
import java.io.File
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
    /** Set once "Save here" is tapped, so a second tap doesn't save twice. */
    private var saving = false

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

        // Picked from the share sheet's top row ("Save to Download"): start in that folder.
        val target = Shortcuts.saveTargetFolder(intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID))

        setContent {
            val loaded by remember { app.settings.settings.map<AppSettings, AppSettings?> { it } }.collectAsStateWithLifecycle(null)
            // Wait for the settings: they hold the folder to start in.
            val settings = loaded
            if (settings != null) SaveScreen(settings, uris, text, target)
        }
    }

    @Composable
    private fun SaveScreen(settings: AppSettings, uris: List<Uri>, text: String?, target: VfsPath?) {
            val recent = remember { settings.saveFolders.mapNotNull { runCatching { VfsPath.parse(it) }.getOrNull() }.filter(::usable) }
            StrataTheme(mode = settings.themeMode, dynamic = settings.dynamicColor, accent = settings.accent) {
              dev.strata.files.ui.lock.AppLockGate(picker = true) {
                FolderBrowser(
                    title = if (uris.isEmpty()) "Save text to…" else "Save ${uris.size} item${if (uris.size == 1) "" else "s"} to…",
                    mode = BrowseMode.Folder,
                    confirmLabel = "Save here",
                    start = target?.takeIf(::usable) ?: recent.firstOrNull() ?: VfsPath.local(StorageAccess.primaryStoragePath()),
                    quickFolders = recent,
                    onCancel = { finish() },
                    onConfirm = { folder, _ ->
                        rememberFolder(folder)
                        save(folder, uris, text)
                    },
                )
              }
            }
    }

    /**
     * Opens the shared files while this activity still holds their read grants (they end when it finishes),
     * then copies them in a background task and closes.
     */
    private fun save(folder: VfsPath, uris: List<Uri>, text: String?) {
        if (saving) return
        saving = true
        val c = app
        val resolver = applicationContext.contentResolver
        lifecycleScope.launch {
            val opened = withContext(Dispatchers.IO) {
                uris.map { uri -> displayName(uri) to runCatching { resolver.openInputStream(uri) ?: throw VfsException("Can't read the shared file") } }
            }
            c.tasks.start(TaskKind.COPY, "Saving to ${folder.name}") { ctx ->
                val provider = c.vfs.provider(folder)
                val failures = mutableListOf<Pair<VfsPath, String>>()
                var done = 0
                try {
                    if (uris.isEmpty() && text != null) {
                        val target = FileOperations.uniqueName(provider, folder, "shared-text-${System.currentTimeMillis()}.txt")
                        provider.openOutput(target).use { it.write(text.toByteArray()) }
                        return@start OperationResult(1, 0, emptyList())
                    }
                    opened.forEachIndexed { i, (name, input) ->
                        currentCoroutineContext().ensureActive()
                        ctx.progress(OperationProgress(name, i, opened.size))
                        val existing = provider.stat(folder.child(name))
                        val target = if (existing == null) folder.child(name) else FileOperations.uniqueName(provider, folder, name)
                        runCatching {
                            input.getOrThrow().use { i2 -> provider.openOutput(target).use { o -> i2.copyTo(o) } }
                        }.onSuccess { done++ }.onFailure { failures += target to (it.message ?: "error") }
                    }
                } finally {
                    // Cancelled part-way: close what was not copied.
                    opened.forEach { (_, input) -> input.getOrNull()?.let { val _ = runCatching { it.close() } } }
                }
                ctx.progress(OperationProgress(filesDone = done, filesTotal = opened.size))
                OperationResult(done, 0, failures)
            }
            Toast.makeText(this@SaveToActivity, "Saving to ${folder.name}", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    /** A remembered folder is offered again unless it is a local folder that is gone. */
    private fun usable(folder: VfsPath) = folder.scheme != VfsPath.SCHEME_FILE || File(folder.path).isDirectory

    /** Puts [folder] first among the recent save folders and the share sheet's "Save to" targets. */
    private fun rememberFolder(folder: VfsPath) {
        val c = app
        c.appScope.launch {
            val folders = c.settings.rememberSaveFolder(folder.toString())
            Shortcuts.publishSaveTargets(applicationContext, folders.mapNotNull { runCatching { VfsPath.parse(it) }.getOrNull() })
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
