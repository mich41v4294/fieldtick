package app.fieldtick.terrain

import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.terrain.DemGrid
import app.fieldtick.model.terrain.ElevationSample
import app.fieldtick.model.terrain.TerrainInfo
import app.fieldtick.model.terrain.TerrainKind
import app.fieldtick.net.FieldTickHttp
import com.google.common.truth.Truth.assertThat
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FetchAndCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val requests = ArrayList<RecordedRequest>()
    private var handler: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(404) }

    // A 60 x 40 m area near Prague.
    private val polygon = GeoPolygon(
        listOf(GeoPoint(50.0000, 14.4000), GeoPoint(50.0000, 14.4009), GeoPoint(50.00036, 14.4009), GeoPoint(50.00036, 14.4000)),
    )

    @Before fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse { requests += request; return handler(request) }
        }
        server.start()
    }

    @After fun stop() { server.shutdown() }

    private fun source(id: String, protocol: DemProtocol, layer: String = "L", cover: Bbox = Bbox(40.0, 0.0, 60.0, 30.0), maxKm2: Double? = null) =
        DemSource(id, id, 2.0, protocol, server.url("/svc/$id").toString().trimEnd('/'), layer, cover, "credit $id", "CC", maxKm2, null)

    private fun fetcher(vararg sources: DemSource) =
        DemFetcher(FieldTickHttp.client().also { FieldTickHttp.userAgent = "FieldTick/test" }, sources.toList(), server.url("/terrarium").toString().trimEnd('/'))

    private fun tiffResponse(w: Int, h: Int, valueOf: (Int, Int) -> Float): MockResponse {
        val z = FloatArray(w * h) { valueOf(it % w, it / w) }
        return MockResponse().setHeader("Content-Type", "image/tiff").setBody(Buffer().write(Fixtures.tiff(w, h, z)))
    }

    @Test fun arcGisRequestIsOneBoxInDegreesAndTheAnswerBecomesAGrid() {
        val src = source("cz", DemProtocol.ARCGIS_EXPORT)
        handler = { req ->
            val size = req.requestUrl!!.queryParameter("size")!!.split(',').map { it.toInt() }
            tiffResponse(size[0], size[1]) { x, y -> 300f + x * 0.1f + y * 0.2f }
        }
        val out = fetcher(src).fetch(polygon) as FetchOutcome.Ok
        assertThat(requests).hasSize(1)
        val u = requests[0].requestUrl!!
        assertThat(u.encodedPath).endsWith("/svc/cz/exportImage")
        assertThat(u.queryParameter("format")).isEqualTo("tiff")
        assertThat(u.queryParameter("pixelType")).isEqualTo("F32")
        assertThat(u.queryParameter("bboxSR")).isEqualTo("4326")
        assertThat(u.queryParameter("imageSR")).isEqualTo("4326")
        assertThat(requests[0].getHeader("User-Agent")).isEqualTo("FieldTick/test")
        val bbox = u.queryParameter("bbox")!!.split(',').map { it.toDouble() }
        // The polygon plus 40 m on each side; nothing else is requested.
        assertThat(bbox[0]).isWithin(1e-4).of(14.4000 - 0.00056)
        assertThat(bbox[3]).isWithin(1e-4).of(50.00036 + 0.00036)
        assertThat(out.info.sourceId).isEqualTo("cz")
        assertThat(out.info.kind).isEqualTo(TerrainKind.NATIONAL)
        assertThat(out.grid.rows * out.grid.cols).isLessThan(2000 * 2000)
        assertThat(out.grid.at(0, 0)).isWithin(0.01f).of(300f)
    }

    @Test fun sizeIsCappedAndAreaLimitRespected() {
        val big = Bbox(50.0, 14.0, 50.4, 14.6) // about 44 x 44 km
        val (cols, rows, cell) = DemFetcher.gridSize(big, 0.5)
        assertThat(cols).isAtMost(DemGrid.MAX_CELLS_PER_SIDE)
        assertThat(rows).isAtMost(DemGrid.MAX_CELLS_PER_SIDE)
        assertThat(cell).isGreaterThan(20.0) // coarser than the native 0.5 m: reported, not hidden
        val small = DemFetcher.gridSize(Bbox(50.0, 14.0, 50.001, 14.0015), 2.0)
        assertThat(small.third).isWithin(0.5).of(2.0)
        // A service with a 6.5 km2 limit is skipped for a bigger area (a 4 x 4 km box here), without a request to it.
        val src = source("pl", DemProtocol.WCS2_TIFF, maxKm2 = 6.5)
        val wide = GeoPolygon(listOf(GeoPoint(50.0, 14.0), GeoPoint(50.0, 14.06), GeoPoint(50.036, 14.06), GeoPoint(50.036, 14.0)))
        val r = fetcher(src).fetch(wide)
        assertThat(requests.none { it.path!!.contains("/svc/pl") }).isTrue()
        assertThat(r).isInstanceOf(FetchOutcome.Failed::class.java)
    }

    @Test fun wmsBilAndWcsRequestsCarryTheirParameters() {
        val wms = source("fr", DemProtocol.WMS_BIL32, "LAYER.X")
        handler = { req ->
            val u = req.requestUrl!!
            val w = u.queryParameter("WIDTH")!!.toInt(); val h = u.queryParameter("HEIGHT")!!.toInt()
            val bb = java.nio.ByteBuffer.allocate(w * h * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            repeat(w * h) { bb.putFloat(175f) }
            MockResponse().setHeader("Content-Type", "image/x-bil;bits=32").setBody(Buffer().write(bb.array()))
        }
        val ok = fetcher(wms).fetch(polygon) as FetchOutcome.Ok
        val u = requests[0].requestUrl!!
        assertThat(u.queryParameter("LAYERS")).isEqualTo("LAYER.X")
        assertThat(u.queryParameter("FORMAT")).isEqualTo("image/x-bil;bits=32")
        assertThat(u.queryParameter("CRS")).isEqualTo("EPSG:4326")
        val box = u.queryParameter("BBOX")!!.split(',').map { it.toDouble() } // lat/lon order for EPSG:4326 in WMS 1.3.0
        assertThat(box[0]).isLessThan(50.0)
        assertThat(box[1]).isLessThan(14.4)
        assertThat(ok.grid.at(1, 1)).isEqualTo(175f)

        requests.clear()
        val wcs = source("pl", DemProtocol.WCS2_TIFF, "COV")
        handler = { req ->
            val u2 = req.requestUrl!!
            val scale = u2.queryParameter("SCALESIZE")!!
            val m = Regex("""Lat\((\d+)\),Long\((\d+)\)""").matchEntire(scale)!!
            tiffResponse(m.groupValues[2].toInt(), m.groupValues[1].toInt()) { _, _ -> 210f }
        }
        assertThat(fetcher(wcs).fetch(polygon)).isInstanceOf(FetchOutcome.Ok::class.java)
        val subsets = requests[0].requestUrl!!.queryParameterValues("SUBSET")
        assertThat(subsets).hasSize(2)
        assertThat(subsets[0]).startsWith("Lat(")
        assertThat(requests[0].requestUrl!!.queryParameter("COVERAGEID")).isEqualTo("COV")
    }

    @Test fun emptyOrErrorAnswerFallsToTheNextSourceThenToTerrarium() {
        val a = source("lidar", DemProtocol.ARCGIS_EXPORT)
        val b = source("dtm", DemProtocol.ARCGIS_EXPORT)
        handler = { req ->
            val p = req.path!!
            when {
                p.contains("/svc/lidar") -> tiffResponse(40, 30) { _, _ -> -9999f } // outside the coverage: all no-data
                p.contains("/svc/dtm") -> MockResponse().setHeader("Content-Type", "text/xml").setBody("<ServiceException/>")
                p.contains("/terrarium/") -> MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(Fixtures.png(256, 256, IntArray(256 * 256) { Fixtures.terrarium(321.0) })))
                else -> MockResponse().setResponseCode(404)
            }
        }
        val out = fetcher(a, b).fetch(polygon) as FetchOutcome.Ok
        assertThat(out.info.kind).isEqualTo(TerrainKind.COARSE)
        assertThat(out.info.sourceId).isEqualTo("aws-terrarium")
        assertThat(out.info.resolutionM).isEqualTo(30.0)
        assertThat(out.grid.sample(50.0001, 14.4004)).isWithin(0.05).of(321.0)
        val terrain = requests.filter { it.path!!.contains("/terrarium/") }
        assertThat(terrain.size).isAtMost(4) // a 100 m area is one or two tiles, never a bulk download
        assertThat(terrain[0].path).matches("/terrarium/13/\\d+/\\d+\\.png")
    }

    @Test fun sourcesOutsideTheirCoverageAreNotAskedAtAll() {
        val far = source("far", DemProtocol.ARCGIS_EXPORT, cover = Bbox(-10.0, -10.0, 10.0, 10.0))
        handler = { MockResponse().setResponseCode(404) }
        val r = fetcher(far).fetch(polygon)
        assertThat(requests.none { it.path!!.contains("/svc/far") }).isTrue()
        assertThat(r).isEqualTo(FetchOutcome.Failed(DemFailure.NO_DATA))
    }

    @Test fun serverDownReportsNoNetwork() {
        val src = source("cz", DemProtocol.ARCGIS_EXPORT)
        val f = fetcher(src)
        server.shutdown()
        assertThat(f.fetch(polygon)).isEqualTo(FetchOutcome.Failed(DemFailure.NO_NETWORK))
        server = MockWebServer() // so @After can shut down
    }

    // ---- cache and repository -----------------------------------------------------------------------------------------

    private fun grid(v: Float = 5f) = DemGrid(50.0, 14.0, 0.0001, 0.0002, 30, 40, FloatArray(30 * 40) { if (it == 7) Float.NaN else v + it * 0.01f })
    private val info = TerrainInfo("x", "Label ČÚZK", 2.0, TerrainKind.NATIONAL, "© credit")

    @Test fun cacheRoundTripsAtomicallyAndSurvivesCorruption() {
        val cache = DemCache(File(tmp.root, "terrain"))
        assertThat(cache.load("a")).isNull()
        cache.save("area/1", DemCache.Entry(grid(), info))
        val back = cache.load("area/1")!!
        assertThat(back.info).isEqualTo(info)
        assertThat(back.grid.rows).isEqualTo(30)
        assertThat(back.grid.z[7].isNaN()).isTrue()
        assertThat(back.grid.z[100]).isEqualTo(grid().z[100])
        assertThat(back.grid.west).isEqualTo(14.0)
        assertThat(File(tmp.root, "terrain").listFiles()!!.none { it.name.endsWith(".tmp") }).isTrue()
        // Replacing keeps one file.
        cache.save("area/1", DemCache.Entry(grid(9f), info))
        assertThat(File(tmp.root, "terrain").listFiles()).hasLength(1)
        assertThat(cache.load("area/1")!!.grid.z[0]).isEqualTo(9f)
        // A damaged file is a miss, and is removed.
        File(tmp.root, "terrain").listFiles()!![0].writeBytes(byteArrayOf(1, 2, 3))
        assertThat(cache.load("area/1")).isNull()
        assertThat(cache.has("area/1")).isFalse()
    }

    @Test fun trimRemovesTheOldestFirstAndDeleteRemovesOne() {
        val cache = DemCache(File(tmp.root, "t2"))
        for (i in 1..3) { cache.save("k$i", DemCache.Entry(grid(i.toFloat()), info)); File(tmp.root, "t2/k$i.dem").setLastModified(1000L * i) }
        val one = cache.totalBytes() / 3
        cache.trim(one * 2 + 10)
        assertThat(cache.has("k1")).isFalse()
        assertThat(cache.has("k2")).isTrue()
        assertThat(cache.has("k3")).isTrue()
        cache.delete("k2")
        assertThat(cache.has("k2")).isFalse()
        assertThat(DemCache.sanitize("../../etc/passwd")).doesNotContain("/")
    }

    @Test fun repositoryUsesCacheFirstThenFetchesOnRequestOnlyThenWalks() {
        val src = source("cz", DemProtocol.ARCGIS_EXPORT)
        var calls = 0
        handler = { req ->
            calls++
            val size = req.requestUrl!!.queryParameter("size")!!.split(',').map { it.toInt() }
            tiffResponse(size[0], size[1]) { _, _ -> 250f }
        }
        val repo = TerrainRepository(DemCache(File(tmp.root, "t3")), fetcher(src))
        // Offline and nothing known: the caller is told it needs the network, and no request is made.
        assertThat(repo.load("a1", polygon)).isEqualTo(DemLoad.NeedsNetwork)
        assertThat(calls).isEqualTo(0)
        // The user asks: fetch and cache.
        val first = repo.load("a1", polygon, fetchOnline = true) as DemLoad.Ok
        assertThat(first.fromCache).isFalse()
        assertThat(calls).isEqualTo(1)
        // In the field (no signal, even when the call asks for none): the cached copy, no request.
        val field = repo.load("a1", polygon) as DemLoad.Ok
        assertThat(field.fromCache).isTrue()
        assertThat(field.info.sourceId).isEqualTo("cz")
        assertThat(calls).isEqualTo(1)
        // An asked-for fetch with a cache present reuses it unless a refresh is requested.
        repo.load("a1", polygon, fetchOnline = true)
        assertThat(calls).isEqualTo(1)
        repo.load("a1", polygon, fetchOnline = true, refresh = true)
        assertThat(calls).isEqualTo(2)
        // A shape that grew beyond the cached box is not served from the cache.
        val bigger = GeoPolygon(polygon.outer.map { GeoPoint(it.lat + (if (it.lat > 50.0001) 0.01 else 0.0), it.lon) })
        assertThat((repo.load("a1", bigger) as? DemLoad.Ok)?.fromCache).isNotEqualTo(true)
    }

    @Test fun repositoryFallsBackToRecordedWalksWithoutNetwork() {
        val repo = TerrainRepository(DemCache(File(tmp.root, "t4")), null)
        val walk = (0 until 60).map { i -> ElevationSample(50.0 + 0.00036 * (i % 6) / 5, 14.4 + 0.0009 * (i / 6) / 9, 300.0 + i * 0.1) }
        val r = repo.load("w", polygon, walk) as DemLoad.Ok
        assertThat(r.info.kind).isEqualTo(TerrainKind.WALKS)
        assertThat(r.info.sourceId).isEqualTo("walks")
        assertThat(repo.hasCache("w")).isFalse()
        assertThat(repo.load("w", polygon, walk.take(3))).isEqualTo(DemLoad.NeedsNetwork)
    }
}
