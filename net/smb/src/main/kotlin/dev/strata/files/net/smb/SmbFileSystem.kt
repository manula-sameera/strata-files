package dev.strata.files.net.smb

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.rapid7.client.dcerpc.mssrvs.ServerService
import com.rapid7.client.dcerpc.transport.SMBTransportFactories
import dev.strata.files.net.CloseHookInputStream
import dev.strata.files.net.CloseHookOutputStream
import dev.strata.files.net.ConnectionPool
import dev.strata.files.net.LocationRegistry
import dev.strata.files.net.NetErrors
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteFileSystem
import dev.strata.files.net.RemoteLocation
import dev.strata.files.net.Secret
import dev.strata.files.net.TrustPrompt
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import dev.strata.files.vfs.bestEffort

/** Where a VFS path lands on an SMB server: a share (null = the list of shares) and a `\`-separated path in it. */
internal data class SmbTarget(val share: String?, val path: String)

internal object SmbPaths {
    /**
     * Joins the location's root (`share` or `share/folder`, may be blank) with [path].
     * The first segment is the share; the rest is the path inside it.
     */
    fun resolve(base: String, path: VfsPath): SmbTarget {
        val segments = base.split('/', '\\').filter { it.isNotBlank() } + path.path.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return SmbTarget(null, "")
        return SmbTarget(segments[0], segments.drop(1).joinToString("\\"))
    }

    /** Disk shares only (type 0, plus admin shares like `C$` with the special bit); hidden when the name ends in `$`. */
    fun isDiskShare(type: Int): Boolean = (type and 0x0FFFFFFF) == 0
}

internal object SmbErrors {
    fun message(status: NtStatus?, name: String): String {
        val n = if (name.isEmpty()) "" else " “$name”"
        return when (status) {
            NtStatus.STATUS_LOGON_FAILURE ->
                "Login failed: check the user name and password"
            NtStatus.STATUS_ACCOUNT_DISABLED -> "This account is disabled on the server"
            NtStatus.STATUS_PASSWORD_EXPIRED -> "The password has expired"
            NtStatus.STATUS_ACCESS_DENIED -> "Permission denied$n"
            NtStatus.STATUS_BAD_NETWORK_NAME -> "Share not found$n"
            NtStatus.STATUS_OBJECT_NAME_NOT_FOUND, NtStatus.STATUS_OBJECT_PATH_NOT_FOUND, NtStatus.STATUS_NO_SUCH_FILE -> "Not found$n"
            NtStatus.STATUS_OBJECT_NAME_COLLISION -> "Already exists$n"
            NtStatus.STATUS_OBJECT_NAME_INVALID -> "Name not allowed$n"
            NtStatus.STATUS_SHARING_VIOLATION -> "In use by another program$n"
            NtStatus.STATUS_DISK_FULL -> "The server's disk is full"
            NtStatus.STATUS_DIRECTORY_NOT_EMPTY -> "Folder is not empty$n"
            NtStatus.STATUS_NOT_A_DIRECTORY -> "Not a folder$n"
            NtStatus.STATUS_FILE_IS_A_DIRECTORY -> "Is a folder$n"
            NtStatus.STATUS_CANNOT_DELETE, NtStatus.STATUS_DELETE_PENDING -> "Can't delete$n"
            else -> "Server error$n (${status ?: "unknown"})"
        }
    }

    fun isNotFound(status: NtStatus?) = status == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND ||
        status == NtStatus.STATUS_OBJECT_PATH_NOT_FOUND || status == NtStatus.STATUS_NO_SUCH_FILE

    /** Statuses after which the session or tree can't be used again. */
    fun isFatal(status: NtStatus?) = status == NtStatus.STATUS_USER_SESSION_DELETED || status == NtStatus.STATUS_NETWORK_NAME_DELETED
}

/**
 * SMB 2/3 over smbj. Scheme `smb`. The location root lists the server's disk shares (through the
 * SRVSVC RPC pipe) unless the location's path names a share.
 */
class SmbFileSystem(
    registry: LocationRegistry,
    trustPrompt: TrustPrompt = TrustPrompt.REJECT,
    private val timeoutSeconds: Long = 30,
) : RemoteFileSystem(registry, trustPrompt) {
    override val protocol = Protocol.SMB

    internal class Conn(val client: SMBClient, val session: Session) {
        val shares = HashMap<String, DiskShare>()
    }

    private val config: SmbConfig by lazy {
        SmbConfig.builder()
            .withTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .withSoTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .withMultiProtocolNegotiate(true)
            // Bouncy Castle provides MD4/HMAC/AES-CMAC on Android, where the platform JCE lacks some of them.
            .withSecurityProvider(BCSecurityProvider())
            .build()
    }

    private val pool = ConnectionPool<Conn>(
        isAlive = { c -> c.session.connection.isConnected },
        closeConnection = { c ->
            bestEffort { c.session.close() }
            c.client.close()
        },
    )

    private fun broken(t: Throwable) = when (t) {
        is VfsException -> (t.cause as? SMBApiException)?.let { SmbErrors.isFatal(it.status) } ?: false
        is SMBApiException -> SmbErrors.isFatal(t.status)
        else -> true
    }

    private fun <R> withConn(loc: RemoteLocation, block: (Conn) -> R): R = try {
        pool.use(loc.id, { connect(loc, registry.secret(loc.id)) }, ::broken, block)
    } catch (e: SMBApiException) {
        throw VfsException(SmbErrors.message(e.status, ""), e)
    } catch (e: IOException) {
        throw NetErrors.io(loc.host, e)
    } catch (e: RuntimeException) {
        // smbj reports transport failures as unchecked exceptions.
        throw NetErrors.io(loc.host, e)
    }

    internal fun connect(loc: RemoteLocation, secret: Secret): Conn {
        val client = SMBClient(config)
        try {
            val connection = try {
                client.connect(loc.host, loc.effectivePort)
            } catch (e: IOException) {
                throw NetErrors.connect(loc.host, e)
            }
            val auth = when {
                loc.username.isBlank() -> AuthenticationContext.guest()
                else -> AuthenticationContext(loc.username, secret.password?.copyOf() ?: CharArray(0), loc.domain.ifBlank { null })
            }
            val session = try {
                connection.authenticate(auth)
            } catch (e: SMBApiException) {
                throw VfsException(SmbErrors.message(e.status, ""), e)
            }
            return Conn(client, session)
        } catch (e: Exception) {
            bestEffort { client.close() }
            throw when (e) {
                is VfsException -> e
                is IOException -> NetErrors.connect(loc.host, e)
                else -> VfsException("Can't connect to ${loc.host}: ${e.message ?: e.javaClass.simpleName}", e)
            }
        } finally {
            secret.clear()
        }
    }

    private fun Conn.share(name: String): DiskShare = shares.getOrPut(name) {
        try {
            session.connectShare(name) as? DiskShare ?: throw VfsException("“$name” is not a folder share")
        } catch (e: SMBApiException) {
            throw VfsException(SmbErrors.message(e.status, name), e)
        }
    }

    private inline fun <R> smb(name: String, block: () -> R): R = try {
        block()
    } catch (e: SMBApiException) {
        throw VfsException(SmbErrors.message(e.status, name), e)
    }

    private fun target(loc: RemoteLocation, path: VfsPath) = SmbPaths.resolve(loc.path, path)

    private fun requireShare(t: SmbTarget, action: String): String =
        t.share ?: throw VfsException("Can't $action here: open a share first")

    private fun listShares(c: Conn, dir: VfsPath): List<VfsEntry> {
        val shares = try {
            val transport = SMBTransportFactories.SRVSVC.getTransport(c.session)
            ServerService(transport).shares1
        } catch (e: Exception) {
            throw VfsException("This server does not list its shares. Edit the location and enter the share name as its path.", e)
        }
        return shares.filter { SmbPaths.isDiskShare(it.type) && !it.netName.isNullOrEmpty() }.map {
            VfsEntry(dir.child(it.netName), isDirectory = true, size = 0, lastModified = 0, isHidden = it.netName.endsWith("$"))
        }
    }

    override fun list(dir: VfsPath): List<VfsEntry> {
        val loc = location(dir)
        val t = target(loc, dir)
        return withConn(loc) { c ->
            if (t.share == null) return@withConn listShares(c, dir)
            smb(dir.name) {
                c.share(t.share).list(t.path).filter { it.fileName != "." && it.fileName != ".." }.map { info ->
                    val isDir = info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
                    VfsEntry(
                        path = dir.child(info.fileName),
                        isDirectory = isDir,
                        size = if (isDir) 0 else info.endOfFile,
                        lastModified = info.lastWriteTime.toEpochMillis(),
                        isHidden = info.fileName.startsWith(".") || info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_HIDDEN.value != 0L,
                    )
                }
            }
        }
    }

    override fun stat(path: VfsPath): VfsEntry? {
        val loc = location(path)
        val t = target(loc, path)
        if (t.share == null) return VfsEntry(path, true, 0, 0)
        return withConn(loc) { c -> statIn(c, t, path) }
    }

    private fun statIn(c: Conn, t: SmbTarget, path: VfsPath): VfsEntry? {
        val share = c.share(t.share!!)
        if (t.path.isEmpty()) return VfsEntry(path, true, 0, 0)
        return try {
            val info = share.getFileInformation(t.path)
            val dir = info.standardInformation.isDirectory
            VfsEntry(path, dir, if (dir) 0 else info.standardInformation.endOfFile, info.basicInformation.lastWriteTime.toEpochMillis())
        } catch (e: SMBApiException) {
            if (SmbErrors.isNotFound(e.status)) null else throw VfsException(SmbErrors.message(e.status, path.name), e)
        }
    }

    override fun createDirectory(path: VfsPath) {
        val loc = location(path)
        val t = target(loc, path)
        val share = requireShare(t, "create a folder")
        if (t.path.isEmpty()) throw VfsException("Shares can't be created from here")
        withConn(loc) { c -> smb(path.name) { c.share(share).mkdir(t.path) } }
    }

    override fun createFile(path: VfsPath) {
        val loc = location(path)
        val t = target(loc, path)
        val share = requireShare(t, "create a file")
        withConn(loc) { c ->
            smb(path.name) {
                c.share(share).openFile(
                    t.path, EnumSet.of(AccessMask.GENERIC_WRITE), EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_CREATE, null,
                ).close()
            }
        }
    }

    override fun delete(path: VfsPath, recursive: Boolean) {
        val loc = location(path)
        val t = target(loc, path)
        val share = requireShare(t, "delete")
        if (t.path.isEmpty()) throw VfsException("Shares can't be deleted from here")
        withConn(loc) { c ->
            val entry = statIn(c, t, path) ?: return@withConn
            smb(path.name) {
                if (entry.isDirectory) c.share(share).rmdir(t.path, recursive) else c.share(share).rm(t.path)
            }
        }
    }

    override fun rename(from: VfsPath, newName: String): VfsPath {
        val parent = from.parent ?: throw VfsException("Can't rename the root of a network location")
        val to = parent.child(newName)
        val loc = location(from)
        withConn(loc) { c ->
            if (statIn(c, target(loc, to), to) != null) throw VfsException("already exists: $newName")
            if (!move(c, loc, from, to)) throw VfsException("Can't rename “${from.name}”")
        }
        return to
    }

    override fun renameTo(from: VfsPath, to: VfsPath): Boolean {
        if (!sameLocation(from, to)) return false
        val loc = location(from)
        return withConn(loc) { c -> statIn(c, target(loc, to), to) == null && runCatching { move(c, loc, from, to) }.getOrDefault(false) }
    }

    /** Server-side rename; only possible inside one share. */
    private fun move(c: Conn, loc: RemoteLocation, from: VfsPath, to: VfsPath): Boolean {
        val a = target(loc, from)
        val b = target(loc, to)
        if (a.share == null || a.share != b.share || a.path.isEmpty() || b.path.isEmpty()) return false
        smb(from.name) {
            c.share(a.share).open(
                a.path, EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES), null,
                SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null,
            ).use { it.rename(b.path, false) }
        }
        return true
    }

    override fun openInput(path: VfsPath): InputStream = openInput(path, 0)

    override fun openInput(path: VfsPath, offset: Long): InputStream {
        val loc = location(path)
        val t = target(loc, path)
        val share = requireShare(t, "open")
        val c = acquire(loc)
        try {
            val file = smb(path.name) {
                c.share(share).openFile(t.path, EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
            }
            val stream = if (offset > 0) OffsetInputStream(file, offset) else file.inputStream
            return CloseHookInputStream(stream) {
                val ok = runCatching { file.close() }.isSuccess
                pool.release(c, ok)
            }
        } catch (e: Exception) {
            pool.release(c, !broken(e))
            throw if (e is VfsException) e else NetErrors.io(loc.host, e)
        }
    }

    override fun openOutput(path: VfsPath, append: Boolean): OutputStream {
        val loc = location(path)
        val t = target(loc, path)
        val share = requireShare(t, "write")
        val c = acquire(loc)
        try {
            val file = smb(path.name) {
                c.share(share).openFile(
                    t.path, EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.GENERIC_READ), EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL, if (append) SMB2CreateDisposition.FILE_OPEN_IF else SMB2CreateDisposition.FILE_OVERWRITE_IF, null,
                )
            }
            return CloseHookOutputStream(file.getOutputStream(append)) { failed ->
                val closed = runCatching { file.close() }
                pool.release(c, !failed && closed.isSuccess)
                closed.exceptionOrNull()?.let { throw IOException("Upload of “${path.name}” failed", it) }
            }
        } catch (e: Exception) {
            pool.release(c, !broken(e))
            throw if (e is VfsException) e else NetErrors.io(loc.host, e)
        }
    }

    private fun acquire(loc: RemoteLocation): Conn = pool.acquire(loc.id) { connect(loc, registry.secret(loc.id)) }

    override fun testConnection(location: RemoteLocation, secret: Secret): RemoteLocation {
        val c = connect(location, secret)
        try {
            val t = SmbPaths.resolve(location.path, location.root)
            if (t.share == null) listShares(c, location.root) else smb(t.share) { c.share(t.share).list(t.path) }
        } finally {
            bestEffort { c.session.close() }
            bestEffort { c.client.close() }
        }
        return location
    }

    override fun disconnect(locationId: String) = pool.evict(locationId)

    override fun close() = pool.close()
}

/** Reads an SMB file from [position] on, one READ request per buffer. */
private class OffsetInputStream(private val file: com.hierynomus.smbj.share.File, private var position: Long) : InputStream() {
    private val buffer = ByteArray(256 * 1024)
    private var start = 0
    private var end = 0
    private var eof = false

    override fun read(): Int {
        if (!fill()) return -1
        return buffer[start++].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val n = minOf(len, end - start)
        System.arraycopy(buffer, start, b, off, n)
        start += n
        return n
    }

    override fun available(): Int = end - start

    private fun fill(): Boolean {
        if (start < end) return true
        if (eof) return false
        val n = file.read(buffer, position, 0, buffer.size)
        if (n <= 0) {
            eof = true
            return false
        }
        position += n
        start = 0
        end = n
        return true
    }
}
