package app.fieldtick.net

import okhttp3.Interceptor
import okhttp3.Response
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/** How gently one real host is treated while [PoliteHostInterceptor] is active: its [RequestPacer] policy, tile-host flavour. */
fun hostPolicy(
    /** Minimum gap between two request starts to the same host. */
    minIntervalMs: Long = 60,
    /** Requests in flight to one host (OpenFreeMap asks for at most 4). */
    maxConcurrent: Int = 4,
    /** Pause after a 429/503 without a usable Retry-After; doubles per consecutive refusal. */
    baseBackoffMs: Long = 2_000,
    maxBackoffMs: Long = 60_000,
) = PacerPolicy(maxConcurrent, minIntervalMs, baseBackoffMs, maxBackoffMs, PacerPolicy.RetryAfter.REPLACES)

/**
 * Pacing and back-off, one [RequestPacer] per host, for the requests the map proxy sends to the real tile hosts. Only
 * while [isActive]: interactive panning is not slowed down. It does not retry: MapLibre retries failed resources itself,
 * and double retries would multiply the load. After a 429/503 it delays the *following* requests to that host by
 * `Retry-After` (or an exponential default). Blocks the OkHttp thread (never a UI thread).
 */
class PoliteHostInterceptor(
    private val policy: PacerPolicy = hostPolicy(),
    private val isActive: () -> Boolean = { true },
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) : Interceptor {
    private class HostState(policy: PacerPolicy) {
        val pacer = RequestPacer(policy)
        val inFlight = Semaphore(policy.maxConcurrent, true)
    }

    private val hosts = ConcurrentHashMap<String, HostState>()

    override fun intercept(chain: Interceptor.Chain): Response {
        if (!isActive()) return chain.proceed(chain.request())
        val host = chain.request().url.host
        val st = hosts.getOrPut(host) { HostState(policy) }
        val wait = st.pacer.reserve(clock())
        try {
            if (wait > 0) sleeper(wait)
            st.inFlight.acquire()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("interrupted while pacing $host")
        }
        try {
            val resp = chain.proceed(chain.request())
            if (resp.code == 429 || resp.code == 503) {
                st.pacer.onFailure(RequestPacer.parseRetryAfter(resp.header("Retry-After"), clock()), clock())
            } else if (resp.isSuccessful) {
                st.pacer.onSuccess()
            }
            return resp
        } finally {
            st.inFlight.release()
        }
    }
}

/**
 * Sets the app's User-Agent on every request (OpenFreeMap, OSMF, Nominatim and the other services require one). It sits on
 * [FieldTickHttp.base], so every derived client sends it; a request that names its own User-Agent keeps it.
 */
class UserAgentInterceptor(private val userAgent: () -> String) : Interceptor {
    constructor(userAgent: String) : this({ userAgent })

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header("User-Agent") != null) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("User-Agent", userAgent()).build())
    }
}
