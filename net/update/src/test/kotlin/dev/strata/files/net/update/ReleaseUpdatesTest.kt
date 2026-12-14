package dev.strata.files.net.update

import dev.strata.files.vfs.VfsException
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest
import kotlin.random.Random

class ReleaseUpdatesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val repo = "owner/strata-files"
    private val apk = Random(7).nextBytes(200_000)

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private val base get() = server.url("").toString().trimEnd('/')
    private fun updates() = ReleaseUpdates(repo, apiBase = base, webBase = base)

    private fun asset(name: String, size: Long = apk.size.toLong(), digest: String? = null, url: String? = null) = """
        {"name":"$name","size":$size,"browser_download_url":"${url ?: "$base/$repo/releases/download/v/$name"}"
        ${if (digest != null) ""","digest":"$digest"""" else ""}}
    """.trimIndent()

    private fun release(tag: String, vararg assets: String, draft: Boolean = false, pre: Boolean = false) = """
        {"tag_name":"$tag","draft":$draft,"prerelease":$pre,"body":"Notes for $tag\n","html_url":"https://example/$tag",
         "assets":[${assets.joinToString(",")}]}
    """.trimIndent()

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun comparesVersionsNumerically() {
        assertTrue(ReleaseUpdates.isNewer("0.10.0", "0.9.3"))
        assertTrue(ReleaseUpdates.isNewer("v1.0", "0.99.99"))
        assertTrue(ReleaseUpdates.isNewer("1.2.1", "1.2"))
        assertFalse(ReleaseUpdates.isNewer("1.2.0", "1.2"))
        assertFalse(ReleaseUpdates.isNewer("0.3.0", "0.3.0"))
        assertFalse(ReleaseUpdates.isNewer("0.2.9", "0.3.0"))
        assertFalse(ReleaseUpdates.isNewer("0.3.0-beta", "0.3.0"))
    }

    @Test fun picksNewestPublishedReleaseWithApk() {
        val body = "[" + listOf(
            release("v0.9.0", asset("strata-files-v0.9.0.apk"), draft = true),
            release("v0.8.0", asset("strata-files-v0.8.0.apk"), pre = true),
            release("v0.7.0", asset("notes.txt")),
            release("nightly", asset("strata-files-nightly.apk")),
            release("v0.4.0", asset("app-debug.apk"), asset("other.apk"), asset("strata-files-v0.4.0.apk", digest = "sha256:" + "AB".repeat(32))),
            release("v0.5.0", asset("strata-files-v0.5.0.apk", url = "https://evil.example/strata-files-v0.5.0.apk")),
            release("v0.3.0", asset("strata-files-v0.3.0.apk")),
        ).joinToString(",") + "]"
        val r = ReleaseUpdates.newest(body, repo, base)!!
        assertEquals("0.4.0", r.version)
        assertEquals("strata-files-v0.4.0.apk", r.apkName)
        assertEquals("Notes for v0.4.0", r.notes)
        assertEquals("ab".repeat(32), r.sha256)
    }

    @Test fun newerThanAsksGitHub() {
        server.enqueue(MockResponse.Builder().body("[" + release("v0.4.0", asset("strata-files-v0.4.0.apk")) + "]").build())
        assertEquals("0.4.0", updates().newerThan("0.3.0")?.version)
        val request = server.takeRequest()
        assertEquals("/repos/$repo/releases?per_page=30", request.target)

        server.enqueue(MockResponse.Builder().body("[" + release("v0.4.0", asset("strata-files-v0.4.0.apk")) + "]").build())
        assertNull(updates().newerThan("0.4.0"))
    }

    @Test fun privateRepositoryHasNoUpdate() {
        server.enqueue(MockResponse.Builder().code(404).body("{\"message\":\"Not Found\"}").build())
        assertNull(updates().latest())
    }

    @Test fun rateLimitIsAPlainError() {
        server.enqueue(MockResponse.Builder().code(403).build())
        val e = assertThrows(VfsException::class.java) { updates().latest() }
        assertEquals("GitHub is busy, try again later", e.message)
    }

    @Test fun downloadsAndChecksDigest() = runTest {
        server.enqueue(MockResponse.Builder().body(Buffer().write(apk)).build())
        val r = AppRelease("0.4.0", "", "$base/$repo/releases/download/v0.4.0/a.apk", "a.apk", apk.size.toLong(), "", sha(apk))
        var last = 0L
        val file = updates().download(r, tmp.root.resolve("updates/a.apk")) { done, _ -> last = done }
        assertArrayEquals(apk, file.readBytes())
        assertEquals(apk.size.toLong(), last)
    }

    @Test fun followsRedirectToFileHost() = runTest {
        server.enqueue(MockResponse.Builder().code(302).setHeader("Location", "$base/blob/a.apk").build())
        server.enqueue(MockResponse.Builder().body(Buffer().write(apk)).build())
        val r = AppRelease("0.4.0", "", "$base/$repo/releases/download/v0.4.0/a.apk", "a.apk", 0, "", null)
        assertArrayEquals(apk, updates().download(r, tmp.root.resolve("a.apk")).readBytes())
    }

    @Test fun wrongDigestLeavesNoFile() = runTest {
        server.enqueue(MockResponse.Builder().body(Buffer().write(apk)).build())
        val r = AppRelease("0.4.0", "", "$base/a.apk", "a.apk", apk.size.toLong(), "", "0".repeat(64))
        val target = tmp.root.resolve("a.apk")
        val e = runCatching { updates().download(r, target) }.exceptionOrNull()
        assertEquals("Download is damaged, try again", e?.message)
        assertFalse(target.exists())
    }

    @Test fun wrongSizeLeavesNoFile() = runTest {
        server.enqueue(MockResponse.Builder().body(Buffer().write(apk)).build())
        val r = AppRelease("0.4.0", "", "$base/a.apk", "a.apk", apk.size + 1L, "", null)
        val target = tmp.root.resolve("a.apk")
        assertTrue(runCatching { updates().download(r, target) }.exceptionOrNull() is VfsException)
        assertFalse(target.exists())
    }
}
