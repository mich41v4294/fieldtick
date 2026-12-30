package app.fieldtick.zhava.data

import app.fieldtick.community.testkit.communityClock
import app.fieldtick.community.testkit.gate
import app.fieldtick.community.data.*

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Localhost MockWebServer only: no request ever leaves the machine. */
class ZhavaApiTest {
    private val server = MockWebServer()
    private val clock = communityClock()
    private lateinit var gate: RequestGate
    private lateinit var api: ZhavaApi

    @Before
    fun setUp() {
        (server.dispatcher as QueueDispatcher).setFailFast(true) // unexpected request → instant 404
        server.start()
        gate = clock.gate()
        api = ZhavaApi(
            baseUrl = server.url("/").toString(),
            userAgent = ZhavaApi.userAgent("1.0"),
            gate = gate,
            now = clock::nowMs,
        )
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private fun take(): RecordedRequest = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)) { "no request" }

    private fun json(body: String, code: Int = 200) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun `user agent string`() {
        assertThat(ZhavaApi.userAgent("1.0")).isEqualTo("FieldTick/1.0 (Android; personal viewer)")
    }

    @Test
    fun `sends descriptive headers and no credentials`() = runBlocking {
        server.enqueue(json("[]"))
        val r = api.get(ZhavaUrls.pointsPath())
        assertThat(r).isEqualTo(ApiResult.Ok("[]", Validators()))

        val req = take()
        assertThat(req.method).isEqualTo("GET")
        assertThat(req.path).isEqualTo("/api/1.0/all/points?flag_temporary=1&flag_obsolete=0")
        assertThat(req.getHeader("User-Agent")).isEqualTo("FieldTick/1.0 (Android; personal viewer)")
        assertThat(req.getHeader("Accept")).isEqualTo("application/json")
        assertThat(req.getHeader("X-Requested-With")).isEqualTo("XMLHttpRequest")
        assertThat(req.getHeader("Authorization")).isNull()
        assertThat(req.getHeader("Cookie")).isNull()
        assertThat(req.getHeader("X-API-Key")).isNull()
        assertThat(req.getHeader("If-None-Match")).isNull()
        assertThat(req.getHeader("If-Modified-Since")).isNull()
        for ((name, value) in req.headers) {
            assertThat(name.lowercase()).doesNotContain("token")
            assertThat(name.lowercase()).doesNotContain("api-key")
            assertThat(value.lowercase()).doesNotContain("token")
        }
        assertThat(req.requestUrl!!.queryParameterNames.map { it.lowercase() }).containsNoneOf("token", "api_key", "apikey", "key")
    }

    @Test
    fun `returns validators from the answer`() = runBlocking {
        server.enqueue(json("{\"list\":[]}").setHeader("ETag", "\"v1\"").setHeader("Last-Modified", "Wed, 23 Dec 2026 10:00:00 GMT"))
        val r = api.get(ZhavaUrls.stationsPath()) as ApiResult.Ok
        assertThat(r.body).isEqualTo("{\"list\":[]}")
        assertThat(r.validators).isEqualTo(Validators("\"v1\"", "Wed, 23 Dec 2026 10:00:00 GMT"))
    }

    @Test
    fun `conditional request with known validators, 304 is NotModified`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(304))
        val r = api.get(ZhavaUrls.pointsPath(), Validators("\"v1\"", "Wed, 23 Dec 2026 10:00:00 GMT"))
        assertThat(r).isEqualTo(ApiResult.NotModified)
        val req = take()
        assertThat(req.getHeader("If-None-Match")).isEqualTo("\"v1\"")
        assertThat(req.getHeader("If-Modified-Since")).isEqualTo("Wed, 23 Dec 2026 10:00:00 GMT")
        assertThat(gate.consecutiveFailures).isEqualTo(0)
    }

    @Test
    fun `429 with Retry-After backs off, next call is throttled locally`() = runBlocking {
        server.enqueue(json("slow down", 429).setHeader("Retry-After", "120"))
        val r = api.get(ZhavaUrls.pointsPath())
        assertThat(r).isEqualTo(ApiResult.HttpError(429, 120_000))
        assertThat(api.backoffUntilMs - clock.nowMs()).isAtLeast(119_000)

        val next = api.get(ZhavaUrls.stationsPath())
        assertThat(next).isInstanceOf(ApiResult.Throttled::class.java)
        assertThat((next as ApiResult.Throttled).untilMs).isEqualTo(api.backoffUntilMs)
        assertThat(server.requestCount).isEqualTo(1) // nothing was sent
    }

    @Test
    fun `short Retry-After delays the next request instead of dropping it`() = runBlocking {
        server.enqueue(json("busy", 429).setHeader("Retry-After", "5"))
        server.enqueue(json("[]"))
        assertThat(api.get(ZhavaUrls.pointsPath())).isEqualTo(ApiResult.HttpError(429, 5_000))
        val before = clock.nowMs()
        val r = api.get(ZhavaUrls.pointsPath())
        assertThat(r).isInstanceOf(ApiResult.Ok::class.java)
        assertThat(clock.nowMs() - before).isAtLeast(5_000) // waited out the back-off
        assertThat(server.requestCount).isEqualTo(2)
        assertThat(gate.consecutiveFailures).isEqualTo(0) // success resets
        assertThat(api.backoffUntilMs).isEqualTo(0)
    }

    @Test
    fun `5xx backs off, other 4xx does not`() = runBlocking {
        server.enqueue(json("nope", 404))
        assertThat(api.get(ZhavaUrls.pointDetailPath(1))).isEqualTo(ApiResult.HttpError(404, null))
        assertThat(api.backoffUntilMs).isEqualTo(0)

        server.enqueue(json("oops", 503))
        assertThat(api.get(ZhavaUrls.pointDetailPath(2))).isEqualTo(ApiResult.HttpError(503, null))
        assertThat(api.backoffUntilMs).isGreaterThan(clock.nowMs())
        assertThat(gate.consecutiveFailures).isEqualTo(1)
    }

    @Test
    fun `network failure becomes NetworkError and backs off`() = runBlocking {
        server.shutdown()
        val r = api.get(ZhavaUrls.pointsPath())
        assertThat(r).isInstanceOf(ApiResult.NetworkError::class.java)
        assertThat(gate.consecutiveFailures).isEqualTo(1)
        assertThat(api.backoffUntilMs).isGreaterThan(clock.nowMs())
    }

    @Test
    fun `concurrent identical GETs coalesce into one request`() = runBlocking {
        server.enqueue(json("[{\"id\":1}]").setBodyDelay(300, TimeUnit.MILLISECONDS))
        val results = (1..3).map { async { api.get(ZhavaUrls.pointsPath()) } }.awaitAll()
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(results.toSet()).containsExactly(ApiResult.Ok("[{\"id\":1}]", Validators()))

        // Once finished, the next call is a new request.
        server.enqueue(json("[]"))
        assertThat(api.get(ZhavaUrls.pointsPath())).isEqualTo(ApiResult.Ok("[]", Validators()))
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `different paths are not coalesced`() = runBlocking {
        server.enqueue(json("[1]").setBodyDelay(200, TimeUnit.MILLISECONDS))
        server.enqueue(json("[1]").setBodyDelay(200, TimeUnit.MILLISECONDS))
        val r = listOf(
            async { api.get(ZhavaUrls.pointDetailPath(1)) },
            async { api.get(ZhavaUrls.pointDetailPath(2)) },
        ).awaitAll()
        assertThat(r).containsExactly(ApiResult.Ok("[1]", Validators()), ApiResult.Ok("[1]", Validators()))
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `request starts are spaced by the gate gate`() = runBlocking {
        server.enqueue(json("[]"))
        server.enqueue(json("[]"))
        val t0 = clock.nowMs()
        api.get(ZhavaUrls.pointDetailPath(1))
        api.get(ZhavaUrls.pointDetailPath(2))
        assertThat(clock.nowMs() - t0).isAtLeast(1_000)
    }
}
