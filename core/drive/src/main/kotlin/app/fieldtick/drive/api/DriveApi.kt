package app.fieldtick.drive.api

import app.fieldtick.drive.DriveConfig
import app.fieldtick.drive.auth.AccessTokenSource
import app.fieldtick.drive.auth.DriveAuthException
import app.fieldtick.net.PacerPolicy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.time.Instant
import kotlin.random.Random

/** A Drive file resource (the subset FieldTick requests). */
data class DriveFile(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val createdAt: Long,
    val md5: String?,
    val mimeType: String?,
    val appProperties: Map<String, String>,
)

/**
 * A Drive API failure. [code] is the HTTP status (0 for network errors), [reason] Google's error reason
 * (e.g. `storageQuotaExceeded`), [retryable] whether trying again later may help.
 */
class DriveApiException(
    message: String,
    val code: Int,
    val reason: String? = null,
    val retryable: Boolean,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Minimal Google Drive REST v3 client on OkHttp (no Google client libraries, no Play services).
 *
 * Every request carries a fresh bearer token from [tokens]; a 401 triggers one forced refresh.
 * Idempotent requests are retried on network errors, 5xx, 429 and rate-limit 403s with exponential
 * backoff. Uploads use the resumable protocol and continue from the last byte Drive acknowledged.
 */
class DriveApi(
    http: OkHttpClient,
    private val tokens: AccessTokenSource,
    baseUrl: String = DriveConfig.DRIVE_BASE_URL,
    /** Upload chunk size; must be a multiple of 256 KiB. */
    private val chunkSize: Long = DEFAULT_CHUNK,
    /** Consecutive failed attempts (without progress) before giving up. */
    private val maxAttempts: Int = 8,
    private val backoffBaseMs: Long = 1_000,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    /** All network and file I/O runs here, whatever dispatcher the caller uses (e.g. Main from a ViewModel). */
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Exponential back-off 1x..32x [backoffBaseMs]; the shared policy type, one formula for every cooldown. */
    private val backoffPolicy = PacerPolicy(minIntervalMs = 0, baseBackoffMs = backoffBaseMs, maxBackoffMs = backoffBaseMs * 32)

    init {
        require(chunkSize > 0 && chunkSize % CHUNK_GRANULARITY == 0L) { "chunkSize must be a multiple of 256 KiB" }
    }

    // Drive answers 308 "Resume Incomplete" to upload chunks; it must never be treated as a redirect.
    // (Upload chunk bodies are one-shot, so OkHttp never silently re-sends a chunk after a dropped
    // connection; we ask Drive what it stored instead. Connect-time route fallback stays enabled.)
    private val http: OkHttpClient = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val base: HttpUrl = baseUrl.toHttpUrl()

    // ---------------------------------------------------------------- folders

    /** Id of the oldest non-trashed folder [name] this app created (anywhere in My Drive), or null. */
    suspend fun findFolder(name: String = DriveConfig.FOLDER_NAME): String? = withContext(io) {
        // No "'root' in parents": drive.file only shows our own files, and the user may have moved the folder.
        val q = "name = '${escapeQuery(name)}' and mimeType = '$FOLDER_MIME' and trashed = false"
        val url = filesUrl().addQueryParameter("q", q).addQueryParameter("spaces", "drive")
            .addQueryParameter("orderBy", "createdTime").addQueryParameter("pageSize", "10")
            .addQueryParameter("fields", "files(id,name,createdTime)").build()
        val json = requestJson(retry = true) { Request.Builder().url(url).get() }
        json["files"]?.jsonArray?.firstOrNull()?.jsonObject?.str("id")
    }

    /** Finds [name] or creates it in the Drive root. */
    suspend fun findOrCreateFolder(name: String = DriveConfig.FOLDER_NAME): String = withContext(io) {
        findFolder(name)?.let { return@withContext it }
        val meta = JsonObject(mapOf("name" to JsonPrimitive(name), "mimeType" to JsonPrimitive(FOLDER_MIME)))
        val url = filesUrl().addQueryParameter("fields", "id").build()
        // Not retried blindly (POST would create duplicates); a later run finds the folder instead.
        val json = requestJson(retry = false) { Request.Builder().url(url).post(meta.toString().toRequestBody(JSON)) }
        json.str("id") ?: throw DriveApiException("Drive did not return a folder id", 200, retryable = true)
    }

    /** Checks that [folderId] still exists and isn't trashed. */
    suspend fun folderExists(folderId: String): Boolean = withContext(io) {
        try {
            val url = filesUrl(folderId).addQueryParameter("fields", "id,trashed").build()
            val json = requestJson(retry = true) { Request.Builder().url(url).get() }
            json["trashed"]?.jsonPrimitive?.contentOrNull != "true"
        } catch (e: DriveApiException) {
            if (e.code == 404) false else throw e
        }
    }

    // ---------------------------------------------------------------- listing / delete

    /** All non-trashed files directly inside [folderId], newest first (follows pagination). */
    suspend fun listFolder(folderId: String): List<DriveFile> = withContext(io) {
        val out = mutableListOf<DriveFile>()
        var pageToken: String? = null
        do {
            val url = filesUrl()
                .addQueryParameter("q", "'${escapeQuery(folderId)}' in parents and trashed = false")
                .addQueryParameter("spaces", "drive")
                .addQueryParameter("orderBy", "createdTime desc")
                .addQueryParameter("pageSize", "100")
                .addQueryParameter("fields", "nextPageToken,files($FILE_FIELDS)")
                .apply { pageToken?.let { addQueryParameter("pageToken", it) } }
                .build()
            val json = requestJson(retry = true) { Request.Builder().url(url).get() }
            json["files"]?.jsonArray?.forEach { out += parseFile(it.jsonObject) }
            pageToken = json.str("nextPageToken")
        } while (pageToken != null)
        out.sortedByDescending { it.createdAt }
    }

    suspend fun getFile(fileId: String): DriveFile = withContext(io) {
        val url = filesUrl(fileId).addQueryParameter("fields", FILE_FIELDS).build()
        parseFile(requestJson(retry = true) { Request.Builder().url(url).get() })
    }

    /** Permanently deletes [fileId]. Already-deleted files count as success. */
    suspend fun delete(fileId: String): Unit = withContext(io) {
        val url = filesUrl(fileId).build()
        try {
            execute(retry = true) { Request.Builder().url(url).delete() }.close()
        } catch (e: DriveApiException) {
            if (e.code != 404) throw e
        }
    }

    // ---------------------------------------------------------------- download

    /**
     * Downloads [fileId] into [dest] (via `dest.part`, resuming with a Range request after network errors).
     * [onProgress] receives (bytesSoFar, totalOrMinus1).
     */
    suspend fun download(fileId: String, dest: File, expectedSize: Long = -1, onProgress: (Long, Long) -> Unit = { _, _ -> }): Unit = withContext(io) {
        val part = File(dest.path + ".part")
        part.delete()
        dest.parentFile?.mkdirs()
        val url = filesUrl(fileId).addQueryParameter("alt", "media").build()
        var failures = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val have = part.length()
            if (expectedSize in 0..have && have > 0) break
            try {
                val resp = execute(retry = false) {
                    Request.Builder().url(url).get().apply { if (have > 0) header("Range", "bytes=$have-") }
                }
                resp.use { r ->
                    val append = have > 0 && r.code == 206
                    if (!append) part.delete() // server ignored the range: start over
                    val start = if (append) have else 0L
                    val body = r.body ?: throw DriveApiException("Empty download", r.code, retryable = true)
                    val total = if (expectedSize >= 0) expectedSize else body.contentLength().let { if (it >= 0) it + start else -1 }
                    FileOutputStream(part, append).use { out ->
                        val input = body.byteStream()
                        val buf = ByteArray(64 * 1024)
                        var done = start
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            onProgress(done, total)
                        }
                    }
                }
                if (expectedSize < 0 || part.length() >= expectedSize) break
                throw IOException("Download ended early (${part.length()} of $expectedSize bytes)")
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (e is DriveApiException && !e.retryable) throw e
                if (part.length() > have) failures = 0 // progress was made: only count consecutive dead attempts
                if (++failures >= maxAttempts) throw asRetryable(e)
                backoff(failures)
            }
        }
        if (expectedSize >= 0 && part.length() != expectedSize) {
            throw DriveApiException("Downloaded size ${part.length()} does not match $expectedSize", 0, retryable = true)
        }
        dest.delete()
        if (!part.renameTo(dest)) throw IOException("Cannot move download into place")
    }

    // ---------------------------------------------------------------- resumable upload

    /**
     * Uploads [file] as [name] into [parentId] with the resumable protocol. After a network error or 5xx
     * the session status is queried and the upload continues from the last byte Drive acknowledged; an
     * expired session (404/410) restarts the upload. [onProgress] receives (bytesSent, total).
     */
    suspend fun uploadResumable(
        file: File,
        name: String,
        parentId: String,
        appProperties: Map<String, String> = emptyMap(),
        mimeType: String = "application/zip",
        /** Session URL of an earlier, interrupted upload of the same [file] (e.g. from a stopped worker). */
        resumeSessionUrl: String? = null,
        /** Called with the session URL as soon as a session exists, so the caller can persist it. */
        onSession: (String) -> Unit = {},
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): DriveFile = withContext(io) {
        uploadLoop(file, name, parentId, appProperties, mimeType, resumeSessionUrl, onSession, onProgress)
    }

    private suspend fun uploadLoop(
        file: File,
        name: String,
        parentId: String,
        appProperties: Map<String, String>,
        mimeType: String,
        resumeSessionUrl: String?,
        onSession: (String) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): DriveFile {
        val total = file.length()
        require(total > 0) { "Refusing to upload an empty file" }
        var session: HttpUrl? = resumeSessionUrl?.toHttpUrlOrNull()
        var offset = 0L
        var needStatus = session != null // resuming: first ask Drive how much it already has
        var failures = 0
        var highWater = 0L // failures reset only when Drive acknowledges bytes it never had before
        var forceRefresh = false

        fun progressed(newOffset: Long) {
            if (newOffset > highWater) {
                highWater = newOffset
                failures = 0
            }
        }

        suspend fun fail(e: Exception, retryableCause: Boolean = true) {
            if (!retryableCause) throw e
            if (++failures >= maxAttempts) throw asRetryable(e)
            backoff(failures)
        }

        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                if (file.length() != total) throw localFileError(file, null)
                val currentSession = session ?: initiateUpload(name, parentId, appProperties, mimeType, total).also {
                    session = it
                    offset = 0
                    needStatus = false
                    onSession(it.toString())
                }
                if (needStatus) {
                    val token = tokens.accessToken(forceRefresh).also { forceRefresh = false }
                    val req = Request.Builder().url(currentSession).bearer(token)
                        .header("Content-Range", "bytes */$total")
                        .put(ByteArray(0).toRequestBody(null))
                        .build()
                    val r = http.newCall(req).await()
                    val handled = r.use { handleUploadResponse(it, total) }
                    when (handled) {
                        is UploadStep.Done -> return handled.file.also { onProgress(total, total) }
                        is UploadStep.Continue -> {
                            progressed(handled.nextOffset)
                            offset = handled.nextOffset
                            needStatus = false
                            onProgress(offset, total)
                        }
                        UploadStep.Unauthorized -> { forceRefresh = true; fail(DriveApiException("Unauthorized", 401, retryable = true)) }
                        UploadStep.SessionExpired -> { session = null; fail(DriveApiException("Upload session expired", 404, retryable = true)) }
                        is UploadStep.Failed -> fail(handled.error, handled.error.retryable)
                    }
                    continue
                }
                if (offset >= total) {
                    // Everything acknowledged but no final response seen yet: ask for the file resource.
                    needStatus = true
                    fail(DriveApiException("Upload not finalized", 0, retryable = true))
                    continue
                }
                val end = minOf(offset + chunkSize, total) // exclusive
                val chunkStart = offset
                val token = tokens.accessToken(forceRefresh).also { forceRefresh = false }
                val req = Request.Builder().url(currentSession).bearer(token)
                    .header("Content-Range", "bytes $chunkStart-${end - 1}/$total")
                    .put(FileRegionBody(file, chunkStart, end - chunkStart) { sent -> onProgress(chunkStart + sent, total) })
                    .build()
                val step = http.newCall(req).await().use { handleUploadResponse(it, total) }
                when (step) {
                    is UploadStep.Done -> return step.file.also { onProgress(total, total) }
                    is UploadStep.Continue -> {
                        val advanced = step.nextOffset > offset
                        offset = step.nextOffset
                        onProgress(offset, total)
                        // A 308 that doesn't advance (e.g. no Range header → back to 0) must back off, not spin.
                        if (advanced) progressed(offset) else fail(DriveApiException("Drive accepted no data", 308, retryable = true))
                    }
                    UploadStep.Unauthorized -> { forceRefresh = true; needStatus = true; fail(DriveApiException("Unauthorized", 401, retryable = true)) }
                    UploadStep.SessionExpired -> { session = null; fail(DriveApiException("Upload session expired", 404, retryable = true)) }
                    is UploadStep.Failed -> { needStatus = true; fail(step.error, step.error.retryable) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: DriveApiException) {
                throw e // from fail(): non-retryable or out of attempts
            } catch (e: LocalFileException) {
                throw localFileError(file, e)
            } catch (e: DriveAuthException) {
                // A failed token refresh (e.g. network blip) keeps the session; only a lost grant aborts.
                if (!e.retryable) throw e
                needStatus = session != null
                fail(DriveApiException(e.message ?: "Token refresh failed", 0, retryable = true, cause = e))
            } catch (e: IOException) {
                // Network error mid-chunk: find out what Drive actually received before continuing.
                needStatus = session != null
                fail(networkError(e))
            }
        }
    }

    private sealed interface UploadStep {
        data class Done(val file: DriveFile) : UploadStep
        data class Continue(val nextOffset: Long) : UploadStep
        data object Unauthorized : UploadStep
        data object SessionExpired : UploadStep
        data class Failed(val error: DriveApiException) : UploadStep
    }

    private fun handleUploadResponse(r: Response, total: Long): UploadStep = when (r.code) {
        200, 201 -> UploadStep.Done(parseFile(parseJson(r.body?.string().orEmpty())))
        308 -> UploadStep.Continue(nextOffsetFromRange(r.header("Range")))
        401 -> UploadStep.Unauthorized
        404, 410 -> UploadStep.SessionExpired
        else -> UploadStep.Failed(errorFrom(r))
    }

    private suspend fun initiateUpload(name: String, parentId: String, appProperties: Map<String, String>, mimeType: String, total: Long): HttpUrl {
        val meta = JsonObject(
            mapOf(
                "name" to JsonPrimitive(name),
                "parents" to JsonArray(listOf(JsonPrimitive(parentId))),
                "mimeType" to JsonPrimitive(mimeType),
                "appProperties" to JsonObject(appProperties.mapValues { JsonPrimitive(it.value) }),
            ),
        )
        val url = base.newBuilder().addPathSegments("upload/drive/v3/files")
            .addQueryParameter("uploadType", "resumable")
            .addQueryParameter("fields", FILE_FIELDS)
            .build()
        val r = execute(retry = true) {
            Request.Builder().url(url)
                .header("X-Upload-Content-Type", mimeType)
                .header("X-Upload-Content-Length", total.toString())
                .post(meta.toString().toRequestBody(JSON))
        }
        r.use {
            val location = it.header("Location") ?: throw DriveApiException("Drive returned no upload session", it.code, retryable = true)
            return base.resolve(location) ?: throw DriveApiException("Invalid upload session URL", it.code, retryable = false)
        }
    }

    // ---------------------------------------------------------------- plumbing

    private suspend fun requestJson(retry: Boolean, build: () -> Request.Builder): JsonObject =
        execute(retry, build).use { parseJson(it.body?.string().orEmpty()) }

    /**
     * Sends a request with auth. Returns only 2xx responses (caller closes); otherwise throws
     * [DriveApiException]. With [retry], transient failures are retried with backoff.
     */
    private suspend fun execute(retry: Boolean, build: () -> Request.Builder): Response {
        var failures = 0
        var refreshed = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val error: DriveApiException = try {
                val token = tokens.accessToken(forceRefresh = refreshed && failures == 0)
                val r = http.newCall(build().bearer(token).build()).await()
                if (r.isSuccessful) return r
                val err = r.use { errorFrom(it) }
                if (err.code == 401 && !refreshed) {
                    refreshed = true
                    continue // retry once with a force-refreshed token (failures stays 0)
                }
                err
            } catch (e: CancellationException) {
                throw e
            } catch (e: DriveApiException) {
                e
            } catch (e: IOException) {
                networkError(e)
            }
            if (!retry || !error.retryable || ++failures >= maxAttempts) throw error
            backoff(failures)
        }
    }

    private suspend fun backoff(failures: Int) {
        val exp = backoffPolicy.backoffAfter(failures)
        sleeper(exp + Random.nextLong(0, exp / 4 + 1))
    }

    private fun filesUrl(id: String? = null): HttpUrl.Builder =
        base.newBuilder().addPathSegments("drive/v3/files").apply { id?.let { addPathSegment(it) } }

    private fun Request.Builder.bearer(token: String) = header("Authorization", "Bearer $token")

    companion object {
        const val CHUNK_GRANULARITY = 256L * 1024
        const val DEFAULT_CHUNK = 32 * CHUNK_GRANULARITY // 8 MiB
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        const val FILE_FIELDS = "id,name,size,createdTime,md5Checksum,mimeType,appProperties"
        private val JSON = "application/json; charset=UTF-8".toMediaType()
        private val RETRYABLE_403 = setOf("rateLimitExceeded", "userRateLimitExceeded", "backendError", "internalError")
        private val parser = Json { ignoreUnknownKeys = true }

        /** Escapes a value for a single-quoted Drive query string literal. */
        fun escapeQuery(s: String): String = s.replace("\\", "\\\\").replace("'", "\\'")

        /** `Range: bytes=0-N` → N+1; a missing header means nothing was stored yet → 0. */
        fun nextOffsetFromRange(header: String?): Long {
            if (header.isNullOrBlank()) return 0
            // end + 1 must not overflow: a hostile 63-bit end would otherwise become a negative offset.
            val end = header.substringAfterLast('-').trim().toLongOrNull()?.takeIf { it in 0 until Long.MAX_VALUE }
                ?: throw DriveApiException("Unparseable Range header: $header", 308, retryable = true)
            return end + 1
        }

        fun parseJson(text: String): JsonObject = try {
            parser.parseToJsonElement(text.ifBlank { "{}" }).jsonObject
        } catch (e: Exception) {
            throw DriveApiException("Unexpected response from Drive", 0, retryable = true, cause = e)
        }

        fun parseFile(o: JsonObject): DriveFile = DriveFile(
            id = o.str("id") ?: throw DriveApiException("File without id", 0, retryable = false),
            name = o.str("name").orEmpty(),
            sizeBytes = o.str("size")?.toLongOrNull() ?: -1, // int64 is a JSON string in Drive v3
            createdAt = o.str("createdTime")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0,
            md5 = o.str("md5Checksum"),
            mimeType = o.str("mimeType"),
            appProperties = (o["appProperties"] as? JsonObject)?.mapNotNull { (k, v) ->
                (v as? JsonPrimitive)?.contentOrNull?.let { k to it }
            }?.toMap().orEmpty(),
        )

        fun errorFrom(r: Response): DriveApiException {
            val body = runCatching { r.body?.string() }.getOrNull().orEmpty()
            val err = runCatching { parser.parseToJsonElement(body).jsonObject["error"] as? JsonObject }.getOrNull()
            val reason = (err?.get("errors") as? JsonArray)?.firstOrNull()?.let { (it as? JsonObject)?.str("reason") }
                ?: err?.str("status")
            val apiMessage = err?.str("message")
            val code = r.code
            val retryable = code >= 500 || code == 429 || code == 408 || (code == 403 && reason in RETRYABLE_403)
            val message = when {
                code == 403 && reason == "storageQuotaExceeded" -> "Your Google Drive is full. Free some space or lower the number of kept backups."
                code == 403 && reason in RETRYABLE_403 -> "Google Drive is rate-limiting requests; will retry later."
                code == 401 -> "Google Drive rejected the sign-in. Connect the account again."
                code == 403 && (reason == "accessNotConfigured" || reason == "SERVICE_DISABLED") ->
                    "The Google Drive API is not enabled in your Google Cloud project (see setup guide)."
                code == 404 -> "Not found on Google Drive."
                code >= 500 -> "Google Drive is temporarily unavailable (HTTP $code)."
                else -> "Google Drive error HTTP $code${apiMessage?.let { ": $it" } ?: ""}"
            }
            return DriveApiException(message, code, reason, retryable)
        }

        fun networkError(e: IOException): DriveApiException = when (e) {
            is DriveApiException -> e
            is UnknownHostException, is ConnectException -> DriveApiException(
                "No connection to Google Drive. Check the internet connection (on GrapheneOS also the app's Network permission).",
                0, retryable = true, cause = e,
            )
            is InterruptedIOException -> DriveApiException("Connection to Google Drive timed out.", 0, retryable = true, cause = e)
            else -> DriveApiException("Network error talking to Google Drive: ${e.message ?: e.javaClass.simpleName}", 0, retryable = true, cause = e)
        }

        /**
         * The local archive vanished or changed mid-upload (e.g. cache cleared). Not worth retrying this
         * upload, but a fresh backup may succeed, hence retryable.
         */
        private fun localFileError(file: File, cause: Throwable?) =
            DriveApiException("The local backup file ${file.name} changed or disappeared during upload.", 0, "localFile", retryable = true, cause = cause)

        private fun asRetryable(e: Exception): DriveApiException = when (e) {
            is DriveApiException -> e
            is IOException -> networkError(e)
            else -> DriveApiException(e.message ?: "Drive error", 0, retryable = true, cause = e)
        }

        private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
