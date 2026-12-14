package dev.strata.files.security

import android.app.KeyguardManager
import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/** App lock choices. Kept in plain SharedPreferences so the first frame after a cold start already knows them. */
data class AppLockConfig(
    val enabled: Boolean = false,
    /** How long the app may be in the background before it locks again; 0 locks as soon as it leaves. */
    val delaySeconds: Int = 60,
    /** Hide the app's content in the recent apps screen (on Android 12 and older this also blocks screenshots). */
    val hideInRecents: Boolean = true,
    /** Also ask when other apps open Strata to pick or save files. */
    val lockPickers: Boolean = true,
) {
    companion object {
        val DELAYS = listOf(0, 30, 60, 300)
    }
}

/**
 * Locks the app behind the phone's screen lock (fingerprint, face, PIN, pattern or password) when it opens and
 * after [AppLockConfig.delaySeconds] in the background. Nothing secret is stored: unlocking is the system's job.
 */
class AppLock(context: Context, visible: StateFlow<Boolean>, scope: CoroutineScope) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("app_lock", Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(read())
    val config: StateFlow<AppLockConfig> = _config.asStateFlow()

    private val _locked = MutableStateFlow(_config.value.enabled && canLock())
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /** Set while the system's unlock screen is up: it hides our activity, which must not count as leaving. */
    @Volatile var authenticating = false

    private var hiddenAt = 0L

    init {
        visible.onEach { shown ->
            val c = _config.value
            if (!c.enabled || authenticating) return@onEach
            if (!shown) {
                hiddenAt = SystemClock.elapsedRealtime()
                if (c.delaySeconds == 0) _locked.value = true
            } else if (hiddenAt > 0 && SystemClock.elapsedRealtime() - hiddenAt >= c.delaySeconds * 1000L) {
                _locked.value = true
            }
        }.launchIn(scope)
    }

    /** True when the phone has a secure screen lock; without one there is nothing to unlock with. */
    fun canLock(): Boolean = app.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    fun unlock() {
        hiddenAt = 0
        _locked.value = false
    }

    fun update(transform: (AppLockConfig) -> AppLockConfig) {
        val next = transform(_config.value)
        prefs.edit {
            putBoolean("enabled", next.enabled)
            putInt("delay", next.delaySeconds)
            putBoolean("hide_recents", next.hideInRecents)
            putBoolean("lock_pickers", next.lockPickers)
        }
        _config.value = next
        if (!next.enabled) _locked.value = false
    }

    private fun read() = AppLockConfig(
        enabled = prefs.getBoolean("enabled", false),
        delaySeconds = prefs.getInt("delay", 60).takeIf { it in AppLockConfig.DELAYS } ?: 60,
        hideInRecents = prefs.getBoolean("hide_recents", true),
        lockPickers = prefs.getBoolean("lock_pickers", true),
    )
}
