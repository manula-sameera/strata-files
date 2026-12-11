package dev.strata.files.badges

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderBadgesTest {
    private val root = "/storage/emulated/0"
    private val apps = AppIndex(
        mapOf(
            "org.telegram.messenger" to "Telegram",
            "com.example.biz" to "Business",
            "com.example.notes" to "Notes",
            "com.lenovo.anyshare.gps" to "SHAREit",
        ),
    )

    private fun resolve(path: String, overrides: Map<String, String> = emptyMap(), index: AppIndex = apps) =
        resolveBadge(path, root, index, overrides)

    @Test fun systemFolderUnderRoot() {
        assertEquals(FolderBadge.System(SystemFolder.DCIM), resolve("$root/DCIM"))
        assertEquals(FolderBadge.System(SystemFolder.DOWNLOAD), resolve("$root/download"))
    }

    @Test fun systemNameDeeperIsNull() {
        assertNull(resolve("$root/Photos/Dcim"))
    }

    @Test fun androidDataInstalledPackage() {
        assertEquals(
            FolderBadge.App("org.telegram.messenger"),
            resolve("$root/Android/data/org.telegram.messenger"),
        )
        assertEquals(
            FolderBadge.App("org.telegram.messenger"),
            resolve("$root/Android/media/org.telegram.messenger"),
        )
    }

    @Test fun androidDataMissingPackageIsNull() {
        assertNull(resolve("$root/Android/data/org.telegram.messenger", index = AppIndex(emptyMap())))
    }

    @Test fun rootChildMatchesLabel() {
        assertEquals(FolderBadge.App("org.telegram.messenger"), resolve("$root/Telegram"))
        assertEquals(FolderBadge.App("com.example.notes"), resolve("$root/notes"))
        assertEquals(FolderBadge.App("com.lenovo.anyshare.gps"), resolve("$root/SHARE-it"))
    }

    @Test fun packageSegmentSkipsGenericWords() {
        assertNull(AppIndex(mapOf("com.foo.app" to "Zed")).byName("app"))
        assertNull(AppIndex(mapOf("com.foo.app" to "Zed")).byName("com"))
        assertEquals("com.foo.app", AppIndex(mapOf("com.foo.app" to "Zed")).byName("foo"))
    }

    @Test fun uninstalledKnownAppIsNull() {
        assertNull(resolve("$root/WhatsApp"))
    }

    @Test fun knownAppFolderWhenInstalled() {
        val index = AppIndex(mapOf("com.whatsapp" to "Chat"))
        assertEquals(FolderBadge.App("com.whatsapp"), resolve("$root/WhatsApp", index = index))
    }

    @Test fun overrideBeatsSystemName() {
        assertEquals(
            FolderBadge.App("com.example.notes"),
            resolve("$root/DCIM", overrides = mapOf("$root/DCIM" to "com.example.notes")),
        )
    }

    @Test fun overrideToUninstalledIsIgnored() {
        assertEquals(
            FolderBadge.System(SystemFolder.DCIM),
            resolve("$root/DCIM", overrides = mapOf("$root/DCIM" to "com.gone")),
        )
    }

    @Test fun systemPackagesIgnoredByName() {
        val index = AppIndex(
            mapOf("com.android.providers.downloads" to "Downloads", "org.telegram.messenger" to "Telegram"),
            setOf("com.android.providers.downloads"),
        )
        assertNull(resolve("$root/Downloads", index = index))
        assertNull(resolve("$root/providers", index = index))
    }

    @Test fun systemPackageStillAcceptedUnderAndroidData() {
        val index = AppIndex(mapOf("com.android.chrome" to "Chrome"), setOf("com.android.chrome"))
        assertEquals(FolderBadge.App("com.android.chrome"), resolve("$root/Android/data/com.android.chrome", index = index))
    }

    @Test fun userAppSegmentStillMatchesWithSystemSet() {
        val index = AppIndex(mapOf("org.telegram.messenger" to "Chat"), setOf("com.android.chrome"))
        assertEquals(FolderBadge.App("org.telegram.messenger"), resolve("$root/Telegram", index = index))
    }
}
