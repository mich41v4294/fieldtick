package app.fieldtick.drive.api

import app.fieldtick.drive.auth.AccessTokenSource
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class FakeTokens : AccessTokenSource {
    var refreshes = 0
    var token = "tok-1"
    override suspend fun accessToken(forceRefresh: Boolean): String {
        if (forceRefresh) {
            refreshes++
            token = "tok-${refreshes + 1}"
        }
        return token
    }
}

class DriveApiTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val tokens = FakeTokens()
    private val sleeps = mutableListOf<Long>()
    private lateinit var api: DriveApi

    private val chunk = DriveApi.CHUNK_GRANULARITY // 256 KiB chunks keep the test data small

    @Before fun setUp() {
        server.start()
        api = DriveApi(
            OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build(),
            tokens,
            baseUrl = server.url("/").toString(),
            chunkSize = chunk,
            maxAttempts = 4,
            sleeper = { sleeps += it },
        )
    }

    @After fun tearDown() = server.shutdown()

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun take(): RecordedRequest = server.takeRequest(2, TimeUnit.SECONDS)!!

    private fun fileJson(id: String, name: String, size: Long, created: String, md5: String? = null, props: String = "{}") =
        """{"id":"$id","name":"$name","size":"$size","createdTime":"$created",${md5?.let { "\"md5Checksum\":\"$it\"," } ?: ""}"mimeType":"application/zip","appProperties":$props}"""

    // ------------------------------------------------------------ folders

    @Test fun findOrCreateFolder_returnsExistingFolder() = runBlocking<Unit> {
        server.enqueue(json("""{"files":[{"id":"folder-1","name":"FieldTick Backups"}]}"""))
        assertThat(api.findOrCreateFolder()).isEqualTo("folder-1")
        val req = take()
        assertThat(req.method).isEqualTo("GET")
        assertThat(req.requestUrl!!.encodedPath).isEqualTo("/drive/v3/files")
        val q = req.requestUrl!!.queryParameter("q")!!
        assertThat(q).contains("name = 'FieldTick Backups'")
        assertThat(q).contains("mimeType = 'application/vnd.google-apps.folder'")
        assertThat(q).contains("trashed = false")
        assertThat(req.getHeader("Authorization")).isEqualTo("Bearer tok-1")
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test fun findOrCreateFolder_createsWhenMissing() = runBlocking<Unit> {
        server.enqueue(json("""{"files":[]}"""))
        server.enqueue(json("""{"id":"new-folder"}"""))
        assertThat(api.findOrCreateFolder()).isEqualTo("new-folder")
        take()
        val create = take()
        assertThat(create.method).isEqualTo("POST")
        assertThat(create.requestUrl!!.encodedPath).isEqualTo("/drive/v3/files")
        val body = create.body.readUtf8()
        assertThat(body).contains("\"name\":\"FieldTick Backups\"")
        assertThat(body).contains("\"mimeType\":\"application/vnd.google-apps.folder\"")
    }

    @Test fun queryValuesAreEscaped() = runBlocking<Unit> {
        server.enqueue(json("""{"files":[]}"""))
        assertThat(api.findFolder("Rock's \\ dump")).isNull()
        assertThat(take().requestUrl!!.queryParameter("q")).contains("name = 'Rock\\'s \\\\ dump'")
    }

    @Test fun folderExists_falseOn404AndTrashed() = runBlocking<Unit> {
        server.enqueue(json("""{"error":{"code":404,"message":"File not found"}}""", 404))
        assertThat(api.folderExists("gone")).isFalse()
        server.enqueue(json("""{"id":"f","trashed":true}"""))
        assertThat(api.folderExists("f")).isFalse()
        server.enqueue(json("""{"id":"f","trashed":false}"""))
        assertThat(api.folderExists("f")).isTrue()
    }

    // ------------------------------------------------------------ listing

    @Test fun listFolder_parsesAndPaginates() = runBlocking<Unit> {
        server.enqueue(
            json(
                """{"nextPageToken":"p2","files":[${fileJson("a", "old.zip", 100, "2026-12-01T10:00:00.000Z", "abc", """{"fieldtick":"1","deviceModel":"Example Phone","schema":"3"}""")}]}""",
            ),
        )
        server.enqueue(json("""{"files":[${fileJson("b", "new.zip", 12345678901, "2026-12-20T08:30:15Z")}]}"""))
        val files = api.listFolder("folder-1")
        assertThat(files.map { it.id }).containsExactly("b", "a").inOrder()
        val a = files[1]
        assertThat(a.sizeBytes).isEqualTo(100)
        assertThat(a.md5).isEqualTo("abc")
        assertThat(a.createdAt).isEqualTo(java.time.Instant.parse("2026-12-01T10:00:00Z").toEpochMilli())
        assertThat(a.appProperties).containsExactly("fieldtick", "1", "deviceModel", "Example Phone", "schema", "3")
        assertThat(files[0].sizeBytes).isEqualTo(12345678901)

        val first = take()
        assertThat(first.requestUrl!!.queryParameter("q")).isEqualTo("'folder-1' in parents and trashed = false")
        assertThat(first.requestUrl!!.queryParameter("fields")).contains("appProperties")
        assertThat(first.requestUrl!!.queryParameter("pageToken")).isNull()
        assertThat(take().requestUrl!!.queryParameter("pageToken")).isEqualTo("p2")
    }

    @Test fun get_retriesOn503ThenSucceeds() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(json(fileJson("x", "x.zip", 5, "2026-12-01T10:00:00Z")))
        assertThat(api.getFile("x").id).isEqualTo("x")
        assertThat(server.requestCount).isEqualTo(3)
        assertThat(sleeps).hasSize(2)
        assertThat(sleeps[1]).isAtLeast(sleeps[0]) // exponential
    }

    @Test fun unauthorized_refreshesTokenOnce() = runBlocking<Unit> {
        server.enqueue(json("""{"error":{"code":401,"message":"Invalid Credentials"}}""", 401))
        server.enqueue(json("""{"files":[]}"""))
        api.findFolder()
        assertThat(take().getHeader("Authorization")).isEqualTo("Bearer tok-1")
        assertThat(take().getHeader("Authorization")).isEqualTo("Bearer tok-2")
        assertThat(tokens.refreshes).isEqualTo(1)
    }

    @Test fun unauthorizedTwice_fails() {
        server.enqueue(json("""{"error":{"code":401}}""", 401))
        server.enqueue(json("""{"error":{"code":401}}""", 401))
        val e = assertThrows(DriveApiException::class.java) { runBlocking { api.findFolder() } }
        assertThat(e.code).isEqualTo(401)
        assertThat(e.retryable).isFalse()
    }

    @Test fun quotaExceeded_isNotRetryable() {
        server.enqueue(
            json("""{"error":{"code":403,"message":"The user's Drive storage quota has been exceeded.","errors":[{"reason":"storageQuotaExceeded"}]}}""", 403),
        )
        val e = assertThrows(DriveApiException::class.java) { runBlocking { api.findFolder() } }
        assertThat(e.reason).isEqualTo("storageQuotaExceeded")
        assertThat(e.retryable).isFalse()
        assertThat(e.message).contains("Drive is full")
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test fun rateLimit403_isRetried() = runBlocking<Unit> {
        server.enqueue(json("""{"error":{"code":403,"errors":[{"reason":"userRateLimitExceeded"}]}}""", 403))
        server.enqueue(json("""{"files":[]}"""))
        assertThat(api.findFolder()).isNull()
        assertThat(server.requestCount).isEqualTo(2)
    }

    // ------------------------------------------------------------ delete

    @Test fun delete_treats404AsSuccess() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(json("""{"error":{"code":404}}""", 404))
        api.delete("a")
        api.delete("b")
        val r = take()
        assertThat(r.method).isEqualTo("DELETE")
        assertThat(r.requestUrl!!.encodedPath).isEqualTo("/drive/v3/files/a")
    }

    // ------------------------------------------------------------ resumable upload

    private fun randomFile(size: Int): File = tmp.newFile().apply { writeBytes(Random(42).nextBytes(size)) }

    private fun sessionStart() = MockResponse().setResponseCode(200).setHeader("Location", server.url("/upload/session?upload_id=xyz").toString())

    @Test fun upload_singleChunk() = runBlocking<Unit> {
        val f = randomFile(1000)
        server.enqueue(sessionStart())
        server.enqueue(json(fileJson("file-1", "b.zip", 1000, "2026-12-23T01:00:00Z", "md5"), 201))
        val progress = mutableListOf<Pair<Long, Long>>()
        val result = api.uploadResumable(f, "b.zip", "folder-1", mapOf("fieldtick" to "1")) { s, t -> progress += s to t }
        assertThat(result.id).isEqualTo("file-1")

        val init = take()
        assertThat(init.method).isEqualTo("POST")
        assertThat(init.requestUrl!!.encodedPath).isEqualTo("/upload/drive/v3/files")
        assertThat(init.requestUrl!!.queryParameter("uploadType")).isEqualTo("resumable")
        assertThat(init.getHeader("X-Upload-Content-Length")).isEqualTo("1000")
        assertThat(init.getHeader("X-Upload-Content-Type")).isEqualTo("application/zip")
        val meta = init.body.readUtf8()
        assertThat(meta).contains("\"parents\":[\"folder-1\"]")
        assertThat(meta).contains("\"appProperties\":{\"fieldtick\":\"1\"}")

        val put = take()
        assertThat(put.method).isEqualTo("PUT")
        assertThat(put.getHeader("Content-Range")).isEqualTo("bytes 0-999/1000")
        assertThat(put.body.readByteArray()).isEqualTo(f.readBytes())
        assertThat(progress.last()).isEqualTo(1000L to 1000L)
    }

    @Test fun upload_resumesFrom308AndRecoversFrom503() = runBlocking<Unit> {
        val size = (2 * chunk + 1000).toInt()
        val f = randomFile(size)
        val data = f.readBytes()
        server.enqueue(sessionStart())
        // chunk 1 fully accepted
        server.enqueue(MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-${chunk - 1}"))
        // chunk 2: server error
        server.enqueue(MockResponse().setResponseCode(503))
        // status query: Drive actually stored only part of chunk 2
        val partial = chunk + 100_000
        server.enqueue(MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-${partial - 1}"))
        // remainder (from the acknowledged byte to the end) completes the upload
        server.enqueue(json(fileJson("file-2", "b.zip", size.toLong(), "2026-12-23T01:00:00Z"), 200))

        val result = api.uploadResumable(f, "b.zip", "folder-1")
        assertThat(result.id).isEqualTo("file-2")

        take() // init
        val c1 = take()
        assertThat(c1.getHeader("Content-Range")).isEqualTo("bytes 0-${chunk - 1}/$size")
        assertThat(c1.body.readByteArray()).isEqualTo(data.copyOfRange(0, chunk.toInt()))
        val c2 = take()
        assertThat(c2.getHeader("Content-Range")).isEqualTo("bytes $chunk-${2 * chunk - 1}/$size")
        val status = take()
        assertThat(status.getHeader("Content-Range")).isEqualTo("bytes */$size")
        assertThat(status.bodySize).isEqualTo(0)
        val c3 = take()
        assertThat(c3.getHeader("Content-Range")).isEqualTo("bytes $partial-${size - 1}/$size")
        assertThat(c3.body.readByteArray()).isEqualTo(data.copyOfRange(partial.toInt(), size))
        assertThat(server.requestCount).isEqualTo(5)
        assertThat(sleeps).hasSize(1) // one backoff after the 503
    }

    @Test fun upload_308WithoutRangeRestartsAtZero() = runBlocking<Unit> {
        val f = randomFile(500)
        server.enqueue(sessionStart())
        server.enqueue(MockResponse().setResponseCode(308)) // nothing persisted
        server.enqueue(json(fileJson("f", "b.zip", 500, "2026-12-23T01:00:00Z"), 201))
        api.uploadResumable(f, "b.zip", "folder")
        assertThat(sleeps).hasSize(1) // a non-advancing 308 backs off before resending
        take()
        assertThat(take().getHeader("Content-Range")).isEqualTo("bytes 0-499/500")
        assertThat(take().getHeader("Content-Range")).isEqualTo("bytes 0-499/500")
    }

    @Test fun upload_networkDropQueriesStatusAndResumes() = runBlocking<Unit> {
        val size = (chunk + 10).toInt()
        val f = randomFile(size)
        server.enqueue(sessionStart())
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-${chunk - 1}"))
        server.enqueue(json(fileJson("f", "b.zip", size.toLong(), "2026-12-23T01:00:00Z"), 201))
        assertThat(api.uploadResumable(f, "b.zip", "folder").id).isEqualTo("f")
        take() // init
        take() // dropped chunk
        assertThat(take().getHeader("Content-Range")).isEqualTo("bytes */$size")
        assertThat(take().getHeader("Content-Range")).isEqualTo("bytes $chunk-${size - 1}/$size")
    }

    @Test fun upload_statusQueryCanCompleteUpload() = runBlocking<Unit> {
        val f = randomFile(300)
        server.enqueue(sessionStart())
        server.enqueue(MockResponse().setResponseCode(502))
        server.enqueue(json(fileJson("done", "b.zip", 300, "2026-12-23T01:00:00Z"), 200)) // status: already complete
        assertThat(api.uploadResumable(f, "b.zip", "folder").id).isEqualTo("done")
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test fun upload_expiredSessionRestarts() = runBlocking<Unit> {
        val f = randomFile(300)
        server.enqueue(sessionStart())
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(sessionStart())
        server.enqueue(json(fileJson("f", "b.zip", 300, "2026-12-23T01:00:00Z"), 201))
        api.uploadResumable(f, "b.zip", "folder")
        assertThat(take().method).isEqualTo("POST")
        assertThat(take().method).isEqualTo("PUT")
        assertThat(take().method).isEqualTo("POST")
        assertThat(take().getHeader("Content-Range")).isEqualTo("bytes 0-299/300")
    }

    @Test fun upload_givesUpAfterMaxAttemptsWithRetryableError() {
        val f = randomFile(300)
        server.enqueue(sessionStart())
        repeat(10) { server.enqueue(MockResponse().setResponseCode(503)) }
        val e = assertThrows(DriveApiException::class.java) { runBlocking { api.uploadResumable(f, "b.zip", "folder") } }
        assertThat(e.retryable).isTrue()
    }

    @Test fun upload_nonRetryableErrorFailsImmediately() {
        val f = randomFile(300)
        server.enqueue(sessionStart())
        server.enqueue(json("""{"error":{"code":403,"errors":[{"reason":"storageQuotaExceeded"}]}}""", 403))
        val e = assertThrows(DriveApiException::class.java) { runBlocking { api.uploadResumable(f, "b.zip", "folder") } }
        assertThat(e.retryable).isFalse()
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test fun upload_resumesGivenSessionWithStatusQueryFirst() = runBlocking<Unit> {
        val f = randomFile(1000)
        val session = server.url("/upload/session?upload_id=old").toString()
        server.enqueue(MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-399"))
        server.enqueue(json(fileJson("f", "b.zip", 1000, "2026-12-23T01:00:00Z"), 201))
        val seen = mutableListOf<String>()
        api.uploadResumable(f, "b.zip", "folder", resumeSessionUrl = session, onSession = { seen += it })
        val status = take()
        assertThat(status.path).isEqualTo("/upload/session?upload_id=old")
        assertThat(status.getHeader("Content-Range")).isEqualTo("bytes */1000")
        val rest = take()
        assertThat(rest.getHeader("Content-Range")).isEqualTo("bytes 400-999/1000")
        assertThat(rest.body.readByteArray()).isEqualTo(f.readBytes().copyOfRange(400, 1000))
        assertThat(seen).isEmpty() // no new session
    }

    @Test fun upload_expiredResumeSessionStartsOver() = runBlocking<Unit> {
        val f = randomFile(100)
        server.enqueue(MockResponse().setResponseCode(404)) // status query on the old session
        server.enqueue(sessionStart())
        server.enqueue(json(fileJson("f", "b.zip", 100, "2026-12-23T01:00:00Z"), 201))
        val seen = mutableListOf<String>()
        api.uploadResumable(f, "b.zip", "folder", resumeSessionUrl = server.url("/upload/old").toString(), onSession = { seen += it })
        assertThat(seen).containsExactly(server.url("/upload/session?upload_id=xyz").toString())
    }

    @Test fun upload_nonAdvancing308BacksOffAndGivesUp() {
        val f = randomFile(100)
        server.enqueue(sessionStart())
        repeat(10) { server.enqueue(MockResponse().setResponseCode(308)) }
        val e = assertThrows(DriveApiException::class.java) { runBlocking { api.uploadResumable(f, "b.zip", "folder") } }
        assertThat(e.retryable).isTrue()
        assertThat(sleeps).isNotEmpty()
        assertThat(server.requestCount).isEqualTo(1 + 4) // maxAttempts = 4
    }

    @Test fun upload_fileDeletedMidUploadIsLocalError() {
        val f = randomFile((chunk + 10).toInt())
        server.enqueue(sessionStart())
        server.enqueue(MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-${chunk - 1}"))
        val e = assertThrows(DriveApiException::class.java) {
            runBlocking { api.uploadResumable(f, "b.zip", "folder") { sent, _ -> if (sent >= chunk) f.delete() } }
        }
        assertThat(e.reason).isEqualTo("localFile")
        assertThat(server.requestCount).isEqualTo(2) // no retries against Drive
    }

    @Test fun fileRegionBody_missingFileIsLocalFileException() {
        val body = FileRegionBody(File(tmp.root, "missing.zip"), 0, 10)
        assertThrows(LocalFileException::class.java) { body.writeTo(okio.Buffer()) }
    }

    @Test fun upload_transientTokenFailureKeepsSession() = runBlocking<Unit> {
        val f = randomFile(300)
        var calls = 0
        val flaky = object : AccessTokenSource {
            override suspend fun accessToken(forceRefresh: Boolean): String {
                calls++
                if (calls == 2) throw app.fieldtick.drive.auth.DriveAuthException("blip", signedOut = false, retryable = true)
                return "t"
            }
        }
        val api2 = DriveApi(OkHttpClient(), flaky, baseUrl = server.url("/").toString(), chunkSize = chunk, maxAttempts = 4, sleeper = {})
        server.enqueue(sessionStart())
        server.enqueue(MockResponse().setResponseCode(308)) // status query after the failed refresh: nothing stored
        server.enqueue(json(fileJson("f", "b.zip", 300, "2026-12-23T01:00:00Z"), 201))
        assertThat(api2.uploadResumable(f, "b.zip", "folder").id).isEqualTo("f")
        assertThat(take().method).isEqualTo("POST")
        assertThat(take().getHeader("Content-Range")).isEqualTo("bytes */300")
        assertThat(take().getHeader("Content-Range")).isEqualTo("bytes 0-299/300")
    }

    @Test fun ioRunsOnTheIoDispatcher() = runBlocking<Unit> {
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "drive-io-test") }
        val threads = mutableListOf<String>()
        val recording = object : AccessTokenSource {
            override suspend fun accessToken(forceRefresh: Boolean): String { threads += Thread.currentThread().name.substringBefore(" @"); return "t" }
        }
        try {
            val api2 = DriveApi(OkHttpClient(), recording, baseUrl = server.url("/").toString(), io = pool.asCoroutineDispatcher())
            server.enqueue(json("""{"files":[]}"""))
            server.enqueue(MockResponse().setBody("abc"))
            api2.findFolder()
            api2.download("x", File(tmp.root, "d.bin"))
            assertThat(threads).containsExactly("drive-io-test", "drive-io-test")
        } finally {
            pool.shutdown()
        }
    }

    @Test fun nextOffsetFromRange() {
        assertThat(DriveApi.nextOffsetFromRange(null)).isEqualTo(0)
        assertThat(DriveApi.nextOffsetFromRange("bytes=0-524287")).isEqualTo(524288)
        assertThat(DriveApi.nextOffsetFromRange("bytes=0-0")).isEqualTo(1)
    }

    @Test fun chunkSizeMustBeMultipleOf256k() {
        assertThrows(IllegalArgumentException::class.java) { DriveApi(OkHttpClient(), tokens, chunkSize = 1000) }
    }

    // ------------------------------------------------------------ download

    @Test fun download_writesFile() = runBlocking<Unit> {
        val bytes = Random(1).nextBytes(5000)
        server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes)))
        val dest = File(tmp.root, "out/restore.zip")
        api.download("file-1", dest, expectedSize = 5000)
        assertThat(dest.readBytes()).isEqualTo(bytes)
        assertThat(File(dest.path + ".part").exists()).isFalse()
        val req = take()
        assertThat(req.requestUrl!!.encodedPath).isEqualTo("/drive/v3/files/file-1")
        assertThat(req.requestUrl!!.queryParameter("alt")).isEqualTo("media")
        assertThat(req.getHeader("Range")).isNull()
    }

    @Test fun download_resumesWithRangeAfterTruncation() = runBlocking<Unit> {
        val bytes = Random(2).nextBytes(100_000)
        // First response claims the full length but the connection drops half-way; then honour Range.
        val s2 = MockWebServer()
        var first = true
        s2.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (first) {
                    first = false
                    return MockResponse().setBody(okio.Buffer().write(bytes)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                }
                val from = range!!.removePrefix("bytes=").removeSuffix("-").toInt()
                return MockResponse().setResponseCode(206).setBody(okio.Buffer().write(bytes, from, bytes.size - from))
            }
        }
        s2.start()
        try {
            val api2 = DriveApi(OkHttpClient(), tokens, baseUrl = s2.url("/").toString(), chunkSize = chunk, sleeper = { })
            val dest = File(tmp.root, "restore.zip")
            api2.download("f", dest, expectedSize = bytes.size.toLong())
            assertThat(dest.readBytes()).isEqualTo(bytes)
            assertThat(s2.requestCount).isEqualTo(2)
            s2.takeRequest()
            assertThat(s2.takeRequest().getHeader("Range")).matches("bytes=\\d+-")
        } finally {
            s2.shutdown()
        }
    }

    @Test fun download_sizeMismatchFails() {
        server.enqueue(MockResponse().setBody("short"))
        server.enqueue(MockResponse().setBody("short"))
        server.enqueue(MockResponse().setBody("short"))
        server.enqueue(MockResponse().setBody("short"))
        val dest = File(tmp.root, "x.zip")
        assertThrows(Exception::class.java) { runBlocking { api.download("f", dest, expectedSize = 10_000) } }
        assertThat(dest.exists()).isFalse()
    }
}
