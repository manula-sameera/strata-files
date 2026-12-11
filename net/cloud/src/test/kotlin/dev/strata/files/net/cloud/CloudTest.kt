package dev.strata.files.net.cloud

import dev.strata.files.vfs.VfsException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CloudTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()

    private class Tokens : TokenSource {
        var current = "t1"
        var refreshes = 0
        override fun token() = current
        override fun refresh(): String { refreshes++; current = "t${refreshes + 1}"; return current }
    }

    private val tokens = Tokens()
    private val base get() = server.url("").toString().trimEnd('/')

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun ok(body: String = "{}") = MockResponse.Builder().body(body).setHeader("Content-Type", "application/json").build()
    private fun take(): RecordedRequest = server.takeRequest()

    // ---- shared ----

    @Test fun expiredTokenIsRefreshedOnce() {
        val api = DropboxApi(tokens, api = base, content = base)
        server.enqueue(MockResponse.Builder().code(401).build())
        server.enqueue(ok("""{"entries":[],"has_more":false}"""))
        assertEquals(emptyList<CloudItem>(), api.list("/"))
        assertEquals("Bearer t1", take().headers["Authorization"])
        assertEquals("Bearer t2", take().headers["Authorization"])
        assertEquals(1, tokens.refreshes)
    }

    @Test fun fileSystemUploadsOnCloseAndUsesAccountAuthority() {
        val api = DropboxApi(tokens, api = base, content = base)
        val fs = CloudFileSystem({ id -> if (id == "acc1") api else null }, tmp.newFolder("tmp"))
        server.enqueue(ok("""{"name":"a.txt"}"""))
        fs.openOutput(CloudFileSystem.root("acc1").child("a.txt")).use { it.write("hello".toByteArray()) }
        val req = take()
        assertEquals("/files/upload", req.target)
        assertEquals("hello", req.body!!.utf8())
        assertTrue(req.headers["Dropbox-API-Arg"]!!.contains("\"/a.txt\""))
        assertTrue(File(tmp.root, "tmp").listFiles()!!.isEmpty()) // temp file removed
        assertThrows(VfsException::class.java) { fs.list(CloudFileSystem.root("gone")) }
    }

    // ---- Dropbox ----

    @Test fun dropboxListsWithPagingAndStatsMissing() {
        val api = DropboxApi(tokens, api = base, content = base)
        server.enqueue(ok("""{"entries":[{".tag":"folder","name":"Photos","path_display":"/Photos"}],"has_more":true,"cursor":"c1"}"""))
        server.enqueue(ok("""{"entries":[{".tag":"file","name":"a.jpg","path_display":"/a.jpg","size":12,"server_modified":"2026-01-02T03:04:05Z"}],"has_more":false}"""))
        val items = api.list("/")
        assertEquals(listOf("/Photos", "/a.jpg"), items.map { it.path })
        assertTrue(items[0].isDirectory)
        assertEquals(12L, items[1].size)
        assertTrue(take().body!!.utf8().contains("\"path\":\"\""))
        assertTrue(take().body!!.utf8().contains("\"cursor\":\"c1\""))

        server.enqueue(MockResponse.Builder().code(409).body("""{"error_summary":"path/not_found/"}""").build())
        assertNull(api.stat("/nope"))
    }

    @Test fun rangedDownloads() {
        val api = DropboxApi(tokens, api = base, content = base)
        server.enqueue(MockResponse.Builder().code(206).body("world").build())
        assertEquals("world", api.download("/a.txt", 6).use { it.readBytes().decodeToString() })
        assertEquals("bytes=6-", take().headers["Range"])
        // A server that ignores Range sends everything; the head is dropped on our side.
        server.enqueue(MockResponse.Builder().code(200).body("hello world").build())
        assertEquals("world", api.download("/a.txt", 6).use { it.readBytes().decodeToString() })
        take()
        server.enqueue(MockResponse.Builder().code(416).build())
        assertEquals(0, api.download("/a.txt", 99).use { it.readBytes().size })
        take()
        server.enqueue(MockResponse.Builder().code(200).body("hello").build())
        assertEquals("hello", api.download("/a.txt").use { it.readBytes().decodeToString() })
        assertNull(take().headers["Range"])
    }

    @Test fun dropboxArgIsAscii() {
        val arg = DropboxApi.apiArg(buildJsonObject { put("path", "/Résumé ü.pdf") })
        assertTrue(arg.all { it.code < 0x7f })
        assertTrue(arg.contains("\\u00e9"))
    }

    // ---- OneDrive ----

    @Test fun oneDriveListMkdirMove() {
        val api = OneDriveApi(tokens, graph = base)
        server.enqueue(ok("""{"value":[{"name":"Docs","folder":{"childCount":2},"lastModifiedDateTime":"2026-01-01T00:00:00Z"},{"name":"x y.txt","size":5,"file":{}}]}"""))
        val items = api.list("/Work")
        assertEquals(listOf("/Work/Docs", "/Work/x y.txt"), items.map { it.path })
        assertEquals("/me/drive/root:/Work:/children?\$top=999", take().target)

        server.enqueue(ok("""{"name":"New"}"""))
        api.mkdir("/Work/New")
        val mk = take()
        assertEquals("/me/drive/root:/Work:/children", mk.target)
        assertTrue(mk.body!!.utf8().contains("\"folder\":{}"))

        server.enqueue(ok())
        api.move("/Work/x y.txt", "/Archive/x y.txt")
        val mv = take()
        assertEquals("PATCH", mv.method)
        assertEquals("/me/drive/root:/Work/x%20y.txt:", mv.target)
        assertTrue(mv.body!!.utf8().contains("/drive/root:/Archive"))
    }

    @Test fun oneDriveLargeUploadUsesSessionWithoutBearer() {
        val api = OneDriveApi(tokens, graph = base)
        val big = tmp.newFile("big.bin").apply { writeBytes(ByteArray((OneDriveApi.SMALL + 10).toInt())) }
        server.enqueue(ok("""{"uploadUrl":"${server.url("/upload-session")}"}"""))
        server.enqueue(ok())
        api.upload("/big.bin", big)
        assertEquals("/me/drive/root:/big.bin:/createUploadSession", take().target)
        val chunk = take()
        assertEquals("/upload-session", chunk.target)
        assertNull(chunk.headers["Authorization"])
        assertEquals("bytes 0-${big.length() - 1}/${big.length()}", chunk.headers["Content-Range"])
    }

    // ---- Google Drive ----

    @Test fun driveResolvesPathsByIdAndTrashesOnDelete() {
        val api = GoogleDriveApi(tokens, api = base)
        // list("/") then resolve("/Photos/a.jpg") -> list Photos
        server.enqueue(ok("""{"files":[{"id":"F1","name":"Photos","mimeType":"application/vnd.google-apps.folder"}]}"""))
        server.enqueue(ok("""{"files":[{"id":"A1","name":"a.jpg","mimeType":"image/jpeg","size":"42","modifiedTime":"2026-02-03T04:05:06Z"}]}"""))
        assertEquals("/Photos", api.list("/").single().path)
        val a = api.stat("/Photos/a.jpg")!!
        assertEquals(42L, a.size)
        assertTrue(take().target.contains("q=%27root%27%20in%20parents"))
        assertTrue(take().target.contains("%27F1%27%20in%20parents"))

        server.enqueue(ok())
        api.delete("/Photos/a.jpg")
        val del = take()
        assertEquals("PATCH", del.method)
        assertEquals("/drive/v3/files/A1", del.target)
        assertTrue(del.body!!.utf8().contains("\"trashed\":true"))
    }

    @Test fun driveUploadIsResumable() {
        val api = GoogleDriveApi(tokens, api = base)
        server.enqueue(ok("""{"files":[]}""")) // resolve existing -> list root
        server.enqueue(MockResponse.Builder().setHeader("Location", server.url("/session/1").toString()).build())
        server.enqueue(ok("""{"id":"N1","name":"new.txt","mimeType":"text/plain","size":"3"}"""))
        api.upload("/new.txt", tmp.newFile("n.txt").apply { writeText("abc") })
        take()
        val start = take()
        assertTrue(start.target.startsWith("/upload/drive/v3/files?uploadType=resumable"))
        assertEquals("3", start.headers["X-Upload-Content-Length"])
        assertEquals("abc", take().body!!.utf8())
    }

    // ---- Box ----

    @Test fun boxListsMkdirsAndRejectsHugeUploads() {
        val api = BoxApi(tokens, api = base, upload = base)
        server.enqueue(ok("""{"total_count":2,"entries":[{"type":"folder","id":"11","name":"Shared"},{"type":"file","id":"22","name":"r.pdf","size":9}]}"""))
        assertEquals(listOf("/Shared", "/r.pdf"), api.list("/").map { it.path })
        assertEquals("/folders/0/items?fields=id,name,type,size,modified_at&limit=1000&offset=0", take().target)

        server.enqueue(ok("""{"type":"folder","id":"33","name":"Sub"}"""))
        api.mkdir("/Shared/Sub")
        assertTrue(take().body!!.utf8().contains("\"id\":\"11\""))

        val huge = tmp.newFile("huge.bin")
        java.io.RandomAccessFile(huge, "rw").use { it.setLength(BoxApi.SIMPLE_LIMIT + 1) }
        assertThrows(VfsException::class.java) { api.upload("/huge.bin", huge) }
    }

    @Test fun errorsAreReadable() {
        val api = DropboxApi(tokens, api = base, content = base)
        server.enqueue(MockResponse.Builder().code(507).build())
        val e = assertThrows(VfsException::class.java) { api.mkdir("/x") }
        assertTrue(e.message!!.contains("full"))
    }
}
