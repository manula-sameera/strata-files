package dev.strata.files.server.ftp

import org.apache.ftpserver.ConnectionConfigFactory
import org.apache.ftpserver.DataConnectionConfigurationFactory
import org.apache.ftpserver.FtpServer
import org.apache.ftpserver.FtpServerFactory
import org.apache.ftpserver.filesystem.nativefs.NativeFileSystemFactory
import org.apache.ftpserver.ftplet.Authority
import org.apache.ftpserver.ftplet.DefaultFtplet
import org.apache.ftpserver.ftplet.FtpRequest
import org.apache.ftpserver.ftplet.FtpSession
import org.apache.ftpserver.ftplet.FtpletResult
import org.apache.ftpserver.listener.ListenerFactory
import org.apache.ftpserver.usermanager.ClearTextPasswordEncryptor
import org.apache.ftpserver.usermanager.PropertiesUserManagerFactory
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.ConcurrentLoginPermission
import org.apache.ftpserver.usermanager.impl.WritePermission
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Everything the FTP server needs; nothing has a permissive default. */
data class FtpServerConfig(
    /** The Wi-Fi / hotspot address to listen on. Never the wildcard address. */
    val bindAddress: InetAddress,
    /** Folder clients see as `/`. */
    val root: File,
    /** Per-session password, from [DeviceFtpServer.newPassword]. */
    val password: String,
    val user: String = "strata",
    val writable: Boolean = false,
    /** 0 picks a free port at random. */
    val port: Int = 0,
    /** Seconds before an idle client is disconnected. */
    val clientIdleSeconds: Int = 300,
) {
    init {
        require(!bindAddress.isAnyLocalAddress) { "bind to one interface, not all of them" }
        require(password.length >= 8) { "password too short" }
    }

    override fun toString() = "FtpServerConfig(${bindAddress.hostAddress}:$port, root=${root.name}, writable=$writable)"
}

/**
 * The phone's FTP server (Apache FtpServer), locked down per docs/SECURITY.md: one user with a random
 * per-session password, no anonymous login, one interface, one folder, read-only unless enabled, and
 * active-mode data connections only back to the client's own address.
 */
class DeviceFtpServer(private val config: FtpServerConfig) {
    private var server: FtpServer? = null
    private val sessions = AtomicInteger(0)
    private val clientAddresses = java.util.concurrent.ConcurrentHashMap<FtpSession, String>()
    private val lastActivity = AtomicLong(System.currentTimeMillis())

    /** The port actually listened on, once started. */
    var port: Int = 0
        private set

    val connectedClients: Int get() = sessions.get()
    /** IP addresses of the clients connected now. */
    val clients: List<String> get() = clientAddresses.values.toList()
    val lastActivityMillis: Long get() = lastActivity.get()
    val isRunning: Boolean get() = server?.isStopped == false

    @Synchronized
    fun start(): Int {
        check(server == null) { "already started" }
        if (!config.root.isDirectory) throw IOException("Shared folder not found")
        val chosenPort = if (config.port != 0) config.port else freePort(config.bindAddress)
        val factory = FtpServerFactory()
        factory.addListener(
            "default",
            ListenerFactory().apply {
                serverAddress = config.bindAddress.hostAddress
                port = chosenPort
                idleTimeout = config.clientIdleSeconds
                dataConnectionConfiguration = DataConnectionConfigurationFactory().apply {
                    passiveAddress = config.bindAddress.hostAddress
                    passiveExternalAddress = config.bindAddress.hostAddress
                    // Active mode may only connect back to the client that asked (no FTP bounce).
                    isActiveIpCheck = true
                    isActiveEnabled = true
                }.createDataConnectionConfiguration()
            }.createListener(),
        )
        factory.connectionConfig = ConnectionConfigFactory().apply {
            isAnonymousLoginEnabled = false
            maxLoginFailures = 3
            loginFailureDelay = 1500
            maxLogins = 8
            maxThreads = 8
        }.createConnectionConfig()
        val users = PropertiesUserManagerFactory().apply { passwordEncryptor = ClearTextPasswordEncryptor() }.createUserManager()
        val authorities = mutableListOf<Authority>(ConcurrentLoginPermission(8, 8))
        if (config.writable) authorities += WritePermission()
        users.save(BaseUser().apply {
            name = config.user
            password = config.password
            homeDirectory = config.root.absolutePath
            enabled = true
            maxIdleTime = config.clientIdleSeconds
            this.authorities = authorities
        })
        factory.userManager = users
        factory.fileSystem = NativeFileSystemFactory().apply { isCreateHome = false }
        // Mutable: FtpServer clears this map when it stops.
        factory.ftplets = linkedMapOf<String, org.apache.ftpserver.ftplet.Ftplet>("activity" to ActivityFtplet())
        val s = factory.createServer()
        s.start()
        server = s
        port = chosenPort
        lastActivity.set(System.currentTimeMillis())
        return chosenPort
    }

    @Synchronized
    fun stop() {
        server?.stop()
        server = null
        sessions.set(0)
        clientAddresses.clear()
    }

    /** Counts sessions and records activity for the idle timeout. (DefaultFtplet returns null: never call super.) */
    private inner class ActivityFtplet : DefaultFtplet() {
        override fun onConnect(session: FtpSession): FtpletResult {
            sessions.incrementAndGet()
            session.clientAddress?.address?.hostAddress?.let { clientAddresses[session] = it }
            touch()
            return FtpletResult.DEFAULT
        }

        override fun onDisconnect(session: FtpSession): FtpletResult {
            sessions.updateAndGet { (it - 1).coerceAtLeast(0) }
            clientAddresses.remove(session)
            touch()
            return FtpletResult.DEFAULT
        }

        override fun beforeCommand(session: FtpSession, request: FtpRequest): FtpletResult {
            touch()
            return FtpletResult.DEFAULT
        }

        private fun touch() = lastActivity.set(System.currentTimeMillis())
    }

    companion object {
        private val random = SecureRandom()
        private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789" // no 0/O, 1/I/L

        /** `K7Q-4MZ-92X-PT3`: 12 random characters (about 59 bits), easy to read out and type. */
        fun newPassword(): String = (0 until 4).joinToString("-") {
            (0 until 3).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
        }

        private fun freePort(address: InetAddress): Int = ServerSocket(0, 1, address).use { it.localPort }
    }
}
