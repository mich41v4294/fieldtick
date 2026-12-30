package app.fieldtick.zhava.data

import app.fieldtick.community.testkit.communityClock
import app.fieldtick.community.testkit.gate
import app.fieldtick.community.data.*

import app.fieldtick.geo.WebMercator
import app.fieldtick.map.GeoBounds
import app.fieldtick.zhava.data.Fixtures.text
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit
import kotlin.math.floor

/** MockWebServer (localhost) + temp-dir cache + one fake clock shared by every component. */
class ZhavaRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val clock = communityClock()
    private lateinit var cache: ResponseCache
    private lateinit var repo: ZhavaRepository

    private val hour = ZhavaRepository.HOUR

    @Before
    fun setUp() {
        (server.dispatcher as QueueDispatcher).setFailFast(true)
        server.start()
        cache = ResponseCache(tmp.newFolder("cache"), now = clock::nowMs)
        repo = newRepo()
    }

    private fun newRepo() = ZhavaRepository(
        api = ZhavaApi(server.url("/").toString(), gate = clock.gate(minIntervalMs = 0), now = clock::nowMs),
        cache = cache,
        now = clock::nowMs,
    )

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private fun ok(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun take(): RecordedRequest = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)) { "no request" }

    private fun <T> LoadResult<T>.ok(): Loaded<T> {
        assertThat(this).isInstanceOf(LoadResult.Ok::class.java)
        return (this as LoadResult.Ok<T>).value
    }

    /** Primes the cache with the points fixture (ETag "v1") at the current clock. */
    private fun primePoints(): Loaded<List<CommunityPoint>> = runBlocking {
        server.enqueue(ok(text("points_map.json")).setHeader("ETag", "\"v1\""))
        repo.points().ok().also { take() }
    }

    @Test
    fun `first load fetches and parses`() {
        val l = primePoints()
        assertThat(l.fromCache).isFalse()
        assertThat(l.stale).isFalse()
        assertThat(l.error).isNull()
        assertThat(l.fetchedAtMs).isEqualTo(clock.nowMs())
        assertThat(l.data.map { it.id }).containsExactly(101L, 102L, 103L, 104L, 112L)
    }

    @Test
    fun `fresh cache answers with zero requests`() = runBlocking {
        val first = primePoints()
        clock.advance(23 * hour)
        val l = repo.points().ok()
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(l.fromCache).isTrue()
        assertThat(l.stale).isFalse()
        assertThat(l.data).isEqualTo(first.data)
        assertThat(l.fetchedAtMs).isEqualTo(first.fetchedAtMs)
    }

    @Test
    fun `cache survives a new repository instance (app restart)`() = runBlocking {
        val first = primePoints()
        repo = newRepo()
        clock.advance(hour)
        assertThat(repo.points().ok().data).isEqualTo(first.data)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `stale cache revalidates conditionally and 304 keeps data with a new time`() = runBlocking {
        val first = primePoints()
        clock.advance(25 * hour)
        server.enqueue(MockResponse().setResponseCode(304))
        val l = repo.points().ok()
        assertThat(take().getHeader("If-None-Match")).isEqualTo("\"v1\"")
        assertThat(l.data).isEqualTo(first.data)
        assertThat(l.fetchedAtMs).isEqualTo(clock.nowMs())
        assertThat(l.stale).isFalse()
        assertThat(l.error).isNull()

        // Revalidated → fresh again for another TTL: no request.
        clock.advance(23 * hour)
        assertThat(repo.points().ok().data).isEqualTo(first.data)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `stale cache replaced by a new 200 answer`() = runBlocking {
        primePoints()
        clock.advance(25 * hour)
        server.enqueue(ok(text("points_array.json")).setHeader("ETag", "\"v2\""))
        val l = repo.points().ok()
        assertThat(l.fromCache).isFalse()
        assertThat(l.data.map { it.id }).containsExactly(201L, 202L)
        assertThat(cache.get("points")!!.validators.etag).isEqualTo("\"v2\"")
    }

    @Test
    fun `network failure returns stale data marked OFFLINE`() = runBlocking {
        val first = primePoints()
        clock.advance(25 * hour)
        server.shutdown()
        val l = repo.points().ok()
        assertThat(l.data).isEqualTo(first.data)
        assertThat(l.fromCache).isTrue()
        assertThat(l.stale).isTrue()
        assertThat(l.error).isEqualTo(LoadError.OFFLINE)
        assertThat(l.fetchedAtMs).isEqualTo(first.fetchedAtMs)
    }

    @Test
    fun `no cache and a failure is Failed`() = runBlocking {
        server.shutdown()
        assertThat(repo.points()).isEqualTo(LoadResult.Failed(LoadError.OFFLINE))
    }

    @Test
    fun `http errors map to load errors`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        assertThat(repo.pointDetail(1)).isEqualTo(LoadResult.Failed(LoadError.NOT_FOUND))
        server.enqueue(MockResponse().setResponseCode(500))
        assertThat(repo.pointDetail(2)).isEqualTo(LoadResult.Failed(LoadError.SERVER))
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "600"))
        assertThat(repo.pointDetail(3)).isEqualTo(LoadResult.Failed(LoadError.THROTTLED))
        // Back-off in force: answered locally, nothing sent.
        assertThat(repo.pointDetail(4)).isEqualTo(LoadResult.Failed(LoadError.THROTTLED))
        assertThat(server.requestCount).isEqualTo(3)
        assertThat(repo.backoffUntilMs).isGreaterThan(clock.nowMs())
    }

    @Test
    fun `HTML page with 200 falls back to the cache with PARSE`() = runBlocking {
        val first = primePoints()
        clock.advance(25 * hour)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody(text("error_page.html")))
        val l = repo.points().ok()
        assertThat(l.data).isEqualTo(first.data)
        assertThat(l.error).isEqualTo(LoadError.PARSE)
        assertThat(l.fromCache).isTrue()
        // The HTML did not overwrite the cached JSON.
        assertThat(cache.get("points")!!.body).isEqualTo(text("points_map.json"))
    }

    @Test
    fun `HTML page without cache is Failed PARSE for lists and details`() = runBlocking {
        server.enqueue(MockResponse().setBody(text("error_page.html")))
        assertThat(repo.points()).isEqualTo(LoadResult.Failed(LoadError.PARSE))
        server.enqueue(MockResponse().setBody(text("error_page.html")))
        assertThat(repo.stations()).isEqualTo(LoadResult.Failed(LoadError.PARSE))
        server.enqueue(MockResponse().setBody(text("error_page.html")))
        assertThat(repo.pointDetail(101)).isEqualTo(LoadResult.Failed(LoadError.PARSE))
        assertThat(cache.get("points")).isNull()
    }

    @Test
    fun `forced refresh within MIN_REFRESH_MS sends nothing`() = runBlocking {
        val first = primePoints()
        clock.advance(ZhavaRepository.MIN_REFRESH_MS - 1_000)
        val l = repo.points(force = true).ok()
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(l.fetchedAtMs).isEqualTo(first.fetchedAtMs)

        clock.advance(2_000) // now past the minimum interval
        server.enqueue(MockResponse().setResponseCode(304))
        repo.points(force = true).ok()
        assertThat(take().getHeader("If-None-Match")).isEqualTo("\"v1\"")
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `routesIn - two nearby viewports share one request`() = runBlocking {
        val viewZoom = 12.4
        val z = 11
        val x = floor(WebMercator.lonToTileX(14.0, z)).toInt()
        val y = floor(WebMercator.latToTileY(49.7, z)).toInt()
        fun box(dx: Double, dy: Double) = GeoBounds(
            south = WebMercator.tileYToLat(y + 0.7 + dy, z),
            west = WebMercator.tileXToLon(x + 0.3 + dx, z),
            north = WebMercator.tileYToLat(y + 0.3 + dy, z),
            east = WebMercator.tileXToLon(x + 0.7 + dx, z),
        )
        server.enqueue(ok(text("routes_bounds.json")))
        val a = repo.routesIn(box(0.0, 0.0), viewZoom).ok()
        val req = take()
        assertThat(req.requestUrl!!.encodedPath).isEqualTo("/api/1.0/all/routes")
        assertThat(req.requestUrl!!.queryParameter("bounds")).isEqualTo(ZhavaUrls.boundsParam(WebMercator.tileBounds(z, x, y)))
        assertThat(req.requestUrl!!.queryParameter("routes_only")).isEqualTo("1")
        assertThat(a.data.map { it.id }).containsExactly(555L, 557L)

        clock.advance(60_000)
        val b = repo.routesIn(box(0.12, -0.1), viewZoom).ok()
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(b.data).isEqualTo(a.data)
        assertThat(b.fromCache).isTrue()
    }

    @Test
    fun `details are cached for a week`() = runBlocking {
        server.enqueue(ok(text("detailpoint.json")))
        val d = repo.pointDetail(101).ok()
        assertThat(take().path).isEqualTo("/api/1.0/all/detailpoint?id=101")
        assertThat(d.data.title).isEqualTo("Halda X")
        clock.advance(6 * 24 * hour)
        assertThat(repo.pointDetail(101).ok().data).isEqualTo(d.data)
        assertThat(server.requestCount).isEqualTo(1)

        server.enqueue(ok(text("route_compact.json")))
        assertThat(repo.routeDetail(555).ok().data.samples).hasSize(5)
        assertThat(take().path).isEqualTo("/api/1.0/all/route/555?compact=1&max_points=2000")

        server.enqueue(ok(text("specter.json")))
        assertThat(repo.spectrum(77).ok().data.name).isEqualTo("Smolinec")

        server.enqueue(ok(text("monitoring_history.json")))
        assertThat(repo.stationHistory(11).ok().data.samples).hasSize(3)
    }

    @Test
    fun `stations are cached for an hour`() = runBlocking {
        server.enqueue(ok(text("monitorings.json")))
        assertThat(repo.stations().ok().data).hasSize(3)
        clock.advance(hour - 60_000)
        repo.stations().ok()
        assertThat(server.requestCount).isEqualTo(1)
        clock.advance(120_000)
        server.enqueue(ok(text("monitorings.json")))
        assertThat(repo.stations().ok().fromCache).isFalse()
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `search ignores short queries and caches by lower-case query`() = runBlocking {
        val short = repo.search(" a ").ok()
        assertThat(short.data).isEmpty()
        assertThat(server.requestCount).isEqualTo(0)

        server.enqueue(ok(text("search.json")))
        assertThat(repo.search("Halda").ok().data).hasSize(6)
        assertThat(take().path).isEqualTo("/api/1.0/all/search?q=Halda")
        assertThat(repo.search("halda").ok().data).hasSize(6)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `cachedPoints never touches the network`() = runBlocking {
        assertThat(repo.cachedPoints()).isNull()
        val first = primePoints()
        val c = repo.cachedPoints()!!
        assertThat(c.data).isEqualTo(first.data)
        assertThat(c.fromCache).isTrue()
        assertThat(c.stale).isFalse()
        clock.advance(25 * hour)
        assertThat(repo.cachedPoints()!!.stale).isTrue()
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `clearCache forgets everything`() = runBlocking {
        primePoints()
        repo.clearCache()
        assertThat(repo.cachedPoints()).isNull()
        server.enqueue(ok(text("points_map.json")))
        assertThat(repo.points().ok().fromCache).isFalse()
        assertThat(server.requestCount).isEqualTo(2)
    }
}
