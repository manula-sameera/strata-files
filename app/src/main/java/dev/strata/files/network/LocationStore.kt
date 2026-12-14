package dev.strata.files.network

import android.content.Context
import dev.strata.files.net.FtpSecurity
import dev.strata.files.net.LocationRegistry
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteLocation
import dev.strata.files.net.Secret
import dev.strata.files.net.TrustKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Saved network locations in `files/network_locations.json`. Passwords and keys are stored only as
 * [SecretCipher] blobs; the file is excluded from backups because the Keystore key does not travel.
 * Nothing here is logged.
 */
class LocationStore(context: Context, private val onChanged: (id: String) -> Unit = {}) : LocationRegistry {
    private val file = File(context.filesDir, FILE_NAME)
    private val lock = Any()

    private data class Record(val location: RemoteLocation, val sealedSecret: String?)

    private var records: List<Record> = load()
    private val _locations = MutableStateFlow(records.map { it.location })
    val locations: StateFlow<List<RemoteLocation>> = _locations.asStateFlow()

    override fun location(id: String): RemoteLocation? = synchronized(lock) { records.firstOrNull { it.location.id == id }?.location }

    override fun secret(id: String): Secret {
        val sealed = synchronized(lock) { records.firstOrNull { it.location.id == id }?.sealedSecret } ?: return Secret.NONE
        val plain = SecretCipher.decrypt(sealed, id) ?: return Secret.NONE
        return try {
            val o = JSONObject(String(plain, Charsets.UTF_8))
            Secret(
                password = o.optString("p").takeIf { it.isNotEmpty() }?.toCharArray(),
                privateKey = o.optString("k").takeIf { it.isNotEmpty() },
                passphrase = o.optString("s").takeIf { it.isNotEmpty() }?.toCharArray(),
            )
        } finally {
            plain.fill(0)
        }
    }

    /** True when a password or key is saved for [id] (without decrypting it). */
    fun hasSecret(id: String): Boolean = synchronized(lock) { records.firstOrNull { it.location.id == id }?.sealedSecret != null }

    override fun rememberPin(id: String, kind: TrustKind, fingerprint: String) {
        update(id, notify = false) { it.withPin(kind, fingerprint) }
    }

    fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

    /** Adds or replaces [location]. [secret] null keeps the saved secret; [Secret.NONE] removes it. */
    fun save(location: RemoteLocation, secret: Secret?) {
        val sealed = secret?.let { seal(location.id, it) }
        synchronized(lock) {
            val old = records.firstOrNull { it.location.id == location.id }
            val record = Record(location, if (secret == null) old?.sealedSecret else sealed)
            records = if (old == null) records + record else records.map { if (it.location.id == location.id) record else it }
            persist()
        }
        onChanged(location.id)
    }

    fun delete(id: String) {
        synchronized(lock) {
            records = records.filterNot { it.location.id == id }
            persist()
        }
        onChanged(id)
    }

    fun move(id: String, offset: Int) = synchronized(lock) {
        val i = records.indexOfFirst { it.location.id == id }
        val j = (i + offset).coerceIn(0, records.lastIndex)
        if (i < 0 || i == j) return@synchronized
        records = records.toMutableList().apply { add(j, removeAt(i)) }
        persist()
    }

    private fun update(id: String, notify: Boolean, f: (RemoteLocation) -> RemoteLocation) {
        synchronized(lock) {
            records = records.map { if (it.location.id == id) it.copy(location = f(it.location)) else it }
            persist()
        }
        if (notify) onChanged(id)
    }

    private fun seal(id: String, secret: Secret): String? {
        if (secret.isEmpty && secret.passphrase == null) return null
        val json = JSONObject()
        secret.password?.let { json.put("p", String(it)) }
        secret.privateKey?.let { json.put("k", it) }
        secret.passphrase?.let { json.put("s", String(it)) }
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        return try {
            SecretCipher.encrypt(bytes, id)
        } finally {
            bytes.fill(0)
        }
    }

    /** Call with [lock] held. Writes a temp file and renames it so a crash never leaves half a file. */
    private fun persist() {
        val arr = JSONArray()
        records.forEach { arr.put(toJson(it)) }
        val tmp = File(file.parentFile, "$FILE_NAME.tmp")
        tmp.writeText(JSONObject().put("version", 1).put("locations", arr).toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        _locations.value = records.map { it.location }
    }

    private fun load(): List<Record> = runCatching {
        if (!file.exists()) return emptyList()
        val arr = JSONObject(file.readText()).getJSONArray("locations")
        (0 until arr.length()).mapNotNull { runCatching { fromJson(arr.getJSONObject(it)) }.getOrNull() }
    }.getOrDefault(emptyList())

    private fun toJson(r: Record): JSONObject {
        val l = r.location
        return JSONObject()
            .put("id", l.id).put("protocol", l.protocol.name).put("name", l.displayName)
            .put("host", l.host).put("port", l.port).put("path", l.path)
            .put("user", l.username).put("domain", l.domain)
            .put("ftpSecurity", l.ftpSecurity.name).put("ftpPassive", l.ftpPassive).put("ftpEncoding", l.ftpEncoding)
            .put("https", l.webdavHttps).put("s3Region", l.s3Region).put("s3PathStyle", l.s3PathStyle)
            .putOpt("hostKey", l.sshHostKey).putOpt("cert", l.tlsCertificate)
            .putOpt("secret", r.sealedSecret)
    }

    private fun fromJson(o: JSONObject) = Record(
        RemoteLocation(
            id = o.getString("id"),
            protocol = Protocol.valueOf(o.getString("protocol")),
            displayName = o.optString("name"),
            host = o.getString("host"),
            port = o.optInt("port"),
            path = o.optString("path"),
            username = o.optString("user"),
            domain = o.optString("domain"),
            ftpSecurity = runCatching { FtpSecurity.valueOf(o.optString("ftpSecurity")) }.getOrDefault(FtpSecurity.NONE),
            ftpPassive = o.optBoolean("ftpPassive", true),
            ftpEncoding = o.optString("ftpEncoding", "UTF-8"),
            webdavHttps = o.optBoolean("https", true),
            s3Region = o.optString("s3Region", "us-east-1"),
            s3PathStyle = o.optBoolean("s3PathStyle", false),
            sshHostKey = o.optString("hostKey").takeIf { it.isNotEmpty() },
            tlsCertificate = o.optString("cert").takeIf { it.isNotEmpty() },
        ),
        o.optString("secret").takeIf { it.isNotEmpty() },
    )

    companion object {
        const val FILE_NAME = "network_locations.json"
    }
}
