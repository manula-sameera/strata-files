package dev.strata.files.net.ftp

import dev.strata.files.net.CloseHookInputStream
import dev.strata.files.net.CloseHookOutputStream
import dev.strata.files.net.ConnectionPool
import dev.strata.files.net.FtpSecurity
import dev.strata.files.net.LocationRegistry
import dev.strata.files.net.NetErrors
import dev.strata.files.net.PinningTrustManager
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteFileSystem
import dev.strata.files.net.RemoteLocation
import dev.strata.files.net.Secret
import dev.strata.files.net.TrustCheck
import dev.strata.files.net.TrustPrompt
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Duration
import dev.strata.files.vfs.bestEffort

/** FTP and FTPS (explicit or implicit TLS) through Apache Commons Net. Scheme `ftp`. */
class FtpFileSystem(
    registry: LocationRegistry,
    trustPrompt: TrustPrompt,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
) : RemoteFileSystem(registry, trustPrompt) {
    override val protocol = Protocol.FTP

    internal class Conn(val client: FTPClient, val root: String, val mlst: Boolean)

    private val pool = ConnectionPool<Conn>(
        isAlive = { it.client.isConnected && it.client.sendNoOp() },
        closeConnection = { c ->
            bestEffort { c.client.logout() }
            c.client.disconnect()
        },
    )

    private fun broken(t: Throwable) = t !is VfsException

    private fun <R> withConn(loc: RemoteLocation, block: (Conn) -> R): R = try {
        pool.use(loc.id, { connect(loc, registry.secret(loc.id), trustFor(loc)) }, ::broken, block)
    } catch (e: IOException) {
        throw NetErrors.io(loc.host, e)
    }

    internal fun connect(loc: RemoteLocation, secret: Secret, trust: TrustCheck): Conn {
        val tls = (loc.ftpSecurity != FtpSecurity.NONE).takeIf { it }?.let { PinningTrustManager(trust) }
        val client = if (tls != null) FTPSClient(loc.ftpSecurity == FtpSecurity.IMPLICIT, tls.sslContext()).apply {
            isEndpointCheckingEnabled = true
        } else {
            FTPClient()
        }
        try {
            client.controlEncoding = loc.ftpEncoding.ifBlank { "UTF-8" }
            client.connectTimeout = connectTimeoutMs
            client.defaultTimeout = readTimeoutMs
            client.setDataTimeout(Duration.ofMillis(readTimeoutMs.toLong()))
            try {
                client.connect(loc.host, loc.effectivePort)
            } catch (e: IOException) {
                throw trust.failure ?: NetErrors.connect(loc.host, e)
            }
            if (!FTPReply.isPositiveCompletion(client.replyCode)) throw VfsException("${loc.host} refused the connection: ${reply(client)}")
            if (client is FTPSClient) {
                client.execPBSZ(0)
                client.execPROT("P")
            }
            val anonymous = loc.username.isBlank()
            val user = if (anonymous) "anonymous" else loc.username
            val pass = secret.password?.let(::String) ?: if (anonymous) "guest@" else ""
            if (!client.login(user, pass)) throw VfsException("Login failed: check the user name and password")
            client.setFileType(FTP.BINARY_FILE_TYPE)
            if (loc.ftpPassive) client.enterLocalPassiveMode() else client.enterLocalActiveMode()
            if (loc.ftpEncoding.equals("UTF-8", ignoreCase = true) && client.hasFeature("UTF8")) client.sendCommand("OPTS UTF8 ON")
            val mlst = client.hasFeature("MLST")
            val root = loc.path.trim().ifEmpty { client.printWorkingDirectory() ?: "/" }
            return Conn(client, root, mlst)
        } catch (e: Exception) {
            bestEffort { client.disconnect() }
            throw if (e is IOException) NetErrors.connect(loc.host, e) else e
        } finally {
            secret.clear()
        }
    }

    private fun Conn.abs(path: VfsPath) = NetErrors.join(root, path)

    private fun reply(client: FTPClient): String = client.replyString?.trim()?.lineSequence()?.lastOrNull()?.take(120) ?: "no reply"

    /** Maps a negative FTP reply to a short message. */
    private fun fail(c: Conn, action: String, name: String): Nothing {
        val code = c.client.replyCode
        val why = when (code) {
            530 -> "not logged in"
            550 -> "not found or permission denied"
            552 -> "the server's storage is full"
            553 -> "name not allowed"
            421, 426 -> "the server closed the connection"
            else -> reply(c.client)
        }
        throw VfsException("Can't $action “$name”: $why")
    }

    private fun FTPFile.toEntry(path: VfsPath) = VfsEntry(
        path = path,
        isDirectory = isDirectory,
        size = if (isDirectory) 0L else size.coerceAtLeast(0L),
        lastModified = timestamp?.timeInMillis ?: 0L,
    )

    override fun list(dir: VfsPath): List<VfsEntry> {
        val loc = location(dir)
        return withConn(loc) { c ->
            if (!c.client.changeWorkingDirectory(c.abs(dir))) fail(c, "open", dir.name)
            val files = if (c.mlst) c.client.mlistDir() else c.client.listFiles()
            if (files == null) fail(c, "list", dir.name)
            files.filterNotNull()
                .filter { it.name != null && it.name != "." && it.name != ".." && '/' !in it.name }
                .map { it.toEntry(dir.child(it.name)) }
        }
    }

    override fun stat(path: VfsPath): VfsEntry? {
        val loc = location(path)
        if (path.isRoot) return VfsEntry(path, isDirectory = true, size = 0, lastModified = 0)
        return withConn(loc) { c -> statIn(c, path) }
    }

    private fun statIn(c: Conn, path: VfsPath): VfsEntry? {
        if (path.isRoot) return VfsEntry(path, true, 0, 0)
        if (c.mlst) {
            val f = c.client.mlistFile(c.abs(path))
            if (f != null) return f.toEntry(path)
            if (c.client.replyCode == 550 || FTPReply.isNegativePermanent(c.client.replyCode)) return null
        }
        val parent = path.parent!!
        if (!c.client.changeWorkingDirectory(c.abs(parent))) return null
        return c.client.listFiles()?.firstOrNull { it?.name == path.name }?.toEntry(path)
    }

    override fun createDirectory(path: VfsPath) {
        val loc = location(path)
        withConn(loc) { c ->
            if (statIn(c, path) != null) throw VfsException("already exists: ${path.name}")
            if (!c.client.makeDirectory(c.abs(path))) fail(c, "create folder", path.name)
        }
    }

    override fun createFile(path: VfsPath) {
        val loc = location(path)
        withConn(loc) { c ->
            if (statIn(c, path) != null) throw VfsException("already exists: ${path.name}")
            if (!c.client.storeFile(c.abs(path), ByteArrayInputStream(ByteArray(0)))) fail(c, "create", path.name)
        }
    }

    override fun delete(path: VfsPath, recursive: Boolean) {
        val loc = location(path)
        if (path.isRoot) throw VfsException("Can't delete the root of a network location")
        withConn(loc) { c ->
            val entry = statIn(c, path) ?: return@withConn
            deleteIn(c, entry, recursive)
        }
    }

    private fun deleteIn(c: Conn, entry: VfsEntry, recursive: Boolean) {
        if (entry.isDirectory) {
            if (recursive) {
                if (!c.client.changeWorkingDirectory(c.abs(entry.path))) fail(c, "open", entry.name)
                val children = (if (c.mlst) c.client.mlistDir() else c.client.listFiles()).orEmpty()
                    .filterNotNull().filter { it.name != "." && it.name != ".." }
                    .map { it.toEntry(entry.path.child(it.name)) }
                children.forEach { deleteIn(c, it, true) }
                entry.path.parent?.let { c.client.changeWorkingDirectory(c.abs(it)) }
            }
            if (!c.client.removeDirectory(c.abs(entry.path))) fail(c, "delete", entry.name)
        } else if (!c.client.deleteFile(c.abs(entry.path))) {
            fail(c, "delete", entry.name)
        }
    }

    override fun rename(from: VfsPath, newName: String): VfsPath {
        val parent = from.parent ?: throw VfsException("Can't rename the root of a network location")
        val target = parent.child(newName)
        val loc = location(from)
        withConn(loc) { c ->
            if (statIn(c, target) != null) throw VfsException("already exists: $newName")
            if (!c.client.rename(c.abs(from), c.abs(target))) fail(c, "rename", from.name)
        }
        return target
    }

    override fun renameTo(from: VfsPath, to: VfsPath): Boolean {
        if (!sameLocation(from, to) || from.isRoot) return false
        val loc = location(from)
        return withConn(loc) { c -> statIn(c, to) == null && c.client.rename(c.abs(from), c.abs(to)) }
    }

    override fun openInput(path: VfsPath): InputStream = openInput(path, 0)

    override fun openInput(path: VfsPath, offset: Long): InputStream {
        val loc = location(path)
        val c = acquire(loc)
        try {
            // REST before RETR; Commons Net clears the offset after the command.
            c.client.restartOffset = offset.coerceAtLeast(0)
            val stream = c.client.retrieveFileStream(c.abs(path)) ?: fail(c, "open", path.name)
            return CloseHookInputStream(stream) { complete ->
                // A transfer stopped early leaves the control connection mid-command: drop it.
                val ok = complete && runCatching { c.client.completePendingCommand() }.getOrDefault(false)
                pool.release(c, ok)
            }
        } catch (e: Exception) {
            pool.release(c, e is VfsException)
            throw if (e is IOException) NetErrors.io(loc.host, e) else e
        }
    }

    override fun openOutput(path: VfsPath, append: Boolean): OutputStream {
        val loc = location(path)
        val c = acquire(loc)
        try {
            val abs = c.abs(path)
            val stream = (if (append) c.client.appendFileStream(abs) else c.client.storeFileStream(abs)) ?: fail(c, "write", path.name)
            return CloseHookOutputStream(stream) { failed ->
                val ok = !failed && runCatching { c.client.completePendingCommand() }.getOrDefault(false)
                pool.release(c, ok)
                if (!ok) throw IOException("Upload of “${path.name}” failed")
            }
        } catch (e: Exception) {
            pool.release(c, e is VfsException)
            throw if (e is IOException) NetErrors.io(loc.host, e) else e
        }
    }

    private fun acquire(loc: RemoteLocation): Conn = try {
        pool.acquire(loc.id) { connect(loc, registry.secret(loc.id), trustFor(loc)) }
    } catch (e: IOException) {
        throw NetErrors.connect(loc.host, e)
    }

    override fun testConnection(location: RemoteLocation, secret: Secret): RemoteLocation {
        var result = location
        val trust = TrustCheck(location, trustPrompt) { kind, fp -> result = result.withPin(kind, fp) }
        val c = connect(location, secret, trust)
        try {
            if (!c.client.changeWorkingDirectory(c.root)) fail(c, "open", c.root)
            if (c.mlst) c.client.mlistDir() else c.client.listFiles()
            if (!FTPReply.isPositiveCompletion(c.client.replyCode)) fail(c, "list", c.root)
        } catch (e: IOException) {
            throw NetErrors.io(location.host, e)
        } finally {
            bestEffort { c.client.logout() }
            bestEffort { c.client.disconnect() }
        }
        return result
    }

    override fun disconnect(locationId: String) = pool.evict(locationId)

    override fun close() = pool.close()
}
