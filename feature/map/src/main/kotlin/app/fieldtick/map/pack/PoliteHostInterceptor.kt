package app.fieldtick.map.pack

import okhttp3.Interceptor
import okhttp3.Response
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import kotlin.math.min

/**
 * True while an offline pack is downloading: only then are the pack's upstream hosts paced. Counted, not a flag: several
 * packs can download at once (a resumed one next to a new one), and the first to finish must not switch pacing off for
 * the others.
 */
object PackActivity {
    private val running = java.util.concurrent.atomic.AtomicInteger(0)
    val active: Boolean get() = running.get() > 0

    internal fun begin() { running.incrementAndGet() }
    internal fun end() { running.updateAndGet { (it - 1).coerceAtLeast(0) } }
}

/** How gently one real host is treated while a pack downloads. */
data class HostPolicy(
    /** Minimum gap between two request starts to the same host. */
    val minIntervalMs: Long = 60,
    /** Requests in flight to one host (OpenFreeMap asks for at most 4). */
    val maxConcurrent: Int = 4,
    /** Pause after a 429/503 without a usable Retry-After; doubles per consecutive refusal. */
    val baseBackoffMs: Long = 2_000,
    val maxBackoffMs: Long = 60_000,
)

/**
 * Pacing and back-off for the requests the map proxy sends to the real tile hosts. Installed on the upstream client only
 * (the virtual proxy host is never paced), and only while [isActive]: interactive panning is not slowed down.
 * It does not retry: MapLibre retries failed resources itself, and double retries would multiply the load. After a
 * 429/503 it delays the *following* requests to that host by `Retry-After` (or an exponential default).
 */
class PoliteHostInterceptor(
    private val policy: HostPolicy = HostPolicy(),
    private val isActive: () -> Boolean = { PackActivity.active },
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) : Interceptor {
    private class HostState(permits: Int) {
        val gate = Semaphore(permits, true)
        var nextSlot = 0L
        var blockedUntil = 0L
        var refusals = 0
    }

    private val hosts = ConcurrentHashMap<String, HostState>()

    override fun intercept(chain: Interceptor.Chain): Response {
        if (!isActive()) return chain.proceed(chain.request())
        val host = chain.request().url.host
        val st = hosts.getOrPut(host) { HostState(policy.maxConcurrent) }
        val wait = synchronized(st) {
            val now = clock()
            val start = maxOf(now, st.nextSlot, st.blockedUntil)
            st.nextSlot = start + policy.minIntervalMs
            start - now
        }
        try {
            if (wait > 0) sleeper(wait)
            st.gate.acquire()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("interrupted while pacing $host")
        }
        try {
            val resp = chain.proceed(chain.request())
            synchronized(st) {
                if (resp.code == 429 || resp.code == 503) {
                    st.refusals++
                    val ra = parseRetryAfterMs(resp.header("Retry-After"), clock())
                    val backoff = ra ?: min(policy.maxBackoffMs, policy.baseBackoffMs shl (st.refusals - 1).coerceAtMost(10))
                    st.blockedUntil = maxOf(st.blockedUntil, clock() + min(backoff, policy.maxBackoffMs))
                } else if (resp.isSuccessful) {
                    st.refusals = 0
                }
            }
            return resp
        } finally {
            st.gate.release()
        }
    }

    companion object {
        /** `Retry-After` as delay seconds or an HTTP date; null when absent or unusable. */
        fun parseRetryAfterMs(value: String?, now: Long): Long? {
            val v = value?.trim().orEmpty()
            if (v.isEmpty()) return null
            v.toLongOrNull()?.let { return (it * 1000).coerceAtLeast(0) }
            val date = try {
                java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US).parse(v)
            } catch (_: java.text.ParseException) {
                null
            } ?: return null
            return (date.time - now).coerceAtLeast(0)
        }
    }
}
