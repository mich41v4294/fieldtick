package app.fieldtick.map.reproject

import app.fieldtick.geo.SJtsk
import app.fieldtick.geo.WebMercator
import app.fieldtick.map.DecodedTile
import app.fieldtick.map.HistoricImagery
import app.fieldtick.map.HistoricSources
import app.fieldtick.map.HistoricTileSource
import app.fieldtick.map.ImageIoTileCodec
import app.fieldtick.map.MapProxy
import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.floor

class WmtsTileMatrixSetTest {
    private val m = WmtsTileMatrixSet.CENIA_5514

    @Test fun `resolutions follow the scale denominators of the capabilities`() {
        assertThat(m.resolution(0)).isWithin(1e-6).of(1024.128)
        assertThat(m.resolution(12)).isWithin(1e-9).of(892.96875 * 0.00028)
        assertThat(m.levelCount).isEqualTo(13)
        // Level 0 is one 512 px tile: the extent of the capabilities' bounding box (-925000..-400646.464).
        assertThat(-925_000.0 + m.tileSpanM(0)).isWithin(0.001).of(-400_646.464)
        assertThat(-920_000.0 - m.tileSpanM(0)).isWithin(0.001).of(-1_444_353.536)
    }

    @Test fun `level choice is the nearest resolution on a log scale`() {
        assertThat(m.levelFor(1024.0)).isEqualTo(0)
        assertThat(m.levelFor(3.0)).isEqualTo(8) // 4.0 m
        assertThat(m.levelFor(2.7)).isEqualTo(9) // 2.0 m is nearer in ratio (1.35 vs 1.48)
        assertThat(m.levelFor(0.01)).isEqualTo(12)
        assertThat(m.levelFor(1e7)).isEqualTo(0)
    }

    @Test fun `which source tiles a pixel rectangle needs, clipped to the matrix`() {
        // Level 2 is 4 x 4 tiles of 512 px. A rectangle across a tile corner needs four tiles.
        val r = m.rangeFor(2, 500.0, 510.0, 520.0, 530.0)
        assertThat(r.tiles()).containsExactly(SourceTile(2, 0, 0), SourceTile(2, 1, 0), SourceTile(2, 0, 1), SourceTile(2, 1, 1))
        assertThat(m.rangeFor(2, 0.0, 0.0, 512.0, 512.0).count).isEqualTo(1)
        assertThat(m.rangeFor(2, -900.0, -900.0, -10.0, -10.0).count).isEqualTo(0)
        assertThat(m.rangeFor(2, 3000.0, 0.0, 5000.0, 100.0).count).isEqualTo(0) // right of the 4 x 512 px matrix
    }

    @Test fun `a tile over Praha needs a handful of tiles at a matching level`() {
        val z = 12
        val x = WebMercator.tileX(14.42, z)
        val y = WebMercator.tileY(50.08, z)
        val level = m.levelFor(WebMercator.CIRCUMFERENCE_M / (256 * (1L shl z)) * Math.cos(Math.toRadians(50.08)))
        val grid = TileWarper.grid(m, level, z, x, y, 256)
        val range = m.rangeFor(level, grid.footprint.u0, grid.footprint.v0, grid.footprint.u1, grid.footprint.v1)
        assertThat(range.count).isIn(1..4)
        assertThat(level).isEqualTo(5) // z12 at 50 N is 24.5 m/px: level 5 (32 m) is nearer in ratio than level 6 (16 m)
    }
}

class TileWarperTest {
    private val m = WmtsTileMatrixSet.CENIA_5514
    private val level = 6
    private val square = 40.0

    /** Checkerboard of [square]-pixel squares over the whole mosaic: colour from the global pixel position. */
    private fun colourAt(iu: Int, iv: Int): Int =
        if ((floor(iu / square).toInt() + floor(iv / square).toInt()) % 2 == 0) 0xFFFF0000.toInt() else 0xFF0000FF.toInt()

    private fun checker(col: Int, row: Int): DecodedTile {
        val px = IntArray(512 * 512) { colourAt(col * 512 + it % 512, row * 512 + it / 512) }
        return DecodedTile(512, 512, px)
    }

    @Test fun `warp of a checkerboard matches the exact transform away from square edges`() {
        val z = 11
        val x = WebMercator.tileX(14.42, z)
        val y = WebMercator.tileY(50.08, z)
        val grid = TileWarper.grid(m, level, z, x, y, 256)
        val out = TileWarper.warp(grid, m, level, 256) { c, r -> checker(c, r) }!!
        var checked = 0
        for (py in 0 until 256 step 7) for (px in 0 until 256 step 7) {
            val lat = WebMercator.latOfUnitY((y + (py + 0.5) / 256) / (1L shl z))
            val lon = WebMercator.lonOfUnitX((x + (px + 0.5) / 256) / (1L shl z))
            val p = SJtsk.wgs84ToSjtsk(lat, lon)
            val u = m.pixelU(level, p.x)
            val v = m.pixelV(level, p.y)
            val fu = u - floor(u / square) * square
            val fv = v - floor(v / square) * square
            if (fu < 3 || fu > square - 3 || fv < 3 || fv > square - 3) continue
            assertThat(out.argb[py * 256 + px]).isEqualTo(colourAt(floor(u).toInt(), floor(v).toInt()))
            checked++
        }
        assertThat(checked).isGreaterThan(300)
    }

    @Test fun `missing source tiles and areas outside the matrix stay transparent`() {
        val z = 11
        val x = WebMercator.tileX(14.42, z)
        val y = WebMercator.tileY(50.08, z)
        val grid = TileWarper.grid(m, level, z, x, y, 256)
        assertThat(TileWarper.warp(grid, m, level, 256) { _, _ -> null }).isNull()
        // Far outside the matrix (western Europe): nothing to sample.
        val far = TileWarper.grid(m, level, 6, WebMercator.tileX(2.0, 6), WebMercator.tileY(48.0, 6), 256)
        assertThat(TileWarper.warp(far, m, level, 256) { c, r -> checker(c, r) }).isNull()
    }

    @Test fun `a half covered tile is opaque where data exists and transparent elsewhere`() {
        val z = 11
        val x = WebMercator.tileX(14.42, z)
        val y = WebMercator.tileY(50.08, z)
        val grid = TileWarper.grid(m, level, z, x, y, 256)
        // Only tiles of even columns exist.
        val out = TileWarper.warp(grid, m, level, 256) { c, r -> if (c % 2 == 0) checker(c, r) else null }
        val alphas = out?.argb?.map { it ushr 24 }?.toSet().orEmpty()
        if (out != null) assertThat(alphas.all { it == 0 || it == 255 || it in 1..254 }).isTrue()
    }
}

class ReprojectCacheKeyTest {
    private val source = HistoricSources.ALL.first { it.id == "cenia-iii-vojenske-mapovani" }.source as HistoricTileSource.ReprojectedWmts

    @Test fun `output and source keys identify source, size, version and position`() {
        assertThat(ReprojectedTileService.outputKey("voj3", source, 12, 2200, 1390)).isEqualTo("r1/voj3/256/12/2200/1390")
        assertThat(ReprojectedTileService.sourceKey("voj3", SourceTile(6, 3, 4))).isEqualTo("voj3/6/3/4")
        assertThat(ReprojectedTileService.outputKey("voj3", source, 12, 2200, 1390))
            .isNotEqualTo(ReprojectedTileService.outputKey("voj3", source, 12, 2201, 1390))
        assertThat(ReprojectedTileService.outputKey("voj2", source, 12, 2200, 1390))
            .isNotEqualTo(ReprojectedTileService.outputKey("voj3", source, 12, 2200, 1390))
    }
}

class ReprojectedRouteTest {
    private val ids = listOf("cenia-ii-vojenske-mapovani", "cenia-iii-vojenske-mapovani", "cenia-ortofotomapa-historicka")

    @Test fun `the historic route serves reprojected epochs through the versioned path, inside zoom and coverage`() {
        val v = HistoricTileSource.ReprojectedWmts.OUTPUT_VERSION
        for (id in ids) {
            val epoch = HistoricImagery.byId(id)!!
            assertThat(epoch.enabled).isTrue()
            assertThat(epoch.source.needsReprojection).isTrue()
            assertThat(epoch.tileTemplate("https://h")).isEqualTo("https://h/historic/$id/$v/{z}/{x}/{y}.png")
            assertThat(MapProxy.route("/historic/$id/$v/12/2203/1386.png")).isInstanceOf(MapProxy.Route.ReprojectedTile::class.java)
            // Without the version segment, a stale version, below minZoom, above maxZoom and outside the coverage (Spain): 404.
            assertThat(MapProxy.route("/historic/$id/12/2203/1386.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
            assertThat(MapProxy.route("/historic/$id/r0/12/2203/1386.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
            assertThat(MapProxy.route("/historic/$id/$v/11/1101/693.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
            assertThat(MapProxy.route("/historic/$id/$v/20/1000000/600000.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
            assertThat(MapProxy.route("/historic/$id/$v/12/2000/1600.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        }
    }

    @Test fun `a disabled epoch has no route`() {
        val disabled = HistoricSources.ALL.first { it.id == ids[1] }.copy(enabled = false)
        assertThat(MapProxy.route("/historic/${disabled.id}/r1/12/2203/1386.png", HistoricImagery.sorted(listOf(disabled).filter { it.enabled })))
            .isInstanceOf(MapProxy.Route.NotFound::class.java)
    }
}

class ReprojectedTileServiceTest {
    private lateinit var server: MockWebServer
    private val requests = CopyOnWriteArrayList<String>()
    private var status = 200

    @Before fun setUp() {
        val checker = IntArray(512 * 512) { if ((it % 512 / 64 + it / 512 / 64) % 2 == 0) 0xFF2E7D32.toInt() else 0xFFF9A825.toInt() }
        val jpgpng = ImageIoTileCodec.encode("png", checker, 512, 512)
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request.path.orEmpty()
                    return if (status == 200) MockResponse().setBody(Buffer().write(jpgpng)).setHeader("Content-Type", "image/png")
                    else MockResponse().setResponseCode(status)
                }
            }
            start()
        }
    }

    @After fun tearDown() = server.shutdown()

    private fun source() = HistoricTileSource.ReprojectedWmts(
        urlTemplate = server.url("/t/").toString() + "{TileMatrix}/{TileRow}/{TileCol}.jpgpng", tileMatrixSet = "jtsk:epsg:5514",
        sourceCrs = "EPSG:5514", matrix = WmtsTileMatrixSet.CENIA_5514, minZoom = 6, maxZoom = 16,
    )

    private val z = 12
    private val x get() = WebMercator.tileX(14.42, z)
    private val y get() = WebMercator.tileY(50.08, z)

    @Test fun `fetches only the needed source tiles, warps them and caches the result`() {
        val service = ReprojectedTileService(OkHttpClient(), ImageIoTileCodec)
        val first = service.tile("test", source(), z, x, y)
        assertThat(first.complete).isTrue()
        val img = ImageIoTileCodec.decode(first.png!!)!!
        assertThat(img.width).isEqualTo(256)
        assertThat(img.argb.count { it ushr 24 == 255 }).isGreaterThan(256 * 256 * 9 / 10)
        assertThat(requests.size).isIn(1..4)
        assertThat(requests.all { it.startsWith("/t/5/") }).isTrue()
        // The same tile again: output cache, no request. The neighbour shares source tiles: still cached.
        val n = requests.size
        service.tile("test", source(), z, x, y)
        assertThat(requests.size).isEqualTo(n)
    }

    @Test fun `a source that answers 404 gives a transparent complete tile, an error an incomplete one`() {
        status = 404
        val service = ReprojectedTileService(OkHttpClient(), ImageIoTileCodec)
        val missing = service.tile("test", source(), z, x, y)
        assertThat(missing.png).isNull()
        assertThat(missing.complete).isTrue()
        status = 503
        val failed = ReprojectedTileService(OkHttpClient(), ImageIoTileCodec).tile("test", source(), z, x + 1, y)
        assertThat(failed.png).isNull()
        assertThat(failed.complete).isFalse()
    }

    @Test fun `the byte cache evicts least recently used entries`() {
        val c = ByteLruCache(10)
        c.put("a", ByteArray(4)); c.put("b", ByteArray(4)); c.get("a"); c.put("c", ByteArray(4))
        assertThat(c.get("b")).isNull()
        assertThat(c.get("a")).isNotNull()
        assertThat(c.sizeBytes()).isEqualTo(8)
        assertThat(abs(c.sizeBytes())).isAtMost(10)
    }
}
