package app.fieldtick.community.testkit

import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.Capability
import app.fieldtick.community.data.CommunitySource
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.LoadError
import app.fieldtick.community.data.LoadResult
import app.fieldtick.community.data.RecordKind
import app.fieldtick.community.data.RequestGate
import app.fieldtick.community.data.ResponseCache
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * What every [CommunitySource] must do, run against a local MockWebServer with hand-made fixtures
 * (never a real server). A source module subclasses this and supplies the fixtures; the shared
 * behaviour (cache-first, politeness, never throwing, honest units, attribution) is checked here.
 */
abstract class CommunitySourceContract {
    @get:Rule val tmp = TemporaryFolder()

    protected val server = MockWebServer()
    protected val clock = AtomicLong(1_766_000_000_000L)
    protected lateinit var cache: ResponseCache
    protected lateinit var source: CommunitySource

    /** A gate whose waits advance the fake clock (no real sleeping). */
    protected fun gate(minIntervalMs: Long = 0) =
        RequestGate(minIntervalMs = minIntervalMs, baseBackoffMs = 2_000, now = clock::get, sleep = { clock.addAndGet(it) })

    /** Build the source against [baseUrl] (MockWebServer), [cache], the fake clock and [gate]. */
    protected abstract fun newSource(baseUrl: String, cache: ResponseCache, now: () -> Long, gate: RequestGate): CommunitySource

    /** A valid points answer with at least [minPoints] readings inside [area]. */
    protected abstract fun pointsBody(): String
    protected abstract val minPoints: Int

    /** Where to ask for points (ignored by bulk sources). */
    protected abstract val area: AreaQuery

    @Before
    fun setUpContract() {
        server.start()
        cache = ResponseCache(tmp.newFolder("cache"), now = clock::get)
        source = newSource(server.url("/").toString().trimEnd('/'), cache, clock::get, gate())
    }

    @After
    fun tearDownContract() {
        server.shutdown()
    }

    private fun json(body: String) = MockResponse().setBody(body).setHeader("Content-Type", "application/json")

    @Test
    fun `info is complete and honest`() {
        val i = source.info
        assertThat(i.id).matches("[a-z][a-z0-9_]*")
        assertThat(i.displayName).isNotEmpty()
        assertThat(i.badge.length).isIn(1..3)
        assertThat(i.layerPrefix).matches("[a-z]{1,4}")
        assertThat(i.attribution.text).isNotEmpty()
        assertThat(i.attribution.url).startsWith("https://")
        assertThat(i.licence.name).isNotEmpty()
        assertThat(i.licence.url).startsWith("https://")
        assertThat(i.homepage).startsWith("https://")
        assertThat(i.capabilities).contains(Capability.POINTS)
        assertThat(i.gate.maxConcurrent).isAtMost(2)
        assertThat(i.gate.minIntervalMs).isAtLeast(500)
        // Off until the user switches it on: nothing is requested from a server without consent.
        assertThat(i.enabledByDefault).isFalse()
        assertThat(source.pageUrl(RecordKind.POINT, 1)).startsWith("https://")
    }

    @Test
    fun `points parse with valid coordinates and honest units`() = runBlocking {
        server.enqueue(json(pointsBody()))
        val r = source.points(area) as LoadResult.Ok
        val pts = r.value.data
        assertThat(pts.size).isAtLeast(minPoints)
        for (p in pts) {
            assertThat(p.lat).isIn(com.google.common.collect.Range.closed(-90.0, 90.0))
            assertThat(p.lon).isIn(com.google.common.collect.Range.closed(-180.0, 180.0))
            assertThat(p.reading.value.isFinite()).isTrue()
            // Count rates are only converted when the source documents a factor (and says which).
            if (p.reading.isCountRate && p.reading.microSvH != null) assertThat(p.reading.conversion).isNotNull()
        }
    }

    @Test
    fun `a fresh answer is served from the cache without a request`() = runBlocking {
        server.enqueue(json(pointsBody()))
        source.points(area)
        val before = server.requestCount
        val again = source.points(area) as LoadResult.Ok
        assertThat(server.requestCount).isEqualTo(before)
        assertThat(again.value.fromCache).isTrue()
    }

    @Test
    fun `requests identify the app and carry no credentials`() = runBlocking {
        server.enqueue(json(pointsBody()))
        source.points(area)
        val req = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertThat(req.method).isEqualTo("GET")
        assertThat(req.getHeader("User-Agent")).startsWith("FieldTick/")
        assertThat(req.getHeader("Authorization")).isNull()
        assertThat(req.getHeader("Cookie")).isNull()
        assertThat(req.requestUrl.toString()).doesNotContain("api_key")
    }

    @Test
    fun `server errors back off and never throw`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "600"))
        val first = source.points(area)
        assertThat(first).isEqualTo(LoadResult.Failed(LoadError.SERVER))
        // Within the back-off nothing is sent; the caller gets an answer immediately.
        val count = server.requestCount
        val second = source.points(area, force = true)
        assertThat(second).isInstanceOf(LoadResult.Failed::class.java)
        assertThat(server.requestCount).isEqualTo(count)
    }

    @Test
    fun `garbage is a parse error, not a crash`() = runBlocking {
        server.enqueue(MockResponse().setBody("<html>maintenance</html>"))
        val r = source.points(area)
        assertThat(r).isEqualTo(LoadResult.Failed(LoadError.PARSE))
    }

    @Test
    fun `stale data survives a failed refresh`() = runBlocking {
        server.enqueue(json(pointsBody()))
        source.points(area)
        clock.addAndGet(8 * 24 * 3_600_000L)
        server.enqueue(MockResponse().setResponseCode(500))
        val r = source.points(area) as LoadResult.Ok
        assertThat(r.value.data.size).isAtLeast(minPoints)
        assertThat(r.value.error).isEqualTo(LoadError.SERVER)
        assertThat(r.value.fromCache).isTrue()
    }

    @Test
    fun `viewport sources ask nothing without an area`() = runBlocking {
        if (source.info.coverage !is Coverage.Viewport) return@runBlocking
        val r = source.points(null) as LoadResult.Ok
        assertThat(r.value.data).isEmpty()
        assertThat(server.requestCount).isEqualTo(0)
    }
}
