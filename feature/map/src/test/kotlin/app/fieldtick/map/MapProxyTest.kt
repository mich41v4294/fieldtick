package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class MapProxyTest {
    private val base = MapProxy.BASE_URL

    @Test
    fun `routes`() {
        assertThat(MapProxy.route("/style/topo.json")).isEqualTo(MapProxy.Route.Style("topo"))
        assertThat(MapProxy.route("/style/nope.json")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/style/topo")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/ofm/omt/14/8849/5551.pbf")).isEqualTo(MapProxy.Route.OfmTile(14, 8849, 5551))
        assertThat(MapProxy.route("/ofm/omt/15/1/1.pbf")).isInstanceOf(MapProxy.Route.NotFound::class.java) // > maxzoom
        assertThat(MapProxy.route("/ofm/omt/2/4/1.pbf")).isInstanceOf(MapProxy.Route.NotFound::class.java) // x out of range
        assertThat(MapProxy.route("/ofm/omt/2/1/1.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/ofm/sprite/liberty@2x.png")).isEqualTo(MapProxy.Route.OfmSprite("liberty", null, "@2x.png"))
        assertThat(MapProxy.route("/ofm/sprite/bright.json")).isEqualTo(MapProxy.Route.OfmSprite("bright", null, ".json"))
        assertThat(MapProxy.route("/ofm/sprite/bright~extra@2x.json")).isEqualTo(MapProxy.Route.OfmSprite("bright", "extra", "@2x.json"))
        assertThat(MapProxy.route("/ofm/sprite/evil.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/ofm/fonts/Noto%20Sans%20Regular/0-255.pbf"))
            .isEqualTo(MapProxy.Route.Upstream("https://tiles.openfreemap.org/fonts/Noto%20Sans%20Regular/0-255.pbf"))
        assertThat(MapProxy.route("/ofm/natural_earth/ne2sr/3/4/2.png"))
            .isEqualTo(MapProxy.Route.Upstream("https://tiles.openfreemap.org/natural_earth/ne2sr/3/4/2.png"))
        assertThat(MapProxy.route("/ofm/styles/liberty")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/ofm/fonts/../planet")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/dem/12/2213/1403.png"))
            .isEqualTo(MapProxy.Route.Upstream("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/12/2213/1403.png"))
        assertThat(MapProxy.route("/dem/13/1/1.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
    }

    @Test
    fun `cz orthophoto uses ArcGIS row-before-column order and coverage`() {
        // Tile containing Jáchymov (50.372, 12.915) at z15.
        val z = 15
        val x = GeoMath.lonToTileX(12.915, z).toInt()
        val y = GeoMath.latToTileY(50.372, z).toInt()
        assertThat(MapProxy.route("/cz/$z/$x/$y")).isEqualTo(MapProxy.Route.Upstream("${MapProxy.CZ_UPSTREAM}/$z/$y/$x"))
        // Vienna is outside CZ coverage → local 404.
        val vx = GeoMath.lonToTileX(16.37, z).toInt()
        val vy = GeoMath.latToTileY(48.21, z).toInt()
        assertThat(MapProxy.route("/cz/$z/$vx/$vy")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/cz/6/34/21")).isInstanceOf(MapProxy.Route.NotFound::class.java) // below min zoom
    }

    @Test
    fun `sk orthophoto WMS bbox is the tile's EPSG 3857 extent`() {
        val z = 14
        val x = GeoMath.lonToTileX(21.26, z).toInt()
        val y = GeoMath.latToTileY(48.72, z).toInt()
        val r = MapProxy.route("/sk/$z/$x/$y") as MapProxy.Route.Upstream
        assertThat(r.url).startsWith(MapProxy.SK_WMS + "?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=1")
        assertThat(r.url).contains("CRS=EPSG:3857")
        val bbox = r.url.substringAfter("BBOX=").substringBefore('&').split(',').map { it.toDouble() }
        val b = GeoMath.tileBounds(z, x, y)
        val (minX, minY) = GeoMath.toWebMercator(b.south, b.west)
        val (maxX, maxY) = GeoMath.toWebMercator(b.north, b.east)
        assertThat(bbox[0]).isWithin(0.01).of(minX)
        assertThat(bbox[1]).isWithin(0.01).of(minY)
        assertThat(bbox[2]).isWithin(0.01).of(maxX)
        assertThat(bbox[3]).isWithin(0.01).of(maxY)
        // Prague is outside SK coverage.
        val px = GeoMath.lonToTileX(14.43, z).toInt()
        val py = GeoMath.latToTileY(50.08, z).toInt()
        assertThat(MapProxy.route("/sk/$z/$px/$py")).isInstanceOf(MapProxy.Route.NotFound::class.java)
    }

    // --- Interceptor behaviour with a fake network (no real I/O) --------------------------------

    private class FakeNet : Interceptor {
        val requests = mutableListOf<Request>()
        var tileJson = StyleFixtures.TILEJSON
        var failMetadata = false
        var styleBody = StyleFixtures.LIBERTY
        /** Tiles of this build answer 404 (retired build). */
        var retiredBuild: String? = null

        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            requests += req
            val url = req.url.toString()
            assertThat(req.url.host).isNotEqualTo(MapProxy.VIRTUAL_HOST) // never leaks to the network
            val body = when {
                url == "https://tiles.openfreemap.org/styles/liberty" || url == "https://tiles.openfreemap.org/styles/bright" ->
                    if (failMetadata) throw IOException("offline") else styleBody
                url == "https://tiles.openfreemap.org/planet" -> if (failMetadata) throw IOException("offline") else tileJson
                else -> "tile:$url"
            }
            val retired = retiredBuild
            if (retired != null && url.contains(retired)) {
                return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                    .body("".toResponseBody(null)).build()
            }
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/octet-stream".toMediaType())).build()
        }
    }

    private class Env {
        var now = 1_000_000L
        val net = FakeNet()
        private val upstream = OkHttpClient.Builder().addInterceptor(UserAgentInterceptor("FieldTick-test/1")).addInterceptor(net).build()
        val proxy = MapProxy(upstream) { now }
        val client: OkHttpClient = upstream.newBuilder().apply {
            interceptors().clear()
            addInterceptor(UserAgentInterceptor("FieldTick-test/1"))
            addInterceptor(proxy)
            addInterceptor(net)
        }.build()

        fun get(url: String): Response = client.newCall(Request.Builder().url(url).build()).execute()
    }

    @Test
    fun `serves composed styles locally`() {
        val env = Env()
        env.get(BaseMap.TOPO.styleUrl).use { r ->
            assertThat(r.code).isEqualTo(200)
            assertThat(r.header("Content-Type")).isEqualTo("application/json")
            val body = r.body!!.string()
            assertThat(body).contains(StyleComposer.HILLSHADE_LAYER_ID)
            assertThat(body).doesNotContain("https://tiles.openfreemap.org")
        }
        env.get(BaseMap.SATELLITE.styleUrl).use { r -> assertThat(r.body!!.string()).contains(StyleComposer.CZ_SOURCE_ID) }
        // Only the upstream style was fetched (satellite needs no network).
        assertThat(env.net.requests.map { it.url.toString() }).containsExactly("https://tiles.openfreemap.org/styles/liberty")
        assertThat(env.get("$base/style/nope.json").code).isEqualTo(404)
    }

    @Test
    fun `vector tiles resolve the current build, cache it, and send the User-Agent`() {
        val env = Env()
        env.get("$base/ofm/omt/14/8849/5551.pbf").use { r ->
            assertThat(r.body!!.string()).isEqualTo("tile:https://tiles.openfreemap.org/planet/20261220_080001_pt/14/8849/5551.pbf")
        }
        env.get("$base/ofm/omt/14/8850/5551.pbf").close()
        val urls = env.net.requests.map { it.url.toString() }
        assertThat(urls.count { it == "https://tiles.openfreemap.org/planet" }).isEqualTo(1)
        assertThat(env.net.requests.map { it.header("User-Agent") }.toSet()).containsExactly("FieldTick-test/1")

        // After the TTL a new build is picked up.
        env.net.tileJson = StyleFixtures.TILEJSON_NEXT
        env.now += MapProxy.METADATA_TTL_MS + 1
        env.get("$base/ofm/omt/14/8849/5551.pbf").use { r -> assertThat(r.body!!.string()).contains("20261227_080001_pt") }
    }

    @Test
    fun `stale metadata is used when the network fails, IOException when there is none`() {
        val env = Env()
        env.get("$base/ofm/omt/10/553/350.pbf").close()
        env.net.failMetadata = true
        env.now += MapProxy.METADATA_TTL_MS + 1
        env.get("$base/ofm/omt/10/553/350.pbf").use { r -> assertThat(r.body!!.string()).contains("20261220_080001_pt") }

        val cold = Env().also { it.net.failMetadata = true }
        assertThrows(IOException::class.java) { cold.get("$base/ofm/omt/10/553/350.pbf") }
        assertThrows(IOException::class.java) { cold.get(BaseMap.TOPO.styleUrl) }
    }

    @Test
    fun `sprites follow the upstream style's versioned path`() {
        val env = Env()
        env.get("$base/ofm/sprite/liberty@2x.png").use { r ->
            assertThat(r.body!!.string()).isEqualTo("tile:https://tiles.openfreemap.org/sprites/ofm_f384/ofm@2x.png")
        }
    }

    @Test
    fun `out of coverage tiles never reach the network`() {
        val env = Env()
        val z = 15
        val vx = GeoMath.lonToTileX(16.37, z).toInt()
        val vy = GeoMath.latToTileY(48.21, z).toInt()
        env.get("$base/cz/$z/$vx/$vy").use { r -> assertThat(r.code).isEqualTo(404) }
        assertThat(env.net.requests).isEmpty()
    }

    @Test
    fun `Slovak LIDAR proxy preserves XYZ coordinates and JPEG upstream`() {
        val env = Env()
        env.get("$base/lidar/sk/10/572/352.png").use { r ->
            assertThat(r.code).isEqualTo(200)
            assertThat(r.body!!.string()).isEqualTo("tile:https://dmr5-shading.tiles.freemap.sk/10/572/352.jpg")
        }
    }

    @Test
    fun `other hosts pass straight through`() {
        val env = Env()
        env.get("https://example.org/x").use { r -> assertThat(r.body!!.string()).isEqualTo("tile:https://example.org/x") }
    }

    @Test
    fun `garbage upstream style becomes IOException and is not cached`() {
        val env = Env()
        env.net.styleBody = "<html>captive portal</html>"
        // A RuntimeException here would crash the app on OkHttp's dispatcher thread (enqueue).
        assertThrows(IOException::class.java) { env.get(BaseMap.TOPO.styleUrl) }
        assertThrows(IOException::class.java) { env.get("$base/ofm/sprite/liberty.json") }
        env.net.styleBody = """{"version":8,"sources":[],"layers":{}}"""
        assertThrows(IOException::class.java) { env.get(BaseMap.TOPO.styleUrl) }
        env.net.styleBody = StyleFixtures.LIBERTY
        env.get(BaseMap.TOPO.styleUrl).use { r -> assertThat(r.code).isEqualTo(200) }
    }

    @Test
    fun `retired build triggers one TileJSON refresh and a retry`() {
        val env = Env()
        env.get("$base/ofm/omt/10/553/350.pbf").close() // caches build 20261220
        env.now += 2 * MapProxy.MIN_REFRESH_MS
        env.net.retiredBuild = "20261220_080001_pt"
        env.net.tileJson = StyleFixtures.TILEJSON_NEXT
        env.get("$base/ofm/omt/10/553/351.pbf").use { r ->
            assertThat(r.code).isEqualTo(200)
            assertThat(r.body!!.string()).contains("20261227_080001_pt")
        }
        // A genuinely missing tile on the current build is passed through (no refresh storm).
        env.net.retiredBuild = "20261227_080001_pt"
        val before = env.net.requests.count { it.url.toString() == "https://tiles.openfreemap.org/planet" }
        env.get("$base/ofm/omt/10/553/352.pbf").use { r -> assertThat(r.code).isEqualTo(404) }
        val after = env.net.requests.count { it.url.toString() == "https://tiles.openfreemap.org/planet" }
        assertThat(after).isEqualTo(before) // within MIN_REFRESH_MS of the last fetch
    }
}
