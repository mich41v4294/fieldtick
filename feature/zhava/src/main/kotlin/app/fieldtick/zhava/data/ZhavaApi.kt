package app.fieldtick.zhava.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** Conditional-request validators remembered from an earlier answer. */
data class Validators(val etag: String? = null, val lastModified: String? = null) {
    val isEmpty: Boolean get() = etag == null && lastModified == null
}

sealed interface ApiResult {
    data class Ok(val body: String, val validators: Validators) : ApiResult
    /** 304: the cached copy is still current. */
    data object NotModified : ApiResult
    data class HttpError(val code: Int, val retryAfterMs: Long?) : ApiResult
    data class NetworkError(val message: String) : ApiResult
    /** Held back locally (back-off in force); nothing was sent. */
    data class Throttled(val untilMs: Long) : ApiResult
}

/**
 * Read-only HTTP client for the public Žhavá místa API.
 *
 * Politeness: shared [Politeness] gate (≤ 2 in flight, ≤ 1 start/s, back-off on 429/5xx), identical
 * concurrent GETs are coalesced into one request, conditional GET (`If-None-Match` /
 * `If-Modified-Since`) when validators are known, a descriptive User-Agent, and no cache busters.
 * No credentials are ever sent.
 */
class ZhavaApi(
    private val baseUrl: String = ZhavaUrls.SITE,
    userAgent: String,
    client: OkHttpClient? = null,
    private val politeness: Politeness = Politeness(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val ua = userAgent
    private val http: OkHttpClient = (client ?: OkHttpClient()).newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val inflight = HashMap<String, CompletableDeferred<ApiResult>>()

    val backoffUntilMs: Long get() = politeness.backoffUntilMs

    /** GET [pathAndQuery] (starting with "/api/…"). Never throws except for cancellation. */
    suspend fun get(pathAndQuery: String, validators: Validators = Validators()): ApiResult {
        val url = baseUrl.trimEnd('/') + pathAndQuery
        val key = url + "|" + validators.etag + "|" + validators.lastModified
        val (deferred, owner) = synchronized(inflight) {
            inflight[key]?.let { it to false } ?: CompletableDeferred<ApiResult>().also { inflight[key] = it }.let { it to true }
        }
        if (!owner) return deferred.await()
        return try {
            val r = fetch(url, validators)
            deferred.complete(r)
            r
        } catch (t: Throwable) {
            // Waiters must not inherit the owner's cancellation.
            deferred.complete(ApiResult.NetworkError(t.message ?: t.javaClass.simpleName))
            throw t
        } finally {
            synchronized(inflight) { inflight.remove(key) }
        }
    }

    private suspend fun fetch(url: String, validators: Validators): ApiResult {
        val until = politeness.backoffUntilMs
        // A long back-off (e.g. Retry-After: 600) answers locally instead of parking the caller.
        if (until - now() > MAX_WAIT_FOR_BACKOFF_MS) return ApiResult.Throttled(until)
        return politeness.run {
            val req = Request.Builder()
                .url(url.toHttpUrl())
                .header("User-Agent", ua)
                .header("Accept", "application/json")
                // Their PHP backend answers JSON for AJAX-style requests; the web map sends this too.
                .header("X-Requested-With", "XMLHttpRequest")
                .apply {
                    validators.etag?.let { header("If-None-Match", it) }
                    validators.lastModified?.let { header("If-Modified-Since", it) }
                }
                .get()
                .build()
            try {
                withContext(Dispatchers.IO) { http.newCall(req).await().use { resp -> handle(resp) } }
            } catch (e: IOException) {
                politeness.onFailure()
                ApiResult.NetworkError(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun handle(resp: Response): ApiResult {
        val code = resp.code
        return when {
            code == 304 -> { politeness.onSuccess(); ApiResult.NotModified }
            code in 200..299 -> {
                val body = resp.body?.string().orEmpty()
                politeness.onSuccess()
                ApiResult.Ok(body, Validators(resp.header("ETag"), resp.header("Last-Modified")))
            }
            code == 429 || code >= 500 -> {
                val ra = Politeness.parseRetryAfter(resp.header("Retry-After"), now())
                politeness.onFailure(ra)
                ApiResult.HttpError(code, ra)
            }
            // 4xx other than 429: our request (or the item) is wrong; no back-off.
            else -> ApiResult.HttpError(code, null)
        }
    }

    companion object {
        const val MAX_WAIT_FOR_BACKOFF_MS = 15_000L

        fun userAgent(appVersion: String) = "FieldTick/$appVersion (Android; personal viewer)"
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(
        object : Callback {
            override fun onResponse(call: Call, response: Response) {
                cont.resume(response) { _, r, _ -> r.close() }
            }

            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isCancelled) cont.resumeWithException(e)
            }
        },
    )
}
