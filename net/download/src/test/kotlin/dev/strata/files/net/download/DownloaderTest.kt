package dev.strata.files.net.download

import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

class DownloaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val vfs = Vfs(listOf(LocalFileSystem()))
    private val downloader = Downloader(vfs)
    private val data = Random(3).nextBytes(150_000)

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private val dir get() = VfsPath.local(tmp.root.absolutePath)
    private fun url(p: String = "/files/data.bin") = server.url(p).toString()

    @Test fun fullDownload() = runTest {
        server.enqueue(MockResponse.Builder().body(Buffer().write(data)).setHeader("ETag", "\"v1\"").build())
        var last = 0L
        val s = downloader.download(url(), dir, "data.bin") { d, _ -> last = d }
        assertTrue(s.complete)
        assertEquals("data.bin", s.file.name)
        assertEquals(data.size.toLong(), last)
        assertArrayEquals(data, File(s.file.path).readBytes())
        assertFalse(File(tmp.root, "data.bin.part").exists())
    }

    @Test fun resumesWithRangeAndIfRange() = runTest {
        val half = 60_000
        File(tmp.root, "data.bin.part").writeBytes(data.copyOfRange(0, half))
        server.enqueue(
            MockResponse.Builder().code(206)
                .setHeader("Content-Range", "bytes $half-${data.size - 1}/${data.size}")
                .body(Buffer().write(data.copyOfRange(half, data.size))).build(),
        )
        val previous = DownloadState(dir.child("data.bin.part"), half.toLong(), data.size.toLong(), "\"v1\"", complete = false)
        val s = downloader.download(url(), dir, "data.bin", previous)
        val req = server.takeRequest()
        assertEquals("bytes=$half-", req.headers["Range"])
        assertEquals("\"v1\"", req.headers["If-Range"])
        assertArrayEquals(data, File(s.file.path).readBytes())
    }

    @Test fun serverIgnoringRangeRestartsFromZero() = runTest {
        File(tmp.root, "data.bin.part").writeBytes(ByteArray(1000) { 7 })
        server.enqueue(MockResponse.Builder().body(Buffer().write(data)).build())
        val previous = DownloadState(dir.child("data.bin.part"), 1000, data.size.toLong(), "\"old\"", complete = false)
        val s = downloader.download(url(), dir, "data.bin", previous)
        assertArrayEquals(data, File(s.file.path).readBytes())
    }

    @Test fun errorStatusIsReported() = runTest {
        server.enqueue(MockResponse.Builder().code(404).build())
        val e = assertThrows(VfsException::class.java) {
            kotlinx.coroutines.runBlocking { downloader.download(url(), dir, "x.bin") }
        }
        assertTrue(e.message!!.contains("404"))
    }

    @Test fun existingNameGetsSuffix() = runTest {
        File(tmp.root, "data.bin").writeText("keep")
        server.enqueue(MockResponse.Builder().body(Buffer().write(data)).build())
        val s = downloader.download(url(), dir, "data.bin")
        assertEquals("data (1).bin", s.file.name)
        assertEquals("keep", File(tmp.root, "data.bin").readText())
    }

    @Test fun namesFromHeadersAndUrls() = runTest {
        assertEquals("a b.zip", Downloader.nameFromDisposition("attachment; filename*=UTF-8''a%20b.zip; filename=\"x.zip\""))
        assertEquals("report.pdf", Downloader.nameFromDisposition("attachment; filename=\"report.pdf\""))
        assertEquals("file name.txt", Downloader.nameFromUrl("https://h/dir/file%20name.txt?x=1#y"))
        assertEquals("download", Downloader.nameFromUrl("https://h/"))
        assertEquals("_etc_passwd", Downloader.sanitize("/etc/passwd"))
        assertEquals("download", Downloader.sanitize(".."))

        server.enqueue(MockResponse.Builder().setHeader("Content-Disposition", "attachment; filename=\"server-name.iso\"").build())
        assertEquals("server-name.iso", downloader.suggestName(url("/get?id=4")))
    }

    @Test fun rejectsNonHttp() {
        assertThrows(VfsException::class.java) { Downloader.requireHttp("file:///sdcard/x") }
        assertThrows(VfsException::class.java) { Downloader.requireHttp("javascript:alert(1)") }
    }
}
