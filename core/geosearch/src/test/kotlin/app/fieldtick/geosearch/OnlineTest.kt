package app.fieldtick.geosearch

import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.net.FieldTickHttp
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class OnlineTest {
    private fun ua() = FieldTickHttp.client().also { FieldTickHttp.userAgent = "FieldTickTest/1.0 (test)" }

    private lateinit var server: MockWebServer
    private val slept = mutableListOf<Long>()
    private var now = 10_000L

    @Before fun up() { server = MockWebServer().also { it.start() } }
    @After fun down() { server.shutdown() }

    private val photonJson = """{"features":[{"geometry":{"coordinates":[12.9186,50.3729]},"properties":{"name":"Jáchymov","state":"Karlovarský kraj","country":"Česko","osm_key":"place","osm_value":"town"}},
        {"geometry":{"coordinates":[12.9,50.4]},"properties":{"name":"Rovnost","city":"Jáchymov","osm_key":"man_made","osm_value":"mineshaft"}}]}"""

    private fun search(): OnlineSearch {
        val base = server.url("/").toString()
        val g = OnlineGeocoder(ua(), base + "api/", base + "search", "cs")
        return OnlineSearch(g, debounceMs = 450, clock = { now }, sleep = { slept += it })
    }

    @Test fun typeAheadSendsOnlyQueryBiasAndAgent(): Unit = runBlocking {
        server.enqueue(MockResponse().setBody(photonJson))
        val r = search().typeAhead("jachy", GeoPoint(50.1234567, 12.9876543)) as OnlineResult.Ok
        assertThat(r.places.map { it.name }).containsExactly("Jáchymov", "Rovnost").inOrder()
        assertThat(r.places[0].kind).isEqualTo(PlaceKind.TOWN)
        assertThat(r.places[1].kind).isEqualTo(PlaceKind.MINE)
        assertThat(r.places[0].lat).isWithin(1e-6).of(50.3729)
        val req = server.takeRequest()
        assertThat(req.requestUrl!!.queryParameter("q")).isEqualTo("jachy")
        assertThat(req.requestUrl!!.queryParameter("lat")).isEqualTo("50.1235")
        assertThat(req.requestUrl!!.queryParameter("lon")).isEqualTo("12.9877")
        assertThat(req.requestUrl!!.queryParameterNames).containsNoneOf("device", "id", "uid")
        assertThat(req.getHeader("User-Agent")).isEqualTo("FieldTickTest/1.0 (test)")
        assertThat(slept).containsExactly(450L)
    }

    @Test fun tooShortAsksNothing(): Unit = runBlocking {
        assertThat(search().typeAhead("ja", null)).isNull()
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test fun cachedQueryDoesNotHitTheServerAgain(): Unit = runBlocking {
        server.enqueue(MockResponse().setBody(photonJson))
        val s = search()
        s.typeAhead("Jáchymov", null)
        s.typeAhead("jachymov", null)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test fun submitFallsBackToNominatimWithRateLimit(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody("""[{"lat":"50.37","lon":"12.91","display_name":"Jáchymov, okres Karlovy Vary, Česko","name":"Jáchymov","category":"place","type":"town"}]"""))
        val s = search()
        val r = s.submit("Jáchymov", GeoPoint(50.0, 13.0)) as OnlineResult.Ok
        assertThat(r.places.single().source).isEqualTo(OnlinePlace.Source.NOMINATIM)
        assertThat(r.places.single().subtitle).isEqualTo("okres Karlovy Vary, Česko")
        server.takeRequest()
        val n = server.takeRequest()
        assertThat(n.requestUrl!!.queryParameter("accept-language")).isEqualTo("cs")
        assertThat(n.requestUrl!!.queryParameter("format")).isEqualTo("jsonv2")
        assertThat(n.requestUrl!!.queryParameter("bounded")).isEqualTo("0")
        assertThat(n.getHeader("User-Agent")).contains("FieldTickTest")
    }

    @Test fun typeAheadNeverUsesNominatim(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        val r = search().typeAhead("jachymov", null)
        assertThat(r).isEqualTo(OnlineResult.Failed(offline = false))
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test fun garbageIsAFailureNotACrash(): Unit = runBlocking {
        server.enqueue(MockResponse().setBody("<html>nope"))
        assertThat(search().typeAhead("jachymov", null)).isEqualTo(OnlineResult.Failed(offline = false))
    }

    @Test fun offlineIsReportedAsOffline(): Unit = runBlocking {
        val base = server.url("/").toString()
        server.shutdown()
        val g = OnlineGeocoder(ua(), base + "api/", base + "search")
        val r = OnlineSearch(g, sleep = {}).typeAhead("jachymov", null)
        assertThat(r).isEqualTo(OnlineResult.Failed(offline = true))
    }
}
