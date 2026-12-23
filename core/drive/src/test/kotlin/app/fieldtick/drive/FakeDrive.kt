package app.fieldtick.drive

import android.content.Intent
import app.fieldtick.data.backup.BackupArchive
import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.drive.auth.DriveAuth
import app.fieldtick.drive.auth.DriveAuthException
import app.fieldtick.drive.work.BackupScheduler
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import kotlin.random.Random

/** In-memory Google Drive v3 (just the endpoints FieldTick uses), served by MockWebServer. */
class FakeDrive : Dispatcher() {
    data class FakeFile(
        val id: String,
        val name: String,
        val parents: List<String>,
        val mimeType: String,
        val appProperties: Map<String, String>,
        val bytes: ByteArray,
        val createdMs: Long,
        var trashed: Boolean = false,
    )

    private class Session(val meta: JsonObject, val total: Long, val data: ByteArrayOutputStream = ByteArrayOutputStream())

    val server = MockWebServer().also { it.dispatcher = this }
    val files = linkedMapOf<String, FakeFile>()
    private val sessions = mutableMapOf<String, Session>()
    private var nextId = 1
    private var clock = 1_766_000_000_000L
    var corruptMd5 = false
    /** Number of upload chunk PUTs that succeed; afterwards every session PUT gets 503. */
    var chunkBudget = Int.MAX_VALUE
    /** Answer upload initiation with 403 storageQuotaExceeded. */
    var quotaExceeded = false
    private fun tick(): Long { clock += 1000; return clock }
    val requests = mutableListOf<String>()

    fun start() = server.start()
    fun stop() = server.shutdown()
    val baseUrl: String get() = server.url("/").toString()

    fun folders() = files.values.filter { it.mimeType == FOLDER && !it.trashed }
    fun backupsIn(folder: String) = files.values.filter { folder in it.parents && !it.trashed }

    /** Adds a file directly (e.g. a foreign file or an old backup). */
    fun put(name: String, parent: String, props: Map<String, String> = emptyMap(), bytes: ByteArray = ByteArray(10), mime: String = "application/zip"): FakeFile =
        FakeFile("id${nextId++}", name, listOf(parent), mime, props, bytes, tick()).also { files[it.id] = it }

    @Synchronized
    override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        val path = url.encodedPath
        requests += "${request.method} $path"
        return when {
            request.method == "GET" && path == "/drive/v3/files" -> list(url.queryParameter("q").orEmpty())
            request.method == "GET" && path.startsWith("/drive/v3/files/") -> {
                val f = files[path.substringAfterLast('/')] ?: return notFound()
                if (url.queryParameter("alt") == "media") {
                    val from = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                    MockResponse().setResponseCode(if (from > 0) 206 else 200).setBody(okio.Buffer().write(f.bytes, from, f.bytes.size - from))
                } else {
                    json(fileJson(f))
                }
            }
            request.method == "POST" && path == "/drive/v3/files" -> {
                val meta = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                val f = FakeFile("id${nextId++}", meta.str("name")!!, listOf("root"), meta.str("mimeType")!!, emptyMap(), ByteArray(0), tick())
                files[f.id] = f
                json("""{"id":"${f.id}"}""")
            }
            request.method == "POST" && path == "/upload/drive/v3/files" && quotaExceeded ->
                json("""{"error":{"code":403,"errors":[{"reason":"storageQuotaExceeded"}]}}""", 403)
            request.method == "POST" && path == "/upload/drive/v3/files" -> {
                val sid = "s${nextId++}"
                sessions[sid] = Session(Json.parseToJsonElement(request.body.readUtf8()).jsonObject, request.getHeader("X-Upload-Content-Length")!!.toLong())
                MockResponse().setHeader("Location", server.url("/upload/session/$sid").toString())
            }
            request.method == "PUT" && path.startsWith("/upload/session/") -> upload(sessions[path.substringAfterLast('/')] ?: return notFound(), request)
            request.method == "DELETE" && path.startsWith("/drive/v3/files/") ->
                if (files.remove(path.substringAfterLast('/')) != null) MockResponse().setResponseCode(204) else notFound()
            else -> MockResponse().setResponseCode(400)
        }
    }

    private fun upload(s: Session, request: RecordedRequest): MockResponse {
        val range = request.getHeader("Content-Range")!!.removePrefix("bytes ")
        if (chunkBudget <= 0) return MockResponse().setResponseCode(503)
        if (!range.startsWith("*")) chunkBudget--
        if (!range.startsWith("*")) {
            val start = range.substringBefore('-').toLong()
            check(start == s.data.size().toLong()) { "non-contiguous upload: $range after ${s.data.size()}" }
            s.data.write(request.body.readByteArray())
        }
        if (s.data.size().toLong() < s.total) {
            return MockResponse().setResponseCode(308).apply { if (s.data.size() > 0) setHeader("Range", "bytes=0-${s.data.size() - 1}") }
        }
        val props = (s.meta["appProperties"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content }.orEmpty()
        val parents = s.meta["parents"]!!.toString().trim('[', ']').split(',').map { it.trim('"') }
        val f = FakeFile("id${nextId++}", s.meta.str("name")!!, parents, s.meta.str("mimeType")!!, props, s.data.toByteArray(), tick())
        files[f.id] = f
        return json(fileJson(f), 200)
    }

    private fun list(q: String): MockResponse {
        val matches = if (q.contains("mimeType = '$FOLDER'")) {
            val name = Regex("name = '((?:[^'\\\\]|\\\\.)*)'").find(q)!!.groupValues[1].replace("\\'", "'").replace("\\\\", "\\")
            folders().filter { it.name == name }
        } else {
            val parent = Regex("'([^']+)' in parents").find(q)!!.groupValues[1]
            backupsIn(parent).sortedByDescending { it.createdMs }
        }
        return json("""{"files":[${matches.joinToString(",") { fileJson(it) }}]}""")
    }

    private fun fileJson(f: FakeFile): String {
        val md5 = MessageDigest.getInstance("MD5").digest(f.bytes).joinToString("") { "%02x".format(it) }
            .let { if (corruptMd5) "0".repeat(32) else it }
        val props = f.appProperties.entries.joinToString(",") { "\"${it.key}\":\"${it.value}\"" }
        return """{"id":"${f.id}","name":"${f.name}","size":"${f.bytes.size}","createdTime":"${Instant.ofEpochMilli(f.createdMs)}",""" +
            """"md5Checksum":"$md5","mimeType":"${f.mimeType}","trashed":${f.trashed},"appProperties":{$props}}"""
    }

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun notFound() = json("""{"error":{"code":404,"message":"File not found"}}""", 404)
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content

    companion object { const val FOLDER = "application/vnd.google-apps.folder" }
}

class FakeAuth(var signedIn: Boolean = true, var email: String? = "prospector@example.com") : DriveAuth {
    var revoked = false
    var signOuts = 0
    override val isSignedIn get() = signedIn
    override fun accountEmail() = email
    override fun createSignInIntent() = Intent("fake.SIGN_IN")
    override suspend fun completeSignIn(data: Intent?): String? {
        if (data == null) throw DriveAuthException("Sign-in was cancelled.", signedOut = true, retryable = false)
        signedIn = true
        return email
    }
    override suspend fun signOut() { signedIn = false; signOuts++ }
    override suspend fun accessToken(forceRefresh: Boolean): String {
        if (revoked) {
            signedIn = false
            throw DriveAuthException("Google access expired or was revoked.", signedOut = true, retryable = false)
        }
        return "token"
    }
}

class FakeArchives(private val size: Int = 700_000) : ArchiveSource {
    val created = mutableListOf<File>()
    val createdBytes = mutableListOf<ByteArray>()
    var staged: ByteArray? = null
    /** If set, createArchive suspends until it completes (to hold the manager's lock). */
    var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
    private var n = 0
    /** Snapshot time written into the manifest (tests set it to their clock). */
    var createdAt = 1_766_400_000_000
    val manifest get() = BackupManifest(format = 1, createdAt = createdAt, dbVersion = 3, sessions = 12, finds = 4, rockMeasurements = 2, spectra = 1, photos = 3)

    override suspend fun createArchive(dir: File): BackupArchive {
        entered.complete(Unit)
        gate?.await()
        dir.mkdirs()
        val bytes = Random(n).nextBytes(size)
        val f = File(dir, "fieldtick-backup-${n++}.zip").apply { writeBytes(bytes) }
        created += f
        createdBytes += bytes
        return BackupArchive(f, manifest)
    }

    /** Last local data change; null = unchanged since any snapshot. */
    var changedAt: Long? = null

    override suspend fun dataChangedSince(wallMs: Long): Boolean = changedAt?.let { it > wallMs } ?: false

    override suspend fun stageRestore(zip: File): BackupManifest {
        staged = zip.readBytes()
        return manifest
    }
}

class FakeScheduler : BackupScheduler {
    val calls = mutableListOf<String>()
    var lastPeriodic: DriveSchedule? = null
    override fun applyPeriodic(schedule: DriveSchedule) { calls += "periodic:${schedule.periodicEnabled}"; lastPeriodic = schedule }
    override fun enqueueNow() { calls += "now" }
    override fun enqueueAfterSession(schedule: DriveSchedule) { calls += "afterSession" }
    override fun cancelOneOff() { calls += "cancelOneOff" }
    override fun cancelAll() { calls += "cancelAll" }
}
