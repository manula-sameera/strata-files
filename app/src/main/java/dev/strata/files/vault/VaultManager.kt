package dev.strata.files.vault

import android.content.Context
import androidx.core.content.edit
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A vault Strata knows about: a name and the folder that holds it. No key or password is ever kept here. */
data class VaultInfo(val id: String, val name: String, val root: VfsPath) {
    val path: VfsPath get() = VfsPath(VaultFileSystem.SCHEME, id, "/")
}

/**
 * The vaults list (SharedPreferences, names and folders only) and their locked or unlocked state. Unlocking mounts
 * the vault's keys in [fs]; locking wipes them and deletes decrypted copies from the cache. Every vault locks when
 * the app lock locks and after [AUTO_LOCK_MS] with the app in the background.
 */
class VaultManager(
    private val context: Context,
    private val vfs: Vfs,
    val fs: VaultFileSystem,
    private val scope: CoroutineScope,
    visible: StateFlow<Boolean>,
    appLocked: StateFlow<Boolean>,
) {
    private val prefs = context.getSharedPreferences("vaults", Context.MODE_PRIVATE)
    private val _vaults = MutableStateFlow(load())
    val vaults: StateFlow<List<VaultInfo>> = _vaults.asStateFlow()
    private val _open = MutableStateFlow<Set<String>>(emptySet())
    val open: StateFlow<Set<String>> = _open.asStateFlow()
    private var timer: Job? = null

    init {
        scope.launch { appLocked.collect { if (it) lockAll() } }
        scope.launch {
            visible.collect { shown ->
                timer?.cancel()
                if (!shown && _open.value.isNotEmpty()) timer = scope.launch { delay(AUTO_LOCK_MS); lockAll() }
            }
        }
    }

    fun vault(id: String) = _vaults.value.firstOrNull { it.id == id }

    /** Creates `<name>.vault` in [parent] and opens it. Blocking; [password] is cleared afterwards. */
    fun create(name: String, parent: VfsPath, password: CharArray): VaultInfo {
        val clean = name.trim()
        if (clean.isEmpty() || '/' in clean) throw VfsException("Choose a name for the vault")
        val root = parent.child("$clean.vault")
        try {
            val keys = VaultFormat.create(vfs.provider(root), root, password)
            val info = VaultInfo(newId(), clean, root)
            save(_vaults.value + info)
            fs.mount(info.id, root, keys)
            _open.update { it + info.id }
            return info
        } finally {
            password.fill('\u0000')
        }
    }

    /** Adds a vault folder made elsewhere (another phone, a backup) after checking the password. */
    fun add(root: VfsPath, password: CharArray): VaultInfo {
        _vaults.value.firstOrNull { it.root == root }?.let { unlock(it.id, password); return it }
        try {
            val keys = VaultFormat.open(vfs.provider(root), root, password)
            val info = VaultInfo(newId(), root.name.removeSuffix(".vault"), root)
            save(_vaults.value + info)
            fs.mount(info.id, root, keys)
            _open.update { it + info.id }
            return info
        } finally {
            password.fill('\u0000')
        }
    }

    /** Blocking (key derivation takes a moment). Throws WrongPasswordException for a wrong password. */
    fun unlock(id: String, password: CharArray) {
        val info = vault(id) ?: throw VfsException("Vault not found")
        try {
            fs.mount(id, info.root, VaultFormat.open(vfs.provider(info.root), info.root, password))
            _open.update { it + id }
        } finally {
            password.fill('\u0000')
        }
    }

    fun changePassword(id: String, old: CharArray, new: CharArray) {
        val info = vault(id) ?: throw VfsException("Vault not found")
        try {
            VaultFormat.changePassword(vfs.provider(info.root), info.root, old, new)
        } finally {
            old.fill('\u0000'); new.fill('\u0000')
        }
    }

    fun lock(id: String) {
        fs.lock(id)
        _open.update { it - id }
        if (_open.value.isEmpty()) clearPlainCopies()
    }

    fun lockAll() {
        fs.lockAll()
        _open.value = emptySet()
        clearPlainCopies()
    }

    /** Forgets the vault; its folder and files stay where they are. */
    fun remove(id: String) {
        lock(id)
        save(_vaults.value.filterNot { it.id == id })
    }

    fun rename(id: String, name: String) {
        val clean = name.trim().ifEmpty { return }
        save(_vaults.value.map { if (it.id == id) it.copy(name = clean) else it })
    }

    /** Decrypted copies made to open vault files in viewers and other apps. */
    private fun clearPlainCopies() {
        for (dir in PLAIN_COPY_DIRS) File(context.cacheDir, dir).deleteRecursively()
    }

    private fun newId() = "v" + UUID.randomUUID().toString().replace("-", "").take(10)

    private fun save(list: List<VaultInfo>) {
        _vaults.value = list
        prefs.edit {
            putString("list", JSONArray(list.map { JSONObject().put("id", it.id).put("name", it.name).put("root", it.root.toString()) }).toString())
        }
    }

    private fun load(): List<VaultInfo> = runCatching {
        val a = JSONArray(prefs.getString("list", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            VaultInfo(o.getString("id"), o.getString("name"), VfsPath.parse(o.getString("root")))
        }
    }.getOrDefault(emptyList())

    companion object {
        const val AUTO_LOCK_MS = 5 * 60_000L
        /** Cache folders that may hold decrypted copies of vault files. */
        val PLAIN_COPY_DIRS = listOf("remote-open", "archive-preview")
    }
}
