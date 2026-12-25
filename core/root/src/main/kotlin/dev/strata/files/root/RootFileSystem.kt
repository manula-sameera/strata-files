package dev.strata.files.root

import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.VfsProvider
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Owner, group and permission bits of a path, from `stat`. */
data class RootStat(val mode: String, val owner: String, val group: String, val uid: Int, val gid: Int)

/** A mount from /proc/mounts. */
data class Mount(val device: String, val point: String, val type: String, val options: List<String>) {
    val readOnly: Boolean get() = "ro" in options
}

/**
 * The whole device file system as root (scheme `root`, empty authority): `/system`, `/data`, `/vendor`...
 *
 * Every call goes through [shell], which returns null while root access is off (the Settings switch, or `su` not
 * granted); then calls fail with a [VfsException] instead of asking for root. Listing uses `find` + `stat`, which
 * both toybox (Android) and GNU coreutils provide.
 */
class RootFileSystem(private val shell: () -> RootShell?) : VfsProvider {
    override val scheme: String = SCHEME

    private fun sh(): RootShell = shell() ?: throw VfsException("Root access is off. Turn it on in Settings.")

    private fun p(path: VfsPath): String {
        require(path.scheme == SCHEME) { "not a root path: $path" }
        return path.path
    }

    private fun exec(command: String, failure: String): ShellResult {
        val r = sh().run(command)
        if (!r.ok) throw VfsException(cleanError(r.err) ?: failure)
        return r
    }

    override fun list(dir: VfsPath): List<VfsEntry> {
        val d = p(dir)
        // The trailing slash makes find follow a symlinked folder such as /etc or /sdcard.
        val start = if (d == "/") "/" else "$d/"
        val r = sh().run("find ${shellQuote(start)} -mindepth 1 -maxdepth 1 -exec stat -L -c $FORMAT {} + 2>/dev/null; echo \"end:$?\"")
        val ok = r.out.lastOrNull()?.startsWith("end:") == true
        if (!ok) throw VfsException("cannot read: ${dir.path}")
        val lines = r.out.dropLast(1)
        if (lines.isEmpty()) {
            // Empty folder, or not a folder / not readable: tell them apart.
            val t = sh().run("test -d ${shellQuote(d)} && test -r ${shellQuote(d)}")
            if (!t.ok) throw VfsException("cannot read: ${dir.path}")
        }
        return lines.mapNotNull { line -> parse(line)?.let { (isDir, size, mtime, name) -> entry(dir.child(name), isDir, size, mtime) } }
    }

    override fun stat(path: VfsPath): VfsEntry? {
        val r = sh().run("stat -L -c $FORMAT ${shellQuote(p(path))} 2>/dev/null")
        if (!r.ok) return null
        val (isDir, size, mtime, _) = parse(r.out.firstOrNull() ?: return null) ?: return null
        return entry(path, isDir, size, mtime)
    }

    override fun createDirectory(path: VfsPath) {
        if (stat(path) != null) throw VfsException("already exists: ${path.name}")
        exec("mkdir -p ${shellQuote(p(path))}", "cannot create folder: ${path.path}")
    }

    override fun createFile(path: VfsPath) {
        if (stat(path) != null) throw VfsException("already exists: ${path.name}")
        exec("touch ${shellQuote(p(path))}", "cannot create file: ${path.path}")
    }

    override fun delete(path: VfsPath, recursive: Boolean) {
        if (path.isRoot) throw VfsException("cannot delete /")
        val q = shellQuote(p(path))
        exec(if (recursive) "rm -rf $q" else "if [ -d $q ]; then rmdir $q; else rm -f $q; fi", "cannot delete: ${path.path}")
    }

    override fun rename(from: VfsPath, newName: String): VfsPath {
        val target = (from.parent ?: throw VfsException("cannot rename /")).child(newName)
        if (stat(target) != null) throw VfsException("already exists: $newName")
        exec("mv ${shellQuote(p(from))} ${shellQuote(p(target))}", "cannot rename: ${from.path}")
        return target
    }

    override fun renameTo(from: VfsPath, to: VfsPath): Boolean {
        if (to.scheme != SCHEME || stat(to) != null) return false
        return sh().run("mv ${shellQuote(p(from))} ${shellQuote(p(to))}").ok
    }

    override fun openInput(path: VfsPath): InputStream =
        try {
            sh().openInput(p(path))
        } catch (e: IOException) {
            throw VfsException(e.message ?: "cannot read: ${path.path}", e)
        }

    override fun openOutput(path: VfsPath, append: Boolean): OutputStream =
        try {
            sh().openOutput(p(path), append)
        } catch (e: IOException) {
            throw VfsException(e.message ?: "cannot write: ${path.path}", e)
        }

    // ---- root-only operations ----

    fun info(path: VfsPath): RootStat {
        val r = exec("stat -c '%a|%U|%G|%u|%g' ${shellQuote(p(path))}", "cannot read: ${path.path}")
        val f = r.out.firstOrNull()?.split('|') ?: throw VfsException("cannot read: ${path.path}")
        if (f.size < 5) throw VfsException("cannot read: ${path.path}")
        return RootStat(f[0].padStart(3, '0'), f[1], f[2], f[3].toIntOrNull() ?: -1, f[4].toIntOrNull() ?: -1)
    }

    /** [mode] is octal, three or four digits ("644", "0755"). */
    fun chmod(path: VfsPath, mode: String, recursive: Boolean = false) {
        if (!MODE.matches(mode)) throw VfsException("Permissions must be 3 or 4 octal digits, like 644")
        exec("chmod ${if (recursive) "-R " else ""}$mode ${shellQuote(p(path))}", "cannot change permissions")
    }

    /** [owner] and [group] are names or numeric ids. */
    fun chown(path: VfsPath, owner: String, group: String, recursive: Boolean = false) {
        if (!ID.matches(owner) || !ID.matches(group)) throw VfsException("Owner and group must be names or numbers")
        exec("chown ${if (recursive) "-R " else ""}$owner:$group ${shellQuote(p(path))}", "cannot change owner")
    }

    fun mounts(): List<Mount> = parseMounts(exec("cat /proc/mounts", "cannot read mounts").out)

    /** The mount that holds [path]. */
    fun mountOf(path: VfsPath): Mount? = mountFor(p(path), mounts())

    /** Remounts the file system holding [path] read-write or read-only. Returns the mount point. */
    fun remount(path: VfsPath, writable: Boolean): String {
        val m = mountOf(path) ?: throw VfsException("no mount found for ${path.path}")
        exec(
            "mount -o remount,${if (writable) "rw" else "ro"} ${shellQuote(m.point)}",
            if (writable) "cannot mount ${m.point} read-write (read-only partition?)" else "cannot mount ${m.point} read-only",
        )
        return m.point
    }

    private fun entry(path: VfsPath, isDir: Boolean, size: Long, mtime: Long) =
        VfsEntry(path, isDir, if (isDir) 0 else size, mtime * 1000, isHidden = path.name.startsWith("."))

    private data class Parsed(val isDir: Boolean, val size: Long, val mtime: Long, val name: String)

    /** `<raw mode hex>|<size>|<mtime seconds>|<path>` */
    private fun parse(line: String): Parsed? {
        val f = line.split('|', limit = 4)
        if (f.size < 4) return null
        val mode = f[0].toIntOrNull(16) ?: return null
        val name = f[3].trimEnd('/').substringAfterLast('/')
        if (name.isEmpty() || name == "." || name == "..") return null
        return Parsed(mode and 0xF000 == 0x4000, f[1].toLongOrNull() ?: 0, f[2].toLongOrNull() ?: 0, name)
    }

    companion object {
        const val SCHEME = "root"
        val ROOT = VfsPath(SCHEME, "", "/")

        /** The same place as [path] on this phone, seen as root; null when [path] is not a local one. */
        fun asRoot(path: VfsPath): VfsPath? = if (path.scheme == VfsPath.SCHEME_FILE) path.copy(scheme = SCHEME) else null
        private const val FORMAT = "'%f|%s|%Y|%n'"
        private val MODE = Regex("[0-7]{3,4}")
        private val ID = Regex("[A-Za-z0-9_.-]{1,32}")

        /** First line of a command's error output without the "rm: " style prefix. */
        internal fun cleanError(err: List<String>): String? =
            err.firstOrNull { it.isNotBlank() }?.trim()?.let { e ->
                val parts = e.split(": ")
                if (parts.size >= 2) parts.drop(1).joinToString(": ") else e
            }

        fun parseMounts(lines: List<String>): List<Mount> = lines.mapNotNull { l ->
            val f = l.trim().split(Regex("\\s+"))
            if (f.size < 4) null else Mount(f[0], unescape(f[1]), f[2], f[3].split(','))
        }

        /** Longest mount point that contains [path]; the last one listed wins for stacked mounts. */
        fun mountFor(path: String, mounts: List<Mount>): Mount? =
            mounts.withIndex()
                .filter { (_, m) -> m.point == "/" || path == m.point || path.startsWith(m.point + "/") }
                .maxWithOrNull(compareBy({ it.value.point.length }, { it.index }))?.value

        /** /proc/mounts escapes spaces and tabs as octal (`\040`). */
        private fun unescape(s: String): String =
            Regex("\\\\([0-7]{3})").replace(s) { it.groupValues[1].toInt(8).toChar().toString() }
    }
}
