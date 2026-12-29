package app.fieldtick.zhava.data

import app.fieldtick.community.testkit.communityClock
import app.fieldtick.community.testkit.gate
import app.fieldtick.community.data.*
import app.fieldtick.map.LatLon
import app.fieldtick.zhava.data.Fixtures.text
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

/** Parser and cache policy of the areas ("zájmové oblasti") list; the fixture is invented, shaped like the documented schema. */
class ZhavaAreasTest {
    @get:Rule val tmp = TemporaryFolder()

    private val areas by lazy { ZhavaJson.areas(text("areas.json")).associateBy { it.id } }

    @Test
    fun `keeps approved public areas with a usable outer ring only`() {
        // 10 not public, 9 pending, 8 two vertices, 7 no valid vertex; duplicate id 12 is dropped.
        assertThat(areas.keys).containsExactly(12L, 11L, 6L, 5L)
    }

    @Test
    fun `reads name, description, created and author`() {
        val a = areas.getValue(12)
        assertThat(a.name).isEqualTo("Sample dump")
        assertThat(a.description).startsWith("Invented")
        assertThat(a.authorNick).isEqualTo("tester")
        assertThat(a.createdMs).isEqualTo(Fixtures.utc("2024-05-01T10:30:00Z")) // Prague CEST
        assertThat(a.rings).hasSize(1)
        assertThat(a.outer).hasSize(4)
    }

    @Test
    fun `closing vertex is dropped, blank description and zero date become null`() {
        val a = areas.getValue(11)
        assertThat(a.outer).containsExactly(LatLon(49.0, 16.0), LatLon(49.0, 16.01), LatLon(49.01, 16.01)).inOrder()
        assertThat(a.description).isNull()
        assertThat(a.createdMs).isNull()
    }

    @Test
    fun `lenient numbers and a missing name`() {
        val a = areas.getValue(6)
        assertThat(a.name).isEqualTo("#6")
        assertThat(a.outer.first()).isEqualTo(LatLon(48.5, 17.0))
        assertThat(a.outer[1]).isEqualTo(LatLon(48.5, 17.02))
    }

    @Test
    fun `nested rings give an outer ring and a hole`() {
        val a = areas.getValue(5)
        assertThat(a.rings).hasSize(2)
        assertThat(CommunityAreas.contains(a, LatLon(50.005, 15.005))).isTrue()
        assertThat(CommunityAreas.contains(a, LatLon(50.02, 15.02))).isFalse() // inside the hole
    }

    @Test
    fun `envelopes and garbage`() {
        assertThat(ZhavaJson.areas("""{"areas": [{"id": 1, "name": "A", "polygon": [[50,14],[50,14.1],[50.1,14.1]]}]}""")).hasSize(1)
        assertThat(ZhavaJson.areas("""{"1": {"id": 1, "name": "A", "polygon": "[{\"lat\":50,\"lng\":14},{\"lat\":50,\"lng\":14.1},{\"lat\":50.1,\"lng\":14.1}]"}}""")).hasSize(1)
        assertThat(ZhavaJson.areas("[]")).isEmpty()
        assertThat(ZhavaJson.areas("""[{"id": 1, "polygon": []}, {"id": 2}, 5]""")).isEmpty()
    }

    @Test
    fun `path is the areas list and the deep link keeps the area kind`() {
        assertThat(ZhavaUrls.areasPath()).isEqualTo("/api/1.0/all/areas")
        assertThat(ZhavaUrls.pageFor(RecordKind.AREA, 5)).isEqualTo("https://mapa.zhavamista.cz/area/5")
        assertThat(ZhavaSourceInfoCaps.hasAreas()).isTrue()
    }

    // ---- cache policy -----------------------------------------------------------------------------

    private val server = MockWebServer()
    private val clock = communityClock()

    @Before
    fun setUp() {
        (server.dispatcher as QueueDispatcher).setFailFast(true)
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private fun repo() = ZhavaRepository(
        api = ZhavaApi(server.url("/").toString(), ZhavaApi.userAgent("1.0"), gate = clock.gate(minIntervalMs = 0), now = clock::nowMs),
        cache = ResponseCache(tmp.root.resolve("cache").also { it.mkdirs() }, now = clock::nowMs),
        now = clock::nowMs,
    )

    private fun ok(body: String) = MockResponse().setHeader("Content-Type", "application/json").setHeader("ETag", "\"a1\"").setBody(body)

    @Test
    fun `one request per day, none while fresh, conditional when stale, refresh guarded`() = runBlocking {
        val repo = repo()
        server.enqueue(ok(text("areas.json")))
        val first = (repo.areas() as LoadResult.Ok).value
        assertThat(first.data).hasSize(4)
        assertThat(server.takeRequest(1, TimeUnit.SECONDS)!!.path).isEqualTo("/api/1.0/all/areas")

        // Fresh: no request, and a refresh right after is ignored (minimum interval).
        clock.advance(30_000)
        assertThat((repo.areas(force = true) as LoadResult.Ok).value.fromCache).isTrue()
        clock.advance(2 * ZhavaRepository.HOUR)
        assertThat((repo.areas() as LoadResult.Ok).value.fromCache).isTrue()
        assertThat(repo.cachedAreas()!!.data).hasSize(4)
        assertThat(server.requestCount).isEqualTo(1)

        // A user refresh after the minimum interval revalidates with the ETag (304 keeps the data).
        server.enqueue(MockResponse().setResponseCode(304))
        val forced = (repo.areas(force = true) as LoadResult.Ok).value
        assertThat(forced.data).hasSize(4)
        assertThat(server.takeRequest(1, TimeUnit.SECONDS)!!.getHeader("If-None-Match")).isEqualTo("\"a1\"")
    }

    @Test
    fun `offline keeps the cached areas and an HTML error page is not parsed as an empty list`() = runBlocking {
        val repo = repo()
        server.enqueue(ok(text("areas.json")))
        repo.areas()
        clock.advance(25 * ZhavaRepository.HOUR)
        server.enqueue(MockResponse().setResponseCode(503))
        val stale = (repo.areas() as LoadResult.Ok).value
        assertThat(stale.data).hasSize(4)
        assertThat(stale.error).isEqualTo(LoadError.SERVER)

        val fresh = repo()
        clock.advance(25 * ZhavaRepository.HOUR)
        server.enqueue(MockResponse().setBody(text("error_page.html")))
        val r = fresh.areas()
        assertThat((r as LoadResult.Ok).value.data).hasSize(4) // cached copy kept
        assertThat(r.value.error).isEqualTo(LoadError.PARSE)
    }
}

private object ZhavaSourceInfoCaps {
    fun hasAreas() = app.fieldtick.zhava.ZhavaSourceInfo.INFO.has(Capability.AREAS)
}
