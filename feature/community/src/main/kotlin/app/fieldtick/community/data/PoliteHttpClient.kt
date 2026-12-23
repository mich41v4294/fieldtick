package app.fieldtick.community.data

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

/** A read-only GET against one server (implemented by [PoliteHttpClient]; faked in tests). */
interface HttpGetter {
    /** GET [pathAndQuery] relative to the server's base URL. Never throws except for cancellation. */
    suspend fun get(pathAndQuery: String, validators: Validators = Validators()): ApiResult
}

/**
 * Read-only HTTP client for one community server, shared by every source:
 * - one [RequestGate] per server (≤ N in flight, spaced starts, back-off on 429/5xx/network errors);
 * - identical concurrent GETs are coalesced into one request;
 * - conditional GET (`If-None-Match` / `If-Modified-Since`) when validators are known;
 * - a descriptive User-Agent, no cache busters, no credentials ever.
 *
 * [extraHeaders] carries per-server quirks (e.g. Žhavá místa's `X-Requested-With`).
 */
class PoliteHttpClient(
    private val baseUrl: String,
    userAgent: String,
    client: OkHttpClient? = null,
    private val gate: RequestGate = RequestGate(),
    private val now: () -> Long = System::currentTimeMillis,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val accept: String = "application/json",
) : HttpGetter {
    private val ua = userAgent
    private val http: OkHttpClient = (client ?: OkHttpClient()).newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val inflight = HashMap<String, CompletableDeferred<ApiResult>>()

    val backoffUntilMs: Long get() = gate.backoffUntilMs

    override suspend fun get(pathAndQuery: String, validators: Validators): ApiResult {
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
        val until = gate.backoffUntilMs
        // A long back-off (e.g. Retry-After: 600) answers locally instead of parking the caller.
        if (until - now() > MAX_WAIT_FOR_BACKOFF_MS) return ApiResult.Throttled(until)
        return gate.run {
            val req = Request.Builder()
                .url(url.toHttpUrl())
                .header("User-Agent", ua)
                .header("Accept", accept)
                .apply {
                    for ((k, v) in extraHeaders) header(k, v)
                    validators.etag?.let { header("If-None-Match", it) }
                    validators.lastModified?.let { header("If-Modified-Since", it) }
                }
                .get()
                .build()
            try {
                withContext(Dispatchers.IO) { http.newCall(req).await().use { resp -> handle(resp) } }
            } catch (e: IOException) {
                gate.onFailure()
                ApiResult.NetworkError(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun handle(resp: Response): ApiResult {
        val code = resp.code
        return when {
            code == 304 -> { gate.onSuccess(); ApiResult.NotModified }
            code in 200..299 -> {
                val body = resp.body?.string().orEmpty()
                gate.onSuccess()
                ApiResult.Ok(body, Validators(resp.header("ETag"), resp.header("Last-Modified")))
            }
            code == 429 || code >= 500 -> {
                val ra = RequestGate.parseRetryAfter(resp.header("Retry-After"), now())
                gate.onFailure(ra)
                ApiResult.HttpError(code, ra)
            }
            // 4xx other than 429: our request (or the item) is wrong; no back-off.
            else -> ApiResult.HttpError(code, null)
        }
    }

    companion object {
        const val MAX_WAIT_FOR_BACKOFF_MS = 15_000L

        /** The app's User-Agent towards community servers (identifies the app, never the user). */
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
