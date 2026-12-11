package dev.strata.files.root

import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.io.SuFile
import com.topjohnwu.superuser.io.SuFileInputStream
import com.topjohnwu.superuser.io.SuFileOutputStream
import dev.strata.files.vfs.VfsException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

/**
 * Root through libsu. Nothing here runs `su` until the user turns root access on in Settings ([request]);
 * the rest of the app never needs root.
 */
object RootAccess {
    /** Configures libsu; does not start a shell. Call once at startup. */
    fun init() {
        // Mount-master: remounts made here are visible to the whole system, not just our namespace.
        Shell.setDefaultBuilder(Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER).setTimeout(20))
    }

    /** Starts the root shell, which makes the root manager ask the user. True when root was granted. */
    suspend fun request(): Boolean = withContext(Dispatchers.IO) {
        runCatching { Shell.getShell().isRoot }.getOrDefault(false)
    }
}

/** [RootShell] on libsu's main shell; streams use libsu's FIFO-backed SuFile streams. */
class LibsuShell : RootShell {
    private fun shell(): Shell {
        val sh = Shell.getShell()
        if (!sh.isRoot) throw VfsException("Root access was not granted")
        return sh
    }

    override fun run(command: String): ShellResult {
        val out = ArrayList<String>()
        val err = ArrayList<String>()
        val r = shell().newJob().add(command).to(out, err).exec()
        return ShellResult(r.code, out, err)
    }

    override fun openInput(path: String): InputStream {
        shell()
        return SuFileInputStream.open(SuFile(path))
    }

    override fun openOutput(path: String, append: Boolean): OutputStream {
        shell()
        return SuFileOutputStream.open(SuFile(path), append)
    }
}
