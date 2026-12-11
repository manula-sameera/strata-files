package dev.strata.files.ui.explorer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

/**
 * Asks for the password to encrypt or decrypt files. The password leaves this dialog only as a [CharArray] that the
 * task clears when it ends; it is never saved.
 */
@Composable
fun CryptoPasswordDialog(encrypt: Boolean, count: Int, onDismiss: () -> Unit, onConfirm: (CharArray, Boolean) -> Unit) {
    var pw by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var deleteOriginal by remember { mutableStateOf(false) }
    val tooShort = encrypt && pw.length in 1 until MIN_LENGTH
    val mismatch = encrypt && again.isNotEmpty() && again != pw
    val ok = pw.isNotEmpty() && (!encrypt || (pw.length >= MIN_LENGTH && pw == again))
    val what = if (count == 1) "this file" else "$count files"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (encrypt) "Encrypt $what" else "Decrypt $what") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (encrypt) {
                    Text(
                        "AES-256 with a key made from your password. Each file gets a .senc copy. If you forget the password the files can't be recovered.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedTextField(
                    pw, { pw = it }, label = { Text("Password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = tooShort,
                    supportingText = if (tooShort) ({ Text("At least $MIN_LENGTH characters") }) else null,
                )
                if (encrypt) {
                    OutlinedTextField(
                        again, { again = it }, label = { Text("Repeat password") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        isError = mismatch,
                        supportingText = if (mismatch) ({ Text("Passwords don't match") }) else null,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(deleteOriginal, { deleteOriginal = it })
                        Text("Delete the originals permanently afterwards", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = ok, onClick = {
                val chars = pw.toCharArray()
                pw = ""
                again = ""
                onConfirm(chars, deleteOriginal)
            }) { Text(if (encrypt) "Encrypt" else "Decrypt") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private const val MIN_LENGTH = 8
