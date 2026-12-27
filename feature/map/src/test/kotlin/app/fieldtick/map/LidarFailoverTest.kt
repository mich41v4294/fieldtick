package app.fieldtick.map

import app.fieldtick.map.UpstreamBreaker.Decision
import com.google.common.truth.Truth.assertThat
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import java.io.IOException

class LidarFailoverTest {
    private var now = 0L
    private val min = 60_000L

    private fun breaker() = UpstreamBreaker({ now })

    private fun trip(b: UpstreamBreaker) = repeat(3) { b.onFailure(b.acquire()) }

    @Test
    fun `closed breaker keeps using the primary and tolerates isolated failures`() {
        val b = breaker()
        b.onFailure(b.acquire()); b.onFailure(b.acquire())
        b.onSuccess(b.acquire())
        b.onFailure(b.acquire()); b.onFailure(b.acquire())
        assertThat(b.isOpen).isFalse()
        assertThat(b.acquire()).isEqualTo(Decision.PRIMARY)
    }

    @Test
    fun `three consecutive failures open it and the primary is left alone for ten minutes`() {
        val b = breaker()
        trip(b)
        assertThat(b.isOpen).isTrue()
        repeat(50) { assertThat(b.acquire()).isEqualTo(Decision.FALLBACK) }
        now = 10 * min - 1
        assertThat(b.acquire()).isEqualTo(Decision.FALLBACK)
    }

    @Test
    fun `after the cooldown exactly one probe goes out and success closes it`() {
        val b = breaker()
        trip(b)
        now = 10 * min
        assertThat(b.acquire()).isEqualTo(Decision.PROBE)
        repeat(20) { assertThat(b.acquire()).isEqualTo(Decision.FALLBACK) } // no storm while the probe is in flight
        b.onSuccess(Decision.PROBE)
        assertThat(b.isOpen).isFalse()
        assertThat(b.acquire()).isEqualTo(Decision.PRIMARY)
    }

    @Test
    fun `failed probes double the cooldown up to one hour`() {
        val b = breaker()
        trip(b)
        now = 10 * min
        for (next in listOf(20L, 40L, 60L, 60L)) {
            assertThat(b.acquire()).isEqualTo(Decision.PROBE)
            b.onFailure(Decision.PROBE)
            now += next * min - 1
            assertThat(b.acquire()).isEqualTo(Decision.FALLBACK)
            now += 1
        }
    }

    @Test
    fun `a Retry-After longer than the cooldown is honoured but capped at one hour`() {
        val b = breaker()
        repeat(2) { b.onFailure(b.acquire()) }
        b.onFailure(b.acquire(), retryAfterMs = 30 * min)
        now = 29 * min
        assertThat(b.acquire()).isEqualTo(Decision.FALLBACK)
        now = 30 * min
        assertThat(b.acquire()).isEqualTo(Decision.PROBE)
        b.onFailure(Decision.PROBE, retryAfterMs = 10 * 60 * min)
        now += 59 * min
        assertThat(b.acquire()).isEqualTo(Decision.FALLBACK)
    }

    @Test
    fun `an abandoned probe frees the slot without penalty`() {
        val b = breaker()
        trip(b)
        now = 10 * min
        assertThat(b.acquire()).isEqualTo(Decision.PROBE)
        b.onAbandon(Decision.PROBE)
        assertThat(b.acquire()).isEqualTo(Decision.PROBE)
    }

    @Test
    fun `failover publishes which providers are on their fallback`() {
        val f = LidarFailover({ now })
        assertThat(f.onFallback.value).isEmpty()
        repeat(3) { f.onFailure("sk", f.acquire("sk")) }
        assertThat(f.onFallback.value).containsExactly("sk")
        now = 10 * min
        f.onSuccess("sk", f.acquire("sk"))
        assertThat(f.onFallback.value).isEmpty()
    }

    // --- MapProxy with a mock server ----------------------------------------------------------

    private class Server : Interceptor {
        var primary: (Request) -> Response = { ok(it, "primary") }
        val requests = mutableListOf<String>()
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            requests += req.url.toString()
            return if (req.url.host == "zbgisws.skgeodesy.sk") primary(req) else ok(req, "fallback")
        }
        val primaryCount get() = requests.count { "zbgisws" in it }
        val fallbackCount get() = requests.count { "freemap" in it }
    }

    private class Env(var allowed: Boolean = true) {
        var now = 0L
        val server = Server()
        val failover = LidarFailover({ now })
        private val proxy = MapProxy(OkHttpClient(), failover = failover, fallbackAllowed = { allowed }) { now }
        private val client = OkHttpClient.Builder().addInterceptor(proxy).addInterceptor(server).build()
        /** Distinct central-Slovakia tiles at z10 (all inside the national border). */
        fun tile(i: Int = 0): Response =
            client.newCall(Request.Builder().url("${MapProxy.BASE_URL}/lidar2/sk/10/${566 + i % 7}/352.png").build()).execute()
    }

    @Test
    fun `primary 503 serves the tile from Freemap, then the primary is not contacted again`() {
        val env = Env()
        env.server.primary = { fail(it, 503) }
        env.tile().use { assertThat(it.body!!.string()).isEqualTo("fallback") } // per-tile fallback, failure 1
        env.tile(1).use { assertThat(it.body!!.string()).isEqualTo("fallback") }
        env.tile(2).use { assertThat(it.body!!.string()).isEqualTo("fallback") } // failure 3: open
        assertThat(env.failover.onFallback.value).containsExactly("sk")
        val before = env.server.primaryCount
        repeat(100) { env.tile(it).use { r -> assertThat(r.body!!.string()).isEqualTo("fallback") } }
        assertThat(env.server.primaryCount).isEqualTo(before) // no request storm
        assertThat(before).isEqualTo(3)
    }

    @Test
    fun `recovery probes the primary once and switches back`() {
        val env = Env()
        env.server.primary = { fail(it, 503) }
        repeat(3) { env.tile(it).use { } }
        env.server.primary = { ok(it, "primary") }
        env.now = 9 * 60_000L
        env.tile(10).use { assertThat(it.body!!.string()).isEqualTo("fallback") }
        env.now = 10 * 60_000L
        env.tile(11).use { assertThat(it.body!!.string()).isEqualTo("primary") } // the probe
        assertThat(env.failover.onFallback.value).isEmpty()
        env.tile(12).use { assertThat(it.body!!.string()).isEqualTo("primary") }
    }

    @Test
    fun `failed probe keeps the fallback and waits longer`() {
        val env = Env()
        env.server.primary = { fail(it, 503) }
        repeat(3) { env.tile(it).use { } }
        env.now = 10 * 60_000L
        env.tile(20).use { assertThat(it.body!!.string()).isEqualTo("fallback") } // probe fails, tile still served
        val n = env.server.primaryCount
        env.now = 29 * 60_000L
        env.tile(21).use { assertThat(it.body!!.string()).isEqualTo("fallback") }
        assertThat(env.server.primaryCount).isEqualTo(n)
    }

    @Test
    fun `one bad tile falls back without opening the breaker and 404 is not a failure`() {
        val env = Env()
        var calls = 0
        env.server.primary = { if (calls++ == 0) fail(it, 500) else if (calls == 2) fail(it, 404) else ok(it, "primary") }
        env.tile().use { assertThat(it.body!!.string()).isEqualTo("fallback") }
        env.tile(1).use { assertThat(it.code).isEqualTo(404) }
        env.tile(2).use { assertThat(it.body!!.string()).isEqualTo("primary") }
        assertThat(env.failover.onFallback.value).isEmpty()
    }

    @Test
    fun `network errors and XML error pages also fall back`() {
        val env = Env()
        env.server.primary = { throw IOException("timeout") }
        env.tile().use { assertThat(it.body!!.string()).isEqualTo("fallback") }
        env.server.primary = { ok(it, "<ServiceException/>", "text/xml") }
        env.tile(1).use { assertThat(it.body!!.string()).isEqualTo("fallback") }
    }

    @Test
    fun `offline pack downloads never use the fallback`() {
        val env = Env(allowed = false)
        env.server.primary = { fail(it, 503) }
        repeat(3) { env.tile(it).use { r -> assertThat(r.code).isEqualTo(503) } }
        repeat(5) { try { env.tile(it).close(); error("expected IOException") } catch (_: IOException) { } }
        assertThat(env.server.fallbackCount).isEqualTo(0)
        assertThat(env.server.primaryCount).isEqualTo(3) // breaker stops the hammering
    }

    private companion object {
        fun ok(req: Request, body: String, type: String = "application/octet-stream") =
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Content-Type", type).body(body.toResponseBody(type.toMediaType())).build()

        fun fail(req: Request, code: Int) =
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body("".toResponseBody(null)).build()
    }
}
