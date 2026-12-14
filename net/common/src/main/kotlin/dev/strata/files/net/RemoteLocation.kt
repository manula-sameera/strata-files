package dev.strata.files.net

import dev.strata.files.vfs.VfsPath

/** Network protocols Strata Files can browse. [scheme] is the [VfsPath.scheme] its paths use. */
enum class Protocol(val scheme: String, val defaultPort: Int, val label: String) {
    SMB("smb", 445, "SMB"),
    FTP("ftp", 21, "FTP"),
    SFTP("sftp", 22, "SFTP"),
    WEBDAV("webdav", 443, "WebDAV"),
    S3("s3", 443, "S3"),
    ;

    companion object {
        fun ofScheme(scheme: String): Protocol? = entries.firstOrNull { it.scheme == scheme }
    }
}

/** TLS for FTP: none, explicit (AUTH TLS on the normal port) or implicit (TLS from the first byte, usually port 990). */
enum class FtpSecurity { NONE, EXPLICIT, IMPLICIT }

/**
 * A saved server. Paths on it are `VfsPath(protocol.scheme, id, path)`: the authority is this [id], never
 * a user name or password, and `/` is the location's root folder ([path] on the server).
 *
 * Secrets live apart from this record; a [LocationRegistry] hands them out when a connection is opened.
 */
data class RemoteLocation(
    val id: String,
    val protocol: Protocol,
    val displayName: String,
    val host: String,
    /** 0 means the protocol's default port. */
    val port: Int = 0,
    /**
     * Root folder on the server. FTP/SFTP: blank means the login folder. SMB: `share` or `share/folder`,
     * blank shows the list of shares. WebDAV: the URL path of the DAV endpoint, e.g. `/remote.php/dav/files/me`.
     */
    val path: String = "",
    /** Blank means anonymous (FTP) or guest (SMB). */
    val username: String = "",
    /** SMB / Windows domain or workgroup; usually blank. */
    val domain: String = "",
    val ftpSecurity: FtpSecurity = FtpSecurity.NONE,
    val ftpPassive: Boolean = true,
    /** FTP control connection character set. */
    val ftpEncoding: String = "UTF-8",
    /** HTTPS for WebDAV and S3 (plain HTTP only for servers on the local network). */
    val webdavHttps: Boolean = true,
    /** S3 signing region, e.g. `us-east-1`; `auto` for Cloudflare R2. */
    val s3Region: String = "us-east-1",
    /** S3 path-style addresses (`host/bucket/key`) instead of `bucket.host/key`; MinIO and most self-hosted servers. */
    val s3PathStyle: Boolean = false,
    /** Pinned SSH host key fingerprint (`SHA256:...`), set once the user accepts it. */
    val sshHostKey: String? = null,
    /** Pinned TLS certificate fingerprint for a certificate the system does not trust (self-signed NAS). */
    val tlsCertificate: String? = null,
) {
    val effectivePort: Int get() = when {
        port in 1..65535 -> port
        protocol == Protocol.FTP && ftpSecurity == FtpSecurity.IMPLICIT -> 990
        (protocol == Protocol.WEBDAV || protocol == Protocol.S3) && !webdavHttps -> 80
        else -> protocol.defaultPort
    }

    val root: VfsPath get() = VfsPath(protocol.scheme, id, "/")

    fun pin(kind: TrustKind): String? = when (kind) {
        TrustKind.SSH_HOST_KEY -> sshHostKey
        TrustKind.TLS_CERTIFICATE -> tlsCertificate
    }

    fun withPin(kind: TrustKind, fingerprint: String?): RemoteLocation = when (kind) {
        TrustKind.SSH_HOST_KEY -> copy(sshHostKey = fingerprint)
        TrustKind.TLS_CERTIFICATE -> copy(tlsCertificate = fingerprint)
    }

    /** Plain description without secrets, e.g. `sftp alice@nas.local:22`. */
    override fun toString(): String =
        "${protocol.scheme} ${if (username.isBlank()) "" else "$username@"}$host:$effectivePort ($id)"
}

/** Secrets for one location. Callers should [clear] them once a connection is open. */
class Secret(
    val password: CharArray? = null,
    /** PEM / OpenSSH private key text for SFTP. */
    val privateKey: String? = null,
    val passphrase: CharArray? = null,
) {
    val isEmpty: Boolean get() = (password == null || password.isEmpty()) && privateKey.isNullOrBlank()

    fun clear() {
        password?.fill('\u0000')
        passphrase?.fill('\u0000')
    }

    override fun toString(): String = "Secret(***)"

    companion object {
        val NONE = Secret()
    }
}

/** Supplied by the app: saved locations and their decrypted secrets. */
interface LocationRegistry {
    fun location(id: String): RemoteLocation?

    /** A fresh copy each call; the provider clears it after use. */
    fun secret(id: String): Secret

    /** Called when the user accepts a server's host key or certificate. */
    fun rememberPin(id: String, kind: TrustKind, fingerprint: String)
}
