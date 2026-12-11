package dev.strata.files.ui.tools

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.strata.files.app
import dev.strata.files.crypto.FileCrypto
import dev.strata.files.tasks.startDecrypt
import dev.strata.files.tasks.startEncrypt
import dev.strata.files.ui.browser.BrowseMode
import dev.strata.files.ui.browser.FolderBrowser
import dev.strata.files.ui.explorer.CryptoPasswordDialog
import dev.strata.files.vfs.VfsEntry

/** Tools › Encrypt: pick files, then encrypt them (or decrypt them when all are .senc files). */
@Composable
fun EncryptTool(onDone: () -> Unit) {
    val context = LocalContext.current
    var picked by remember { mutableStateOf<List<VfsEntry>?>(null) }
    FolderBrowser(
        title = "Files to encrypt or decrypt",
        mode = BrowseMode.Files(multiple = true) { true },
        confirmLabel = "Next",
        onCancel = onDone,
        onConfirm = { _, files -> if (files.isNotEmpty()) picked = files },
    )
    picked?.let { files ->
        val decrypt = files.all { it.extension == FileCrypto.EXTENSION }
        CryptoPasswordDialog(
            encrypt = !decrypt,
            count = files.size,
            onDismiss = { picked = null },
            onConfirm = { pw, deleteOriginal ->
                if (decrypt) context.app.startDecrypt(files, pw) else context.app.startEncrypt(files, pw, deleteOriginal)
                picked = null
                onDone()
            },
        )
    }
}
