package dev.strata.files.net

import dev.strata.files.vfs.VfsException
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

enum class TrustKind(val label: String) {
    SSH_HOST_KEY("SSH host key"),
    TLS_CERTIFICATE("certificate"),
}

/** Something the user must confirm: a server identity seen for the first time. */
data class TrustRequest(
    val locationName: String,
    val host: String,
    val port: Int,
    val kind: TrustKind,
    /** Key algorithm (`ssh-ed25519`) or certificate subject. */
    val detail: String,
    val fingerprint: String,
)

/** Asks the user. Called on an IO thread; may block until the user answers. */
fun interface TrustPrompt {
    fun confirm(request: TrustRequest): Boolean

    companion object {
        val REJECT = TrustPrompt { false }
    }
}

/**
 * Decides whether to trust a server identity for one connection: a pinned fingerprint must match exactly;
 * an unknown one is shown to the user; a changed one is refused without asking.
 */
class TrustCheck(
    private val location: RemoteLocation,
    private val prompt: TrustPrompt,
    private val remember: (TrustKind, String) -> Unit,
) {
    private val accepted = mutableSetOf<String>()

    /** Set when the last refusal was because a pinned identity changed or the user declined. */
    @Volatile var failure: VfsException? = null
        private set

    @Synchronized
    fun verify(kind: TrustKind, detail: String, fingerprint: String): Boolean {
        if (fingerprint in accepted) return true
        val pinned = location.pin(kind)
        if (pinned != null) {
            if (pinned == fingerprint) {
                accepted += fingerprint
                return true
            }
            failure = VfsException(
                "The ${kind.label} of ${location.host} has changed. If you expected this, " +
                    "edit the location and forget the saved ${kind.label}.",
            )
            return false
        }
        val ok = prompt.confirm(TrustRequest(location.displayName, location.host, location.effectivePort, kind, detail, fingerprint))
        if (ok) {
            accepted += fingerprint
            remember(kind, fingerprint)
            failure = null
        } else {
            failure = VfsException("Connection cancelled: ${kind.label} not trusted")
        }
        return ok
    }

    fun isAccepted(fingerprint: String): Boolean = synchronized(this) { fingerprint in accepted }
}

object Fingerprints {
    /** `AB:CD:...` SHA-256 of a DER certificate, the form browsers show. */
    fun certificate(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }
}

/**
 * Trusts what the platform trusts; otherwise falls back to [check] (pinned fingerprint or user prompt).
 * This lets a NAS with a self-signed certificate work without turning certificate checks off.
 */
class PinningTrustManager(private val check: TrustCheck) : X509ExtendedTrustManager() {
    private val system: X509TrustManager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        .apply { init(null as KeyStore?) }
        .trustManagers.filterIsInstance<X509TrustManager>().first()

    /** Fingerprint of the last leaf certificate accepted through the fallback, for hostname checks. */
    @Volatile var pinnedLeaf: String? = null
        private set

    private inline fun guarded(chain: Array<X509Certificate>, systemCheck: () -> Unit) {
        try {
            systemCheck()
        } catch (e: CertificateException) {
            val leaf = chain.firstOrNull() ?: throw e
            val fp = Fingerprints.certificate(leaf)
            if (!check.verify(TrustKind.TLS_CERTIFICATE, leaf.subjectX500Principal.name, fp)) throw e
            pinnedLeaf = fp
        }
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
        guarded(chain) { system.checkServerTrusted(chain, authType) }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) = guarded(chain) {
        if (system is X509ExtendedTrustManager) system.checkServerTrusted(chain, authType, socket) else system.checkServerTrusted(chain, authType)
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) = guarded(chain) {
        if (system is X509ExtendedTrustManager) system.checkServerTrusted(chain, authType, engine) else system.checkServerTrusted(chain, authType)
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("client certificates are not accepted")
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) = checkClientTrusted(chain, authType)
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) = checkClientTrusted(chain, authType)
    override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers

    fun sslContext(): SSLContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@PinningTrustManager), null) }
}
