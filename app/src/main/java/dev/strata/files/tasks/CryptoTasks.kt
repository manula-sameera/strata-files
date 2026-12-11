package dev.strata.files.tasks

import dev.strata.files.AppContainer
import dev.strata.files.crypto.FileCrypto
import dev.strata.files.vfs.FileOperations
import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import java.io.IOException

/**
 * Encrypts each file to `<name>.senc` next to it, as one task (works on any backend). [password] is cleared when
 * the task ends. [deleteOriginal] deletes the plain files permanently: the recycle bin would keep a readable copy.
 */
fun AppContainer.startEncrypt(entries: List<VfsEntry>, password: CharArray, deleteOriginal: Boolean) {
    val files = entries.filter { !it.isDirectory && it.extension != FileCrypto.EXTENSION }
    run(files, password, "Encrypting") { e, target, onProgress ->
        FileCrypto.encryptFile(vfs, e.path, target, password, onProgress)
        if (deleteOriginal) vfs.provider(e.path).delete(e.path, recursive = false)
    }
}

/** Decrypts each `.senc` file next to itself. A wrong password leaves no output file. */
fun AppContainer.startDecrypt(entries: List<VfsEntry>, password: CharArray) {
    val files = entries.filter { !it.isDirectory && it.extension == FileCrypto.EXTENSION }
    run(files, password, "Decrypting") { e, target, onProgress -> FileCrypto.decryptFile(vfs, e.path, target, password, onProgress) }
}

private fun outputName(e: VfsEntry, encrypt: Boolean) =
    if (encrypt) "${e.name}.${FileCrypto.EXTENSION}" else e.name.removeSuffix(".${FileCrypto.EXTENSION}").ifEmpty { "decrypted" }

private fun AppContainer.run(
    files: List<VfsEntry>,
    password: CharArray,
    verb: String,
    body: suspend (VfsEntry, VfsPath, (OperationProgress) -> Unit) -> Unit,
) {
    if (files.isEmpty()) {
        password.fill('\u0000')
        return
    }
    val n = files.size
    tasks.start(TaskKind.OTHER, "$verb ${if (n == 1) files[0].name else "$n files"}") { ctx ->
        val failures = mutableListOf<Pair<VfsPath, String>>()
        try {
            for (e in files) {
                val dir = e.path.parent ?: continue
                val p = vfs.provider(dir)
                val name = outputName(e, encrypt = verb == "Encrypting")
                val target = if (p.stat(dir.child(name)) == null) dir.child(name) else FileOperations.uniqueName(p, dir, name)
                try {
                    body(e, target, ctx::progress)
                } catch (ex: IOException) {
                    failures += e.path to (ex.message ?: "error")
                } catch (ex: VfsException) {
                    failures += e.path to (ex.message ?: "error")
                }
            }
        } finally {
            password.fill('\u0000')
        }
        OperationResult(n - failures.size, 0, failures)
    }
}
