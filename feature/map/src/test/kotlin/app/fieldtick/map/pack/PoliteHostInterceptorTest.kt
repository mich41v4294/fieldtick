package app.fieldtick.map.pack

import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PoliteHostInterceptorTest {
    private lateinit var server: MockWebServer
    private val inFlight = AtomicInteger()
    private val maxInFlight = AtomicInteger()
    private val starts = CopyOnWriteArrayList<Long>()
    @Volatile private var refuseFirst = 0
    private val served = AtomicInteger()
    @Volatile private var retryAfter: String? = null
    private val userAgents = CopyOnWriteArrayList<String?>()

    @Before fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                starts += System.nanoTime() / 1_000_000
                userAgents += request.getHeader("User-Agent")
                val n = inFlight.incrementAndGet()
                maxInFlight.accumulateAndGet(n, ::maxOf)
                Thread.sleep(40)
                inFlight.decrementAndGet()
                return if (served.incrementAndGet() <= refuseFirst) {
                    MockResponse().setResponseCode(429).apply { retryAfter?.let { setHeader("Retry-After", it) } }
                } else MockResponse().setBody("ok")
            }
        }
        server.start()
    }

    @After fun stop() { server.shutdown() }

    private fun client(i: PoliteHostInterceptor) = OkHttpClient.Builder()
        .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 32; maxRequests = 32 })
        .addInterceptor { c -> c.proceed(c.request().newBuilder().header("User-Agent", "FieldTick-test").build()) }
        .addInterceptor(i).build()

    private fun fetchAll(c: OkHttpClient, n: Int) {
        val pool = Executors.newFixedThreadPool(16)
        val latch = CountDownLatch(n)
        repeat(n) { k ->
            pool.execute {
                try { c.newCall(Request.Builder().url(server.url("/t/$k")).build()).execute().close() } finally { latch.countDown() }
            }
        }
        assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue()
        pool.shutdown()
    }

    @Test
    fun `concurrency to one host is capped`() {
        val i = PoliteHostInterceptor(HostPolicy(minIntervalMs = 0, maxConcurrent = 3), isActive = { true })
        fetchAll(client(i), 24)
        assertThat(maxInFlight.get()).isAtMost(3)
        assertThat(served.get()).isEqualTo(24)
        assertThat(userAgents.all { it == "FieldTick-test" }).isTrue()
    }

    @Test
    fun `request starts are spaced by the minimum interval`() {
        val i = PoliteHostInterceptor(HostPolicy(minIntervalMs = 50, maxConcurrent = 8), isActive = { true })
        fetchAll(client(i), 10)
        val sorted = starts.sorted()
        // Ten starts at 50 ms spacing need at least ~450 ms (allow scheduler jitter).
        assertThat(sorted.last() - sorted.first()).isAtLeast(400L)
    }

    @Test
    fun `retry after delays the next requests and is not retried inside`() {
        refuseFirst = 1
        retryAfter = "1"
        val i = PoliteHostInterceptor(HostPolicy(minIntervalMs = 0, maxConcurrent = 1), isActive = { true })
        val c = client(i)
        val t0 = System.nanoTime()
        val r1 = c.newCall(Request.Builder().url(server.url("/a")).build()).execute().use { it.code }
        val r2 = c.newCall(Request.Builder().url(server.url("/b")).build()).execute().use { it.code }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertThat(r1).isEqualTo(429)
        assertThat(r2).isEqualTo(200)
        assertThat(served.get()).isEqualTo(2) // no hidden retry of /a
        assertThat(ms).isAtLeast(900L)
    }

    @Test
    fun `back off doubles without retry after and is capped`() {
        refuseFirst = 99
        val slept = mutableListOf<Long>()
        var t = 0L
        val i = PoliteHostInterceptor(HostPolicy(minIntervalMs = 0, maxConcurrent = 1, baseBackoffMs = 1_000, maxBackoffMs = 3_000), isActive = { true }, clock = { t }, sleeper = { slept += it; t += it })
        val c = client(i)
        repeat(4) { c.newCall(Request.Builder().url(server.url("/x$it")).build()).execute().close() }
        // waits before requests 2, 3, 4: 1000, 2000, then capped at 3000
        assertThat(slept).containsExactly(1_000L, 2_000L, 3_000L).inOrder()
    }

    @Test
    fun `inactive interceptor does not pace`() {
        val i = PoliteHostInterceptor(HostPolicy(minIntervalMs = 500, maxConcurrent = 1), isActive = { false })
        val t0 = System.nanoTime()
        fetchAll(client(i), 6)
        assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(1_500L)
    }

    @Test
    fun `retry after parses seconds and http dates`() {
        assertThat(PoliteHostInterceptor.parseRetryAfterMs("7", 0)).isEqualTo(7_000L)
        assertThat(PoliteHostInterceptor.parseRetryAfterMs(null, 0)).isNull()
        assertThat(PoliteHostInterceptor.parseRetryAfterMs("soon", 0)).isNull()
        val now = 1_000_000_000_000L
        val date = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("GMT") }.format(java.util.Date(now + 30_000))
        assertThat(PoliteHostInterceptor.parseRetryAfterMs(date, now)).isIn(29_000L..30_000L)
    }
}
