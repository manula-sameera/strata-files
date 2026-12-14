package dev.strata.files.net.s3

import dev.strata.files.net.LocationRegistry
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteLocation
import dev.strata.files.net.Secret
import dev.strata.files.net.TrustKind
import dev.strata.files.net.TrustPrompt
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.TreeMap

/** A path-style S3 server in memory: enough of ListObjectsV2, HEAD/GET/PUT/DELETE, copy and multipart. */
private class FakeS3 : Dispatcher() {
    val buckets = mutableMapOf("photos" to TreeMap<String, ByteArray>(), "docs" to TreeMap<String, ByteArray>())
    val uploads = mutableMapOf<String, TreeMap<Int, ByteArray>>()
    val requests = mutableListOf<String>()
    var badHashes = 0

    private fun hex(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.url
        val method = request.method
        requests += "$method ${url.encodedPath}${url.encodedQuery?.let { "?$it" } ?: ""}"
        if (request.headers.get("Authorization")?.startsWith("AWS4-HMAC-SHA256 Credential=AKID/") != true) return resp(403)
        val segs = url.encodedPath.removePrefix("/").split('/', limit = 2).map { URLDecoder.decode(it, "UTF-8") }
        if (url.encodedPath == "/") {
            return xml("<ListAllMyBucketsResult><Buckets>" + buckets.keys.joinToString("") { "<Bucket><Name>$it</Name><CreationDate>2026-01-02T03:04:05.000Z</CreationDate></Bucket>" } + "</Buckets></ListAllMyBucketsResult>")
        }
        val bucket = buckets[segs[0]] ?: return xml("<Error><Code>NoSuchBucket</Code></Error>", 404)
        val key = segs.getOrNull(1).orEmpty()
        val body = request.body?.toByteArray() ?: ByteArray(0)
        if (method == "PUT" || method == "POST") {
            if (request.headers.get("x-amz-content-sha256") != hex(body)) badHashes++
        }
        return when {
            method == "GET" && key.isEmpty() && url.queryParameter("list-type") == "2" -> list(bucket, url.queryParameter("prefix").orEmpty(), url.queryParameter("delimiter"), url.queryParameter("continuation-token"), url.queryParameter("max-keys")?.toInt())
            method == "HEAD" && key.isEmpty() -> resp(200)
            method == "POST" && url.queryParameter("uploads") != null -> {
                val id = "up${uploads.size}"
                uploads[id] = TreeMap()
                xml("<InitiateMultipartUploadResult><UploadId>$id</UploadId></InitiateMultipartUploadResult>")
            }
            method == "PUT" && url.queryParameter("partNumber") != null -> {
                uploads.getValue(url.queryParameter("uploadId")!!)[url.queryParameter("partNumber")!!.toInt()] = body
                MockResponse.Builder().code(200).addHeader("ETag", "\"etag${url.queryParameter("partNumber")}\"").build()
            }
            method == "POST" && url.queryParameter("uploadId") != null -> {
                val parts = uploads.remove(url.queryParameter("uploadId"))!!
                val listed = Regex("<PartNumber>(\\d+)</PartNumber>").findAll(String(body)).map { it.groupValues[1].toInt() }.toList()
                if (listed != parts.keys.toList()) return xml("<Error><Code>InvalidPart</Code></Error>", 400)
                bucket[key] = parts.values.fold(ByteArray(0)) { a, b -> a + b }
                xml("<CompleteMultipartUploadResult/>")
            }
            method == "PUT" && request.headers.get("x-amz-copy-source") != null -> {
                val src = URLDecoder.decode(request.headers.get("x-amz-copy-source")!!.removePrefix("/"), "UTF-8").split('/', limit = 2)
                val data = buckets[src[0]]?.get(src[1]) ?: return xml("<Error><Code>NoSuchKey</Code></Error>", 404)
                bucket[key] = data
                xml("<CopyObjectResult/>")
            }
            method == "PUT" -> { bucket[key] = body; resp(200) }
            method == "DELETE" && url.queryParameter("uploadId") != null -> { uploads.remove(url.queryParameter("uploadId")); resp(204) }
            method == "DELETE" -> { bucket.remove(key); resp(204) }
            method == "HEAD" -> bucket[key]?.let { MockResponse.Builder().code(200).addHeader("Content-Length", it.size.toString()).addHeader("Last-Modified", "Tue, 15 Nov 2026 12:45:26 GMT").build() }
                ?: resp(404)
            method == "GET" -> {
                val data = bucket[key] ?: return xml("<Error><Code>NoSuchKey</Code></Error>", 404)
                val range = request.headers.get("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
                if (range != null) MockResponse.Builder().code(206).body(Buffer().write(data.copyOfRange(range, data.size))).build()
                else MockResponse.Builder().code(200).body(Buffer().write(data)).build()
            }
            else -> resp(405)
        }
    }

    private fun list(bucket: TreeMap<String, ByteArray>, prefix: String, delimiter: String?, token: String?, max: Int?): MockResponse {
        val keys = bucket.keys.filter { it.startsWith(prefix) }
        val prefixes = sortedSetOf<String>()
        val contents = mutableListOf<String>()
        for (k in keys) {
            val rest = k.removePrefix(prefix)
            val slash = rest.indexOf('/')
            if (delimiter == "/" && slash >= 0 && slash < rest.length - 1) prefixes += prefix + rest.substring(0, slash + 1) else contents += k
        }
        // Pages of 2 contents, to test continuation.
        val start = token?.toInt() ?: 0
        val page = contents.drop(start).take(max ?: 2)
        val next = start + page.size
        val truncated = next < contents.size
        return xml(
            "<ListBucketResult><IsTruncated>$truncated</IsTruncated>" +
                (if (truncated) "<NextContinuationToken>$next</NextContinuationToken>" else "") +
                page.joinToString("") { "<Contents><Key>${it.replace("&", "&amp;")}</Key><Size>${bucket[it]!!.size}</Size><LastModified>2026-11-15T12:45:26.000Z</LastModified></Contents>" } +
                (if (start == 0) prefixes.joinToString("") { "<CommonPrefixes><Prefix>$it</Prefix></CommonPrefixes>" } else "") +
                "</ListBucketResult>",
        )
    }

    private fun xml(text: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/xml").body(text).build()
    private fun resp(code: Int) = MockResponse.Builder().code(code).build()
}

class S3FileSystemTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val fake = FakeS3()
    private lateinit var fs: S3FileSystem
    private val locations = mutableMapOf<String, RemoteLocation>()

    private val registry = object : LocationRegistry {
        override fun location(id: String) = locations[id]
        override fun secret(id: String) = Secret(password = "SECRET".toCharArray())
        override fun rememberPin(id: String, kind: TrustKind, fingerprint: String) {}
    }

    @Before fun start() {
        server.dispatcher = fake
        server.start()
        fun loc(id: String, path: String) = RemoteLocation(
            id, Protocol.S3, "Test", server.hostName, server.port, path, username = "AKID", webdavHttps = false, s3PathStyle = true,
        )
        locations["all"] = loc("all", "")
        locations["ph"] = loc("ph", "photos/2026")
        fs = S3FileSystem(registry, TrustPrompt.REJECT, tmp.newFolder("spool"), timeoutMs = 5000, partSize = 10)
    }

    @After fun stop() = server.close()

    private fun p(id: String, path: String) = VfsPath("s3", id, path)

    @Test fun bucketsFoldersAndPaging() {
        val b = fake.buckets.getValue("photos")
        for (k in listOf("2026/a.jpg", "2026/b.jpg", "2026/c.jpg", "2026/trip/x.jpg", "2026/empty/", "top.txt")) b[k] = k.toByteArray()
        assertEquals(setOf("docs", "photos"), fs.list(p("all", "/")).map { it.name }.toSet())
        val root = fs.list(p("ph", "/"))
        assertEquals(setOf("a.jpg", "b.jpg", "c.jpg", "trip", "empty"), root.map { it.name }.toSet())
        assertTrue(root.first { it.name == "trip" }.isDirectory)
        assertEquals("2026/a.jpg".length.toLong(), root.first { it.name == "a.jpg" }.size)
        assertTrue(fake.requests.any { "continuation-token=2" in it })
        assertEquals(setOf("2026", "top.txt"), fs.list(p("all", "/photos")).map { it.name }.toSet())

        assertTrue(fs.stat(p("ph", "/trip"))!!.isDirectory)
        assertTrue(fs.stat(p("ph", "/empty"))!!.isDirectory)
        assertEquals(10L, fs.stat(p("ph", "/a.jpg"))!!.size)
        assertNull(fs.stat(p("ph", "/missing")))
        assertTrue(fs.stat(p("all", "/docs"))!!.isDirectory)
    }

    @Test fun readsWithRangesAndWritesSingleAndMultipart() {
        val small = "hello".toByteArray()
        fs.openOutput(p("ph", "/hello.txt")).use { it.write(small) }
        assertArrayEquals(small, fake.buckets.getValue("photos")["2026/hello.txt"])
        assertEquals("llo", fs.openInput(p("ph", "/hello.txt"), 2).use { String(it.readBytes()) })

        val big = ByteArray(35) { it.toByte() } // 10-byte parts: 4 parts
        fs.openOutput(p("ph", "/big.bin")).use { it.write(big) }
        assertArrayEquals(big, fake.buckets.getValue("photos")["2026/big.bin"])
        assertEquals(4, fake.requests.count { "partNumber=" in it })
        assertTrue(fake.uploads.isEmpty())
        assertEquals("payload hashes must match the bodies", 0, fake.badHashes)
        assertTrue(tmp.root.resolve("spool").list()!!.isEmpty())
        assertTrue(runCatching { fs.openOutput(p("ph", "/hello.txt"), append = true) }.exceptionOrNull() is VfsException)
    }

    @Test fun foldersRenameAndDelete() {
        fs.createDirectory(p("ph", "/New Folder"))
        assertTrue(fake.buckets.getValue("photos").containsKey("2026/New Folder/"))
        fs.openOutput(p("ph", "/New Folder/one & two.txt")).use { it.write(1) }
        fs.openOutput(p("ph", "/New Folder/sub/deep.txt")).use { it.write(2) }

        val moved = fs.rename(p("ph", "/New Folder"), "Renamed")
        assertEquals(p("ph", "/Renamed"), moved)
        val keys = fake.buckets.getValue("photos").keys
        assertEquals(setOf("2026/Renamed/", "2026/Renamed/one & two.txt", "2026/Renamed/sub/deep.txt"), keys.toSet())

        fs.rename(p("ph", "/Renamed/one & two.txt"), "three.txt")
        assertTrue("2026/Renamed/three.txt" in keys)
        fs.delete(p("ph", "/Renamed"), recursive = true)
        assertTrue(keys.isEmpty())
        assertTrue(runCatching { fs.createDirectory(p("all", "/newbucket")) }.exceptionOrNull() is VfsException)
        assertEquals(0, fake.badHashes)
    }

    @Test fun errorsAreShortAndPlain() {
        val e = runCatching { fs.list(p("all", "/nope")) }.exceptionOrNull()
        assertEquals("Bucket not found", e?.message)
        val missing = runCatching { fs.openInput(p("ph", "/none.jpg")) }.exceptionOrNull()
        assertEquals("“none.jpg” was not found", missing?.message)
        val tested = fs.testConnection(locations.getValue("ph"), Secret(password = "SECRET".toCharArray()))
        assertEquals(locations.getValue("ph"), tested)
        val bad = runCatching { fs.testConnection(locations.getValue("ph").copy(username = "WRONG"), Secret(password = "x".toCharArray())) }.exceptionOrNull()
        assertTrue(bad is VfsException && bad.message!!.startsWith("Access denied"))
    }
}
