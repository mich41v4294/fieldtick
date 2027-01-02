package app.fieldtick.bfs.data

import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.LoadError
import app.fieldtick.community.data.LoadResult
import app.fieldtick.community.data.PoliteHttpClient
import app.fieldtick.community.data.RequestGate
import app.fieldtick.community.data.ResponseCache
import app.fieldtick.map.GeoBounds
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

/** MockWebServer on localhost only; fixtures are hand-made (see [BfsFixtures]). */
class BfsRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val clock = AtomicLong(1_766_000_000_000L)
    private lateinit var repo: BfsRepository

    @Before fun setUp() {
        server.start()
        repo = BfsRepository(
            PoliteHttpClient(server.url("/").toString().trimEnd('/'), gate = RequestGate(maxConcurrent = 1, minIntervalMs = 0, now = clock::get, sleep = { clock.addAndGet(it) }), now = clock::get),
            ResponseCache(tmp.newFolder(), now = clock::get),
            now = clock::get,
        )
    }
    @After fun tearDown() { runCatching { server.shutdown() } }

    private fun ok() = MockResponse().setBody(BfsFixtures.STATIONS).setHeader("Content-Type", "application/json")
    private val view = AreaQuery(GeoBounds(50.05, 12.1, 50.15, 12.3), 9.5)

    @Test
    fun `below the minimum zoom nothing is asked`() = runBlocking {
        val r = repo.points(view.copy(zoom = BfsRepository.MIN_ZOOM - 0.1)) as LoadResult.Ok
        assertThat(r.value.data).isEmpty()
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun `one request carries the quantised box and nothing else`() = runBlocking {
        server.enqueue(ok())
        repo.points(view)
        val url = server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!
        val box = repo.planFor(view).box
        assertThat(box.south).isAtMost(view.bounds.south)
        assertThat(box.north).isAtLeast(view.bounds.north)
        assertThat(url.queryParameter("bbox")).startsWith(String.format(java.util.Locale.ROOT, "%.4f,%.4f,%.4f,%.4f", box.south, box.west, box.north, box.east))
        assertThat(url.encodedPath).isEqualTo("/ogc/opendata/ows")
    }

    @Test
    fun `an hour of cache, small pans hit it, then a refresh`() = runBlocking {
        server.enqueue(ok())
        repo.points(view)
        val panned = view.copy(bounds = GeoBounds(50.052, 12.102, 50.152, 12.302))
        assertThat(repo.planFor(panned).cacheKey).isEqualTo(repo.planFor(view).cacheKey)
        assertThat((repo.points(panned) as LoadResult.Ok).value.fromCache).isTrue()
        clock.addAndGet(59 * 60_000L)
        repo.points(view)
        assertThat(server.requestCount).isEqualTo(1)
        clock.addAndGet(2 * 60_000L)
        server.enqueue(ok())
        repo.points(view)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `a tap is answered from the loaded probe without a request`() = runBlocking {
        server.enqueue(ok())
        repo.points(view)
        val d = (repo.pointDetail(9001L) as LoadResult.Ok).value.data
        assertThat(d.title).isEqualTo("Testdorf · 99001")
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(repo.pointDetail(1L)).isEqualTo(LoadResult.Failed(LoadError.NOT_FOUND))
    }
}
