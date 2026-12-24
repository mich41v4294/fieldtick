package app.fieldtick.safecast.data

import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.LoadError
import app.fieldtick.community.data.LoadResult
import app.fieldtick.community.data.PoliteHttpClient
import app.fieldtick.community.data.RequestGate
import app.fieldtick.community.data.ResponseCache
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.GeoMath
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** MockWebServer on localhost only; fixtures are hand-made (see [SafecastFixtures]). */
class SafecastRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val clock = AtomicLong(Instant.parse("2026-12-23T12:00:00Z").toEpochMilli())
    private val starts = ArrayList<Long>()
    private lateinit var repo: SafecastRepository

    private fun gate(minIntervalMs: Long) = RequestGate(maxConcurrent = 1, minIntervalMs = minIntervalMs, now = clock::get, sleep = { clock.addAndGet(it) })

    private fun newRepo(minIntervalMs: Long = 0) = SafecastRepository(
        PoliteHttpClient(server.url("/").toString().trimEnd('/'), PoliteHttpClient.userAgent("1.0"), gate = gate(minIntervalMs), now = clock::get),
        ResponseCache(tmp.newFolder(), now = clock::get),
        now = clock::get,
    )

    @Before fun setUp() { server.start(); repo = newRepo() }
    @After fun tearDown() { runCatching { server.shutdown() } }

    private fun ok(body: String = SafecastFixtures.MEASUREMENTS) = MockResponse().setBody(body)

    private val view = AreaQuery(GeoBounds(49.695, 13.94, 49.705, 13.96), 14.3)

    @Test
    fun `below the minimum zoom nothing is asked`() = runBlocking {
        val r = repo.points(view.copy(zoom = SafecastRepository.MIN_ZOOM - 0.1)) as LoadResult.Ok
        assertThat(r.value.data).isEmpty()
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun `a view becomes one circle query around its quantised box`() = runBlocking {
        server.enqueue(ok())
        repo.points(view)
        val req = server.takeRequest(5, TimeUnit.SECONDS)!!
        val url = req.requestUrl!!
        assertThat(url.encodedPath).isEqualTo("/measurements.json")
        assertThat(url.queryParameter("captured_after")).isEqualTo("2016-01-01")
        assertThat(url.queryParameter("per_page")).isEqualTo("1000")
        assertThat(url.queryParameter("order")).isEqualTo("captured_at desc")
        val plan = repo.planFor(view)
        // The box covers the view and the circle covers the box.
        assertThat(plan.box.south).isAtMost(view.bounds.south)
        assertThat(plan.box.north).isAtLeast(view.bounds.north)
        val lat = url.queryParameter("latitude")!!.toDouble()
        val lon = url.queryParameter("longitude")!!.toDouble()
        val d = url.queryParameter("distance")!!.toInt()
        assertThat(GeoMath.distanceMeters(lat, lon, plan.box.north, plan.box.east)).isAtMost(d + 2.0)
        assertThat(d.toDouble()).isAtMost(SafecastRepository.MAX_RADIUS_M)
    }

    @Test
    fun `viewport readings are grouped into drives`() = runBlocking {
        server.enqueue(ok())
        val result = repo.routesIn(view.bounds, view.zoom) as LoadResult.Ok
        assertThat(result.value.data.map { it.id }).containsExactly(51001L)
        assertThat(result.value.data.single().count).isEqualTo(2)
        assertThat(result.value.data.single().name).isEqualTo("bGeigie #51001")
    }

    @Test
    fun `small pans hit the cache`() = runBlocking {
        server.enqueue(ok())
        repo.points(view)
        val panned = view.copy(bounds = GeoBounds(49.6955, 13.9405, 49.7055, 13.9605))
        assertThat(repo.planFor(panned).cacheKey).isEqualTo(repo.planFor(view).cacheKey)
        val r = repo.points(panned) as LoadResult.Ok
        assertThat(r.value.fromCache).isTrue()
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `results are clipped to the box`() = runBlocking {
        server.enqueue(ok())
        val r = repo.points(view) as LoadResult.Ok
        assertThat(r.value.data.map { it.id }).doesNotContain(900009L) // 100 km away
    }

    @Test
    fun `requests are spaced and one at a time`() = runBlocking {
        repo = newRepo(minIntervalMs = 1_000)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                synchronized(starts) { starts += clock.get() }
                return ok()
            }
        }
        val far = (0 until 3).map { i -> AreaQuery(GeoBounds(48.0 + i, 13.0, 48.01 + i, 13.02), 14.0) }
        far.map { async { repo.points(it) } }.awaitAll()
        assertThat(starts).hasSize(3)
        val sorted = starts.sorted()
        for (i in 1 until sorted.size) assertThat(sorted[i] - sorted[i - 1]).isAtLeast(1_000L)
    }

    @Test
    fun `429 backs off and later calls are answered locally`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))
        assertThat(repo.points(view)).isEqualTo(LoadResult.Failed(LoadError.THROTTLED))
        val other = AreaQuery(GeoBounds(50.0, 14.0, 50.01, 14.02), 14.0)
        assertThat(repo.points(other)).isEqualTo(LoadResult.Failed(LoadError.THROTTLED))
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `a tapped reading needs no request`() = runBlocking {
        server.enqueue(ok())
        repo.points(view)
        val d = (repo.pointDetail(900002) as LoadResult.Ok).value.data
        assertThat(d.routeId).isEqualTo(51001L)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `a drive loads its readings and metadata`() = runBlocking {
        server.enqueue(ok(SafecastFixtures.IMPORT))
        server.enqueue(ok(SafecastFixtures.IMPORT_MEASUREMENTS))
        val d = (repo.routeDetail(51001) as LoadResult.Ok).value.data
        assertThat(d.name).isEqualTo("Fictional valley drive")
        assertThat(d.samples).hasSize(3)
        assertThat(server.takeRequest().path).isEqualTo("/bgeigie_imports/51001.json")
        assertThat(server.takeRequest().path).contains("measurement_import_id=51001")
    }

    @Test
    fun `cached readings keep a drive visible offline`() = runBlocking {
        server.enqueue(ok())
        repo.points(view)
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(503))

        val result = repo.routeDetail(51001)
        assertThat(result).isInstanceOf(LoadResult.Ok::class.java)
        val loaded = (result as LoadResult.Ok).value
        assertThat(loaded.data.samples).hasSize(2)
        assertThat(loaded.fromCache).isTrue()
    }

    @Test
    fun `search asks imports only on a real query`() = runBlocking {
        assertThat((repo.search("x") as LoadResult.Ok).value.data).isEmpty()
        server.enqueue(ok(SafecastFixtures.IMPORT_SEARCH))
        val hits = (repo.search("Fictional") as LoadResult.Ok).value.data
        assertThat(hits).hasSize(2)
        assertThat(server.requestCount).isEqualTo(1)
    }
}
