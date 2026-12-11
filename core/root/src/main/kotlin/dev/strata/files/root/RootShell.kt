package dev.strata.files.root

import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

data class ShellResult(val code: Int, val out: List<String>, val err: List<String>) {
    val ok: Boolean get() = code == 0
}

/**
 * A shell running as root. The app implements it with libsu; tests use [ProcessShell] over plain `sh`.
 * All calls block.
 */
interface RootShell {
    /** Runs one shell command line. */
    fun run(command: String): ShellResult

    /** Streams the file's bytes (as `cat` would). */
    fun openInput(path: String): InputStream

    /** Writes the file, creating or truncating it unless [append]. */
    fun openOutput(path: String, append: Boolean): OutputStream
}

/** Single-quotes [s] for a POSIX shell: `it's` becomes `'it'\''s'`. */
fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

/**
 * [RootShell] that starts a process per call: `<command...> -c <line>`. With `listOf("su")` it works on a rooted
 * device; tests pass `listOf("sh")`. Each stream is its own `cat` process whose exit status is checked on close.
 */
class ProcessShell(private val command: List<String>, private val timeoutSeconds: Long = 60) : RootShell {
    override fun run(command: String): ShellResult {
        val p = start(command)
        p.outputStream.close()
        // Read stderr on another thread so a chatty command can't fill one pipe while we wait on the other.
        var err = emptyList<String>()
        val errReader = Thread { err = p.errorStream.bufferedReader().readLines() }.apply { start() }
        val out = p.inputStream.bufferedReader().readLines()
        errReader.join()
        if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            return ShellResult(-1, out, err + "timed out")
        }
        return ShellResult(p.exitValue(), out, err)
    }

    override fun openInput(path: String): InputStream {
        val check = run("test -r ${shellQuote(path)} && test -f ${shellQuote(path)}")
        if (!check.ok) throw IOException("cannot read: $path")
        val p = start("cat ${shellQuote(path)}")
        p.outputStream.close()
        return object : FilterInputStream(p.inputStream) {
            override fun close() {
                super.close()
                p.errorStream.close()
                p.destroy()
            }
        }
    }

    override fun openOutput(path: String, append: Boolean): OutputStream {
        val p = start("cat ${if (append) ">>" else ">"} ${shellQuote(path)}")
        p.inputStream.close()
        return object : FilterOutputStream(p.outputStream) {
            private var closed = false

            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

            override fun close() {
                if (closed) return
                closed = true
                super.close()
                val err = p.errorStream.bufferedReader().readText().trim()
                if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                    p.destroyForcibly()
                    throw IOException("write timed out: $path")
                }
                if (p.exitValue() != 0) throw IOException(err.lineSequence().firstOrNull()?.ifBlank { null } ?: "cannot write: $path")
            }
        }
    }

    private fun start(line: String): Process = ProcessBuilder(command + listOf("-c", line)).start()
}
