package dev.strata.files.badges

/** Well-known top-level folders that get a system glyph. */
enum class SystemFolder { DCIM, DOWNLOAD, PICTURES, MOVIES, MUSIC, RINGTONES, ALARMS, NOTIFICATIONS, PODCASTS, AUDIOBOOKS, RECORDINGS, DOCUMENTS, ANDROID }

sealed interface FolderBadge {
    data class System(val folder: SystemFolder) : FolderBadge
    data class App(val packageName: String) : FolderBadge
}

/** Our own short list: lower-case folder name to package. Used only when the package is installed. */
val KNOWN_APP_FOLDERS: Map<String, String> = mapOf(
    "whatsapp" to "com.whatsapp",
    "telegram" to "org.telegram.messenger",
    "viber" to "com.viber.voip",
    "snapchat" to "com.snapchat.android",
    "kindle" to "com.amazon.kindle",
    "instagram" to "com.instagram.android",
    "signal" to "org.thoughtcrime.securesms",
    "shareit" to "com.lenovo.anyshare.gps",
)

private val GENERIC_SEGMENTS = setOf("com", "org", "net", "android", "app", "apps", "mobile")

private fun normalize(name: String): String =
    name.lowercase().filterNot { it == ' ' || it == '-' || it == '_' }

/** Installed packages with their labels. */
class AppIndex(
    private val labels: Map<String, String>,
    /** Preinstalled packages: still installed, but never matched by folder name. */
    private val systemPackages: Set<String> = emptySet(),
) {
    private val named: Map<String, String> = labels.filterKeys { it !in systemPackages }

    // First package (alphabetical) wins on duplicate labels.
    private val byLabel: Map<String, String> = LinkedHashMap<String, String>().also { out ->
        named.entries.sortedBy { it.key }.forEach { out.putIfAbsent(normalize(it.value), it.key) }
        out.remove("")
    }
    private val bySegment: Map<String, String> = LinkedHashMap<String, String>().also { out ->
        named.keys.sorted().forEach { pkg ->
            pkg.split('.').map(::normalize)
                .filter { it.isNotEmpty() && it !in GENERIC_SEGMENTS }
                .forEach { out.putIfAbsent(it, pkg) }
        }
    }

    fun has(pkg: String): Boolean = pkg in labels

    fun byName(folderName: String): String? {
        val n = normalize(folderName)
        if (n.isEmpty()) return null
        return byLabel[n] ?: bySegment[n]
    }
}

fun resolveBadge(path: String, storageRoot: String, apps: AppIndex, overrides: Map<String, String>): FolderBadge? {
    val root = storageRoot.trimEnd('/')
    val p = path.trimEnd('/')
    overrides[p]?.let { if (apps.has(it)) return FolderBadge.App(it) }
    if (!p.startsWith("$root/")) return null
    val parts = p.substring(root.length + 1).split('/')
    if (parts.size == 3 && parts[0].equals("Android", true) && parts[1].lowercase() in ANDROID_APP_DIRS && apps.has(parts[2])) {
        return FolderBadge.App(parts[2])
    }
    if (parts.size != 1) return null
    val name = parts[0]
    SystemFolder.entries.firstOrNull { it.name.equals(name, true) }?.let { return FolderBadge.System(it) }
    apps.byName(name)?.let { return FolderBadge.App(it) }
    KNOWN_APP_FOLDERS[normalize(name)]?.let { if (apps.has(it)) return FolderBadge.App(it) }
    return null
}

private val ANDROID_APP_DIRS = setOf("data", "media", "obb")
