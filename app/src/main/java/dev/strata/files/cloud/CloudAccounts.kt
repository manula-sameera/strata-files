package dev.strata.files.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.strata.files.BuildConfig
import dev.strata.files.net.cloud.BoxApi
import dev.strata.files.net.cloud.CloudApi
import dev.strata.files.net.cloud.CloudProvider
import dev.strata.files.net.cloud.DropboxApi
import dev.strata.files.net.cloud.GoogleDriveApi
import dev.strata.files.net.cloud.OneDriveApi
import dev.strata.files.net.cloud.Quota
import dev.strata.files.net.cloud.TokenSource
import dev.strata.files.network.SecretCipher
import dev.strata.files.vfs.VfsException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ClientAuthentication
import net.openid.appauth.ClientSecretPost
import net.openid.appauth.NoClientAuthentication
import net.openid.appauth.ResponseTypeValues
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One OAuth app registration. Empty [clientId] means the build was made without one (see docs/CLOUD.md). */
data class OAuthConfig(
    val provider: CloudProvider,
    val clientId: String,
    val authEndpoint: String,
    val tokenEndpoint: String,
    val scopes: List<String>,
    val redirect: String = REDIRECT,
    val clientSecret: String? = null,
    val extraParams: Map<String, String> = emptyMap(),
) {
    val available: Boolean get() = clientId.isNotBlank()

    companion object {
        const val REDIRECT = "dev.strata.files:/oauth2redirect"

        fun of(p: CloudProvider): OAuthConfig = when (p) {
            CloudProvider.GOOGLE_DRIVE -> OAuthConfig(
                p, BuildConfig.GOOGLE_CLIENT_ID,
                "https://accounts.google.com/o/oauth2/v2/auth", "https://oauth2.googleapis.com/token",
                listOf("https://www.googleapis.com/auth/drive"),
            )
            CloudProvider.ONEDRIVE -> OAuthConfig(
                p, BuildConfig.MICROSOFT_CLIENT_ID,
                "https://login.microsoftonline.com/common/oauth2/v2.0/authorize", "https://login.microsoftonline.com/common/oauth2/v2.0/token",
                listOf("offline_access", "Files.ReadWrite.All", "User.Read"),
            )
            CloudProvider.DROPBOX -> OAuthConfig(
                p, BuildConfig.DROPBOX_APP_KEY,
                "https://www.dropbox.com/oauth2/authorize", "https://api.dropboxapi.com/oauth2/token",
                emptyList(), extraParams = mapOf("token_access_type" to "offline"),
            )
            CloudProvider.BOX -> OAuthConfig(
                p, BuildConfig.BOX_CLIENT_ID,
                "https://account.box.com/api/oauth2/authorize", "https://api.box.com/oauth2/token",
                emptyList(), clientSecret = BuildConfig.BOX_CLIENT_SECRET.ifBlank { null },
            )
        }
    }
}

data class CloudAccount(val id: String, val provider: CloudProvider, val label: String, val quota: Quota? = null)

/**
 * Connected cloud accounts. Sign-in uses AppAuth (authorization code + PKCE in the browser), so the app never sees
 * passwords. Each account's AuthState (tokens) is sealed with the Keystore key from [SecretCipher], bound to the
 * account id; the account list itself holds no secrets.
 */
class CloudAccounts(private val context: Context) {
    private val file = File(context.filesDir, "cloud-accounts.json")
    private val lock = Any()
    private val states = ConcurrentHashMap<String, AuthState>()
    private val apis = ConcurrentHashMap<String, CloudApi>()
    private val service by lazy { AuthorizationService(context) }

    private val _accounts = MutableStateFlow(load())
    val accounts: StateFlow<List<CloudAccount>> = _accounts.asStateFlow()

    fun label(id: String): String? = _accounts.value.firstOrNull { it.id == id }?.label

    // ---- sign-in ----

    fun signInIntent(provider: CloudProvider): Intent {
        val cfg = OAuthConfig.of(provider)
        if (!cfg.available) throw VfsException("${provider.label} isn't set up in this build")
        val serviceConfig = AuthorizationServiceConfiguration(Uri.parse(cfg.authEndpoint), Uri.parse(cfg.tokenEndpoint))
        val request = AuthorizationRequest.Builder(serviceConfig, cfg.clientId, ResponseTypeValues.CODE, Uri.parse(cfg.redirect))
            .apply { if (cfg.scopes.isNotEmpty()) setScopes(cfg.scopes) }
            .setAdditionalParameters(cfg.extraParams + if (provider == CloudProvider.GOOGLE_DRIVE) mapOf("access_type" to "offline", "prompt" to "consent") else emptyMap())
            .build()
        return service.getAuthorizationRequestIntent(request)
    }

    /** Finishes sign-in from the browser's redirect; returns the new account. */
    suspend fun completeSignIn(provider: CloudProvider, data: Intent): CloudAccount {
        val response = AuthorizationResponse.fromIntent(data)
        val ex = AuthorizationException.fromIntent(data)
        if (response == null) throw VfsException(ex?.errorDescription ?: ex?.error ?: "Sign-in was cancelled")
        val state = AuthState(response, ex)
        val cfg = OAuthConfig.of(provider)
        val tokenResponse = suspendCancellableCoroutine { cont ->
            service.performTokenRequest(response.createTokenExchangeRequest(), clientAuth(cfg)) { tr, e ->
                if (tr != null) cont.resume(tr) else cont.resumeWithException(VfsException(e?.errorDescription ?: "Sign-in failed"))
            }
        }
        state.update(tokenResponse, null)
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val sameKind = _accounts.value.count { it.provider == provider }
        val account = CloudAccount(id, provider, if (sameKind == 0) provider.label else "${provider.label} ${sameKind + 1}")
        states[id] = state
        synchronized(lock) {
            _accounts.value = _accounts.value + account
            persist()
        }
        return account
    }

    fun rename(id: String, label: String) = synchronized(lock) {
        _accounts.value = _accounts.value.map { if (it.id == id) it.copy(label = label.trim().ifEmpty { it.label }) else it }
        persist()
    }

    /** Forgets the account and its tokens on this device (the cloud service still lists the app until revoked there). */
    fun disconnect(id: String) = synchronized(lock) {
        _accounts.value = _accounts.value.filterNot { it.id == id }
        states.remove(id)
        apis.remove(id)
        persist()
    }

    /** Refreshes the quota shown on the Cloud screen. Blocking: call on IO. */
    fun refreshQuota(id: String) {
        val q = runCatching { api(id)?.quota() }.getOrNull() ?: return
        synchronized(lock) {
            _accounts.value = _accounts.value.map { if (it.id == id) it.copy(quota = q) else it }
        }
    }

    // ---- API access ----

    fun api(id: String): CloudApi? {
        apis[id]?.let { return it }
        val account = _accounts.value.firstOrNull { it.id == id } ?: return null
        val tokens = AccountTokens(id, OAuthConfig.of(account.provider))
        val api = when (account.provider) {
            CloudProvider.GOOGLE_DRIVE -> GoogleDriveApi(tokens)
            CloudProvider.ONEDRIVE -> OneDriveApi(tokens)
            CloudProvider.DROPBOX -> DropboxApi(tokens)
            CloudProvider.BOX -> BoxApi(tokens)
        }
        apis[id] = api
        return api
    }

    private fun clientAuth(cfg: OAuthConfig): ClientAuthentication = cfg.clientSecret?.let { ClientSecretPost(it) } ?: NoClientAuthentication.INSTANCE

    /** Fresh access tokens through AppAuth; blocks the calling (IO) thread while a refresh runs. */
    private inner class AccountTokens(private val id: String, private val cfg: OAuthConfig) : TokenSource {
        override fun token(): String = fresh(force = false)
        override fun refresh(): String = fresh(force = true)

        private fun fresh(force: Boolean): String {
            val state = authState(id) ?: throw VfsException("Sign in to this cloud account again")
            if (force) state.needsTokenRefresh = true
            val latch = CountDownLatch(1)
            var token: String? = null
            var error: AuthorizationException? = null
            state.performActionWithFreshTokens(service, clientAuth(cfg)) { access, _, ex ->
                token = access
                error = ex
                latch.countDown()
            }
            if (!latch.await(30, TimeUnit.SECONDS)) throw VfsException("The cloud service took too long to answer")
            saveState(id, state)
            return token ?: throw VfsException(if (error?.type == AuthorizationException.TYPE_OAUTH_TOKEN_ERROR) "Sign-in expired; reconnect the account" else "Can't reach the cloud service")
        }
    }

    // ---- storage ----

    private fun authState(id: String): AuthState? = states[id] ?: synchronized(lock) {
        val sealed = loadSealed()[id] ?: return null
        val json = SecretCipher.decrypt(sealed, "cloud:$id")?.toString(Charsets.UTF_8) ?: return null
        runCatching { AuthState.jsonDeserialize(json) }.getOrNull()?.also { states[id] = it }
    }

    private fun saveState(id: String, state: AuthState) {
        states[id] = state
        synchronized(lock) { persist() }
    }

    private fun loadSealed(): Map<String, String> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).associate { i -> arr.getJSONObject(i).let { it.getString("id") to it.optString("state") } }
            .filterValues { it.isNotEmpty() }
    }.getOrDefault(emptyMap())

    /** Call with [lock] held. Tokens are re-sealed from memory, or kept sealed as loaded. */
    private fun persist() {
        val previous = loadSealed()
        val arr = JSONArray()
        _accounts.value.forEach { a ->
            val sealed = states[a.id]?.let { SecretCipher.encrypt(it.jsonSerializeString().toByteArray(), "cloud:${a.id}") } ?: previous[a.id]
            arr.put(JSONObject().put("id", a.id).put("provider", a.provider.name).put("label", a.label).put("state", sealed))
        }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
    }

    private fun load(): List<CloudAccount> = runCatching {
        val arr = JSONArray(file.readText())
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            CloudAccount(o.getString("id"), CloudProvider.valueOf(o.getString("provider")), o.getString("label"))
        }
    }.getOrDefault(emptyList())
}
