package app.fieldtick.net

import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test

class FieldTickHttpTest {
    private fun ms(s: Long) = (s * 1000).toInt()

    @Test
    fun `timeouts per service`() {
        // service -> (connect, read, write, call) in seconds, as the clients were configured before the factory existed.
        val expected = mapOf(
            FieldTickHttp.Profile.DEFAULT to listOf(10L, 10L, 10L, 0L),
            FieldTickHttp.Profile.MAP to listOf(15L, 30L, 10L, 0L),
            FieldTickHttp.Profile.GEOLOGY to listOf(10L, 10L, 10L, 15L),
            FieldTickHttp.Profile.COMMUNITY to listOf(15L, 45L, 10L, 90L),
            FieldTickHttp.Profile.COMMUNITY_IMAGES to listOf(15L, 30L, 10L, 0L),
            FieldTickHttp.Profile.DRIVE to listOf(20L, 60L, 60L, 0L),
        )
        assertThat(expected.keys).containsExactlyElementsIn(FieldTickHttp.Profile.values().toList())
        for ((profile, t) in expected) {
            val c = FieldTickHttp.client(profile)
            assertThat(listOf(c.connectTimeoutMillis, c.readTimeoutMillis, c.writeTimeoutMillis, c.callTimeoutMillis))
                .containsExactly(ms(t[0]), ms(t[1]), ms(t[2]), ms(t[3])).inOrder()
        }
    }

    @Test
    fun `the default profile equals OkHttp's own defaults`() {
        val d = OkHttpClient()
        val c = FieldTickHttp.client()
        assertThat(c.connectTimeoutMillis).isEqualTo(d.connectTimeoutMillis)
        assertThat(c.readTimeoutMillis).isEqualTo(d.readTimeoutMillis)
        assertThat(c.writeTimeoutMillis).isEqualTo(d.writeTimeoutMillis)
        assertThat(c.callTimeoutMillis).isEqualTo(d.callTimeoutMillis)
    }

    @Test
    fun `clients share one connection pool, the map client has its own dispatcher`() {
        val a = FieldTickHttp.client(FieldTickHttp.Profile.COMMUNITY)
        val m = FieldTickHttp.client(FieldTickHttp.Profile.MAP)
        assertThat(a.connectionPool).isSameInstanceAs(FieldTickHttp.base.connectionPool)
        assertThat(m.connectionPool).isSameInstanceAs(FieldTickHttp.base.connectionPool)
        assertThat(a.dispatcher).isSameInstanceAs(FieldTickHttp.base.dispatcher)
        assertThat(m.dispatcher).isNotSameInstanceAs(FieldTickHttp.base.dispatcher)
        assertThat(m.dispatcher.maxRequestsPerHost).isEqualTo(4)
        assertThat(m.dispatcher.maxRequests).isEqualTo(16)
    }

    @Test
    fun `a client derived from another keeps its interceptors and gets the new timeouts`() {
        val from = OkHttpClient.Builder().addInterceptor(UserAgentInterceptor("x")).build()
        val c = FieldTickHttp.client(FieldTickHttp.Profile.COMMUNITY, from)
        assertThat(c.interceptors).hasSize(1)
        assertThat(c.callTimeoutMillis).isEqualTo(90_000)
    }

    @Test
    fun `the user agent interceptor sets the header on every request`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("ok"))
            val c = FieldTickHttp.client { addInterceptor(UserAgentInterceptor("FieldTick/9 (test)")) }
            c.newCall(Request.Builder().url(server.url("/")).header("User-Agent", "other").build()).execute().close()
            assertThat(server.takeRequest().getHeader("User-Agent")).isEqualTo("FieldTick/9 (test)")
        }
    }
}
