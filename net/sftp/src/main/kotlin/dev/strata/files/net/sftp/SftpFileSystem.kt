package dev.strata.files.net.sftp

import dev.strata.files.net.CloseHookInputStream
import dev.strata.files.net.CloseHookOutputStream
import dev.strata.files.net.ConnectionPool
import dev.strata.files.net.LocationRegistry
import dev.strata.files.net.NetErrors
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteFileSystem
import dev.strata.files.net.RemoteLocation
import dev.strata.files.net.Secret
import dev.strata.files.net.TrustCheck
import dev.strata.files.net.TrustKind
import dev.strata.files.net.TrustPrompt
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.method.AuthKeyboardInteractive
import net.schmizz.sshj.userauth.method.AuthMethod
import net.schmizz.sshj.userauth.method.AuthPassword
import net.schmizz.sshj.userauth.method.AuthPublickey
import net.schmizz.sshj.userauth.method.PasswordResponseProvider
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Security
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.util.Base64
import java.util.EnumSet
import dev.strata.files.vfs.bestEffort

/**
 * SFTP over sshj. Scheme `sftp`. Password, keyboard-interactive and private-key logins.
 * An unknown host key goes to the [TrustPrompt]; once accepted it is pinned and a different key is refused.
 */
class SftpFileSystem(
    registry: LocationRegistry,
    trustPrompt: TrustPrompt,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
) : RemoteFileSystem(registry, trustPrompt) {
    override val protocol = Protocol.SFTP

    internal class Conn(val ssh: SSHClient, val sftp: SFTPClient, val root: String)

    private val pool = ConnectionPool<Conn>(
        isAlive = { it.ssh.isConnected && it.ssh.isAuthenticated },
        closeConnection = { c ->
            bestEffort { c.sftp.close() }
            c.ssh.disconnect()
        },
    )

    /** SFTP status errors leave the session usable; anything else drops it. */
    private fun broken(t: Throwable) = t !is VfsException && t !is SFTPException

    private fun <R> withConn(loc: RemoteLocation, block: (Conn) -> R): R = try {
        pool.use(loc.id, { connect(loc, registry.secret(loc.id), trustFor(loc)) }, ::broken, block)
    } catch (e: SFTPException) {
        throw map(e, "")
    } catch (e: IOException) {
        throw NetErrors.io(loc.host, e)
    }

    internal fun connect(loc: RemoteLocation, secret: Secret, trust: TrustCheck): Conn {
        val ssh = SSHClient(DefaultConfig())
        try {
            ssh.connectTimeout = connectTimeoutMs
            ssh.timeout = readTimeoutMs
            ssh.addHostKeyVerifier(object : HostKeyVerifier {
                override fun verify(hostname: String, port: Int, key: PublicKey): Boolean =
                    trust.verify(TrustKind.SSH_HOST_KEY, KeyType.fromKey(key).toString(), fingerprint(key))

                override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
            })
            try {
                ssh.connect(loc.host, loc.effectivePort)
            } catch (e: TransportException) {
                throw trust.failure ?: NetErrors.connect(loc.host, e)
            } catch (e: IOException) {
                throw NetErrors.connect(loc.host, e)
            }
            if (loc.username.isBlank()) throw VfsException("SFTP needs a user name")
            val methods = mutableListOf<AuthMethod>()
            val key = secret.privateKey?.takeIf { it.isNotBlank() }
            if (key != null) {
                val provider = try {
                    ssh.loadKeys(key, null, secret.passphrase?.let { oneOff(it) })
                } catch (e: Exception) {
                    throw VfsException("Can't read the private key (wrong passphrase or unsupported format)", e)
                }
                methods += AuthPublickey(provider)
            }
            secret.password?.takeIf { it.isNotEmpty() }?.let { pw ->
                methods += AuthPassword(oneOff(pw))
                methods += AuthKeyboardInteractive(PasswordResponseProvider(oneOff(pw)))
            }
            if (methods.isEmpty()) throw VfsException("Enter a password or a private key")
            try {
                ssh.auth(loc.username, methods)
            } catch (e: UserAuthException) {
                throw VfsException("Login failed: check the user name, password or key", e)
            }
            val sftp = ssh.newSFTPClient()
            val root = loc.path.trim().ifEmpty { sftp.canonicalize(".") }
            return Conn(ssh, sftp, root)
        } catch (e: Exception) {
            bestEffort { ssh.disconnect() }
            throw when (e) {
                is VfsException -> e
                is IOException -> NetErrors.connect(loc.host, e)
                else -> e
            }
        } finally {
            secret.clear()
        }
    }

    /** A fresh copy of [chars] each time sshj asks; sshj may clear what it is given. */
    private fun oneOff(chars: CharArray): PasswordFinder {
        val copy = chars.copyOf()
        return object : PasswordFinder {
            override fun reqPassword(resource: Resource<*>?): CharArray = copy.copyOf()
            override fun shouldRetry(resource: Resource<*>?) = false
        }
    }

    private fun Conn.abs(path: VfsPath) = NetErrors.join(root, path)

    private fun map(e: SFTPException, name: String): VfsException {
        val n = if (name.isEmpty()) "" else " “$name”"
        return when (e.statusCode) {
            Response.StatusCode.NO_SUCH_FILE, Response.StatusCode.NO_SUCH_PATH -> VfsException("Not found$n", e)
            Response.StatusCode.PERMISSION_DENIED -> VfsException("Permission denied$n", e)
            Response.StatusCode.FILE_ALREADY_EXISTS -> VfsException("Already exists$n", e)
            Response.StatusCode.NO_SPACE_ON_FILESYSTEM, Response.StatusCode.QUOTA_EXCEEDED -> VfsException("The server is out of space", e)
            Response.StatusCode.DIR_NOT_EMPTY -> VfsException("Folder is not empty$n", e)
            else -> VfsException("Server error$n: ${e.message ?: e.statusCode}", e)
        }
    }

    private inline fun <R> sftpCall(name: String, block: () -> R): R = try {
        block()
    } catch (e: SFTPException) {
        throw map(e, name)
    }

    private fun Conn.attrs(abs: String): FileAttributes? {
        val a = sftp.statExistence(abs) ?: return null
        // Follow symlinks so a link to a folder opens like a folder.
        return if (a.type == FileMode.Type.SYMLINK) runCatching { sftp.stat(abs) }.getOrDefault(a) else a
    }

    private fun FileAttributes.toEntry(path: VfsPath): VfsEntry {
        val dir = type == FileMode.Type.DIRECTORY
        return VfsEntry(path, dir, if (dir) 0 else size.coerceAtLeast(0), mtime * 1000L)
    }

    override fun list(dir: VfsPath): List<VfsEntry> {
        val loc = location(dir)
        return withConn(loc) { c ->
            sftpCall(dir.name) {
                c.sftp.ls(c.abs(dir)).filter { it.name != "." && it.name != ".." && '/' !in it.name }.map { info ->
                    val attrs = if (info.attributes.type == FileMode.Type.SYMLINK) c.attrs(info.path) ?: info.attributes else info.attributes
                    attrs.toEntry(dir.child(info.name))
                }
            }
        }
    }

    override fun stat(path: VfsPath): VfsEntry? {
        val loc = location(path)
        return withConn(loc) { c -> sftpCall(path.name) { c.attrs(c.abs(path))?.toEntry(path) } }
    }

    override fun createDirectory(path: VfsPath) {
        val loc = location(path)
        withConn(loc) { c ->
            if (c.sftp.statExistence(c.abs(path)) != null) throw VfsException("already exists: ${path.name}")
            sftpCall(path.name) { c.sftp.mkdir(c.abs(path)) }
        }
    }

    override fun createFile(path: VfsPath) {
        val loc = location(path)
        withConn(loc) { c ->
            sftpCall(path.name) { c.sftp.open(c.abs(path), EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.EXCL)).close() }
        }
    }

    override fun delete(path: VfsPath, recursive: Boolean) {
        if (path.isRoot) throw VfsException("Can't delete the root of a network location")
        val loc = location(path)
        withConn(loc) { c -> deleteIn(c, c.abs(path), path.name, recursive) }
    }

    private fun deleteIn(c: Conn, abs: String, name: String, recursive: Boolean) {
        // lstat: never follow a link into the folder it points at.
        val a = c.sftp.statExistence(abs) ?: return
        sftpCall(name) {
            if (a.type == FileMode.Type.DIRECTORY) {
                if (recursive) {
                    c.sftp.ls(abs).filter { it.name != "." && it.name != ".." }.forEach { deleteIn(c, it.path, it.name, true) }
                }
                c.sftp.rmdir(abs)
            } else {
                c.sftp.rm(abs)
            }
        }
    }

    override fun rename(from: VfsPath, newName: String): VfsPath {
        val parent = from.parent ?: throw VfsException("Can't rename the root of a network location")
        val target = parent.child(newName)
        val loc = location(from)
        withConn(loc) { c ->
            if (c.sftp.statExistence(c.abs(target)) != null) throw VfsException("already exists: $newName")
            sftpCall(from.name) { c.sftp.rename(c.abs(from), c.abs(target)) }
        }
        return target
    }

    override fun renameTo(from: VfsPath, to: VfsPath): Boolean {
        if (!sameLocation(from, to) || from.isRoot) return false
        val loc = location(from)
        return withConn(loc) { c ->
            if (c.sftp.statExistence(c.abs(to)) != null) return@withConn false
            try {
                c.sftp.rename(c.abs(from), c.abs(to))
                true
            } catch (_: SFTPException) {
                false
            }
        }
    }

    override fun openInput(path: VfsPath): InputStream = openInput(path, 0)

    override fun openInput(path: VfsPath, offset: Long): InputStream {
        val loc = location(path)
        val c = acquire(loc)
        try {
            val file = sftpCall(path.name) { c.sftp.open(c.abs(path), EnumSet.of(OpenMode.READ)) }
            val stream = file.ReadAheadRemoteFileInputStream(16, offset.coerceAtLeast(0))
            return CloseHookInputStream(stream) {
                val ok = runCatching { file.close() }.isSuccess
                pool.release(c, ok)
            }
        } catch (e: Exception) {
            pool.release(c, !broken(e))
            throw if (e is IOException) NetErrors.io(loc.host, e) else e
        }
    }

    override fun openOutput(path: VfsPath, append: Boolean): OutputStream {
        val loc = location(path)
        val c = acquire(loc)
        try {
            val modes = if (append) EnumSet.of(OpenMode.WRITE, OpenMode.CREAT) else EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)
            val file = sftpCall(path.name) { c.sftp.open(c.abs(path), modes) }
            val offset = if (append) file.length() else 0L
            val stream = file.RemoteFileOutputStream(offset, 16)
            return CloseHookOutputStream(stream) { failed ->
                val closed = runCatching { file.close() }
                pool.release(c, !failed && closed.isSuccess)
                closed.exceptionOrNull()?.let { throw IOException("Upload of “${path.name}” failed", it) }
            }
        } catch (e: Exception) {
            pool.release(c, !broken(e))
            throw if (e is IOException) NetErrors.io(loc.host, e) else e
        }
    }

    private fun acquire(loc: RemoteLocation): Conn = pool.acquire(loc.id) { connect(loc, registry.secret(loc.id), trustFor(loc)) }

    override fun testConnection(location: RemoteLocation, secret: Secret): RemoteLocation {
        var result = location
        val trust = TrustCheck(location, trustPrompt) { kind, fp -> result = result.withPin(kind, fp) }
        val c = connect(location, secret, trust)
        try {
            sftpCall(c.root) { c.sftp.ls(c.root) }
        } catch (e: IOException) {
            throw NetErrors.io(location.host, e)
        } finally {
            bestEffort { c.sftp.close() }
            bestEffort { c.ssh.disconnect() }
        }
        return result
    }

    override fun disconnect(locationId: String) = pool.evict(locationId)

    override fun close() = pool.close()

    companion object {
        /**
         * Android registers a cut-down Bouncy Castle under the name "BC", which lacks algorithms sshj needs
         * (X25519, Ed25519, ...). Call once at startup on Android to replace it with the full provider.
         */
        fun installFullBouncyCastle() {
            val current = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
            if (current?.javaClass == BouncyCastleProvider::class.java) return
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            Security.addProvider(BouncyCastleProvider())
        }

        /** OpenSSH style `SHA256:<base64>` fingerprint, as `ssh-keygen -lf` prints it. */
        fun fingerprint(key: PublicKey): String {
            val blob = Buffer.PlainBuffer().putPublicKey(key).compactData
            val digest = MessageDigest.getInstance("SHA-256").digest(blob)
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
        }
    }
}
