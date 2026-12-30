package app.fieldtick.map

import app.fieldtick.net.FieldTickHttp
import com.google.common.truth.Truth.assertThat
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Map requests carry MapLibre's own User-Agent; tile servers must still see the FieldTick one. */
class MapUserAgentTest {
    private val server = MockWebServer()
    private var savedUa = ""

    @Before fun setUp() {
        savedUa = FieldTickHttp.userAgent
        FieldTickHttp.userAgent = "FieldTick/1 (map test)"
        server.start()
    }

    @After fun tearDown() {
        FieldTickHttp.userAgent = savedUa
        server.shutdown()
    }

    @Test fun mapLibreUserAgentIsReplacedByTheFieldTickOne() {
        server.enqueue(MockResponse().setBody("tile"))
        val client = FieldTickHttp.client(FieldTickHttp.Profile.MAP).newBuilder()
            .apply { interceptors().add(0, DropUserAgentInterceptor) }
            .build()

        client.newCall(Request.Builder().url(server.url("/1/2/3.pbf")).header("User-Agent", "MapLibre Android/11").build())
            .execute().close()

        assertThat(server.takeRequest().getHeader("User-Agent")).isEqualTo("FieldTick/1 (map test)")
    }
}
