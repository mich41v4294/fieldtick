package app.fieldtick.zhava.data

import app.fieldtick.community.data.*

import app.fieldtick.geo.WebMercator
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale
import kotlin.math.floor
import kotlin.random.Random

class ZhavaUrlsTest {
    // ---- API paths --------------------------------------------------------------------------

    @Test
    fun `api paths`() {
        assertThat(ZhavaUrls.pointsPath()).isEqualTo("/api/1.0/all/points?flag_temporary=1&flag_obsolete=0")
        assertThat(ZhavaUrls.stationsPath()).isEqualTo("/api/1.0/all/monitorings")
        assertThat(ZhavaUrls.stationHistoryPath(11)).isEqualTo("/api/1.0/all/monitoring?id=11")
        assertThat(ZhavaUrls.pointDetailPath(101)).isEqualTo("/api/1.0/all/detailpoint?id=101")
        assertThat(ZhavaUrls.routeDetailPath(555)).isEqualTo("/api/1.0/all/route/555?compact=1&max_points=2000")
        assertThat(ZhavaUrls.spectrumPath(77)).isEqualTo("/api/1.0/all/specters/77")
    }

    @Test
    fun `search query is trimmed and percent-encoded`() {
        assertThat(ZhavaUrls.searchPath("  Příbram halda ")).isEqualTo("/api/1.0/all/search?q=P%C5%99%C3%ADbram%20halda")
        assertThat(ZhavaUrls.searchPath("a&b=c")).isEqualTo("/api/1.0/all/search?q=a%26b%3Dc")
    }

    @Test
    fun `no credentials in any path`() {
        val paths = listOf(
            ZhavaUrls.pointsPath(), ZhavaUrls.stationsPath(), ZhavaUrls.stationHistoryPath(1), ZhavaUrls.pointDetailPath(1),
            ZhavaUrls.routeDetailPath(1), ZhavaUrls.spectrumPath(1), ZhavaUrls.searchPath("x"),
            ZhavaUrls.routesInBoundsPath(GeoBounds(49.0, 14.0, 50.0, 15.0)),
        )
        for (p in paths) {
            assertThat(p.lowercase()).doesNotContain("token")
            assertThat(p.lowercase()).doesNotContain("key=")
            assertThat(p.lowercase()).doesNotContain("api_key")
        }
    }

    @Test
    fun `boundsParam uses five decimals and is locale independent`() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("cs-CZ")) // decimal comma locale
            val b = GeoBounds(south = 49.5, west = 13.25, north = 50.123456789, east = 14.0)
            assertThat(ZhavaUrls.boundsParam(b)).isEqualTo("[49.50000,13.25000],[50.12346,14.00000]")
            assertThat(ZhavaUrls.routesInBoundsPath(b))
                .isEqualTo("/api/1.0/all/routes?bounds=%5B49.50000%2C13.25000%5D%2C%5B50.12346%2C14.00000%5D&routes_only=1&limit=30")
            assertThat(ZhavaUrls.routesInBoundsPath(b, limit = 5)).endsWith("&limit=5")
            assertThat(ZhavaUrls.mapAt(50.1, 14.4)).isEqualTo("https://mapa.zhavamista.cz/?lat=50.100000&lng=14.400000&zoom=15")
        } finally {
            Locale.setDefault(saved)
        }
    }

    // ---- quantisation -----------------------------------------------------------------------

    /** A box spanning the middle part of tile (x, y) at zoom z, offset by [dx]/[dy] tile fractions. */
    private fun boxInTile(z: Int, x: Int, y: Int, dx: Double = 0.0, dy: Double = 0.0) = GeoBounds(
        south = WebMercator.tileYToLat(y + 0.7 + dy, z),
        west = WebMercator.tileXToLon(x + 0.3 + dx, z),
        north = WebMercator.tileYToLat(y + 0.3 + dy, z),
        east = WebMercator.tileXToLon(x + 0.7 + dx, z),
    )

    @Test
    fun `small pans give the same key and snapped box`() {
        val viewZoom = 12.4
        val z = 11 // floor(viewZoom) - 1
        val x = floor(WebMercator.lonToTileX(14.0, z)).toInt()
        val y = floor(WebMercator.latToTileY(49.7, z)).toInt()
        val (s1, k1) = ZhavaUrls.quantize(boxInTile(z, x, y), viewZoom)
        val (s2, k2) = ZhavaUrls.quantize(boxInTile(z, x, y, dx = 0.1, dy = -0.08), viewZoom)
        val (s3, k3) = ZhavaUrls.quantize(boxInTile(z, x, y), 12.9) // same integer zoom
        assertThat(k1).isEqualTo("z$z/$x-${x + 1}/$y-${y + 1}")
        assertThat(k2).isEqualTo(k1)
        assertThat(k3).isEqualTo(k1)
        assertThat(s2).isEqualTo(s1)
        assertThat(s3).isEqualTo(s1)
        assertThat(s1).isEqualTo(WebMercator.tileBounds(z, x, y))
    }

    @Test
    fun `a different zoom or a large pan gives a different key`() {
        val z = 11
        val x = floor(WebMercator.lonToTileX(14.0, z)).toInt()
        val y = floor(WebMercator.latToTileY(49.7, z)).toInt()
        val k = ZhavaUrls.quantize(boxInTile(z, x, y), 12.4).second
        assertThat(ZhavaUrls.quantize(boxInTile(z, x, y), 13.4).second).isNotEqualTo(k)
        assertThat(ZhavaUrls.quantize(boxInTile(z, x, y, dx = 1.0), 12.4).second).isNotEqualTo(k)
    }

    @Test
    fun `snapped box always contains the input`() {
        val rnd = Random(42)
        repeat(500) {
            val zoom = 4 + rnd.nextDouble() * 14
            val lat = 47.5 + rnd.nextDouble() * 3.5
            val lon = 12.0 + rnd.nextDouble() * 10.0
            val hLat = 0.0005 + rnd.nextDouble() * 0.5
            val hLon = 0.0005 + rnd.nextDouble() * 0.8
            val b = GeoBounds(lat - hLat, lon - hLon, lat + hLat, lon + hLon)
            val (s, key) = ZhavaUrls.quantize(b, zoom)
            assertThat(s.isValid).isTrue()
            for (c in listOf(LatLon(b.south, b.west), LatLon(b.north, b.east), LatLon(b.south, b.east), LatLon(b.north, b.west))) {
                assertThat(s.south).isAtMost(c.lat + 1e-9)
                assertThat(s.north).isAtLeast(c.lat - 1e-9)
                assertThat(s.west).isAtMost(c.lon + 1e-9)
                assertThat(s.east).isAtLeast(c.lon - 1e-9)
            }
            assertThat(key).matches("z\\d+/\\d+-\\d+/\\d+-\\d+")
        }
    }

    @Test
    fun `quantisation zoom is clamped`() {
        val b = GeoBounds(49.0, 14.0, 49.1, 14.1)
        assertThat(ZhavaUrls.quantize(b, 1.0).second).startsWith("z2/")
        assertThat(ZhavaUrls.quantize(b, 22.0).second).startsWith("z14/")
    }

    @Test
    fun `whole world box stays within tile range`() {
        val (s, key) = ZhavaUrls.quantize(GeoBounds(-89.0, -180.0, 89.0, 180.0), 3.0)
        assertThat(key).isEqualTo("z2/0-4/0-4")
        assertThat(s.west).isEqualTo(-180.0)
        assertThat(s.east).isEqualTo(180.0)
    }

    // ---- media ------------------------------------------------------------------------------

    @Test
    fun `absolute resolves relative paths against the www host`() {
        assertThat(ZhavaUrls.absolute(null)).isNull()
        assertThat(ZhavaUrls.absolute("  ")).isNull()
        assertThat(ZhavaUrls.absolute("blob:https://x/1")).isNull()
        assertThat(ZhavaUrls.absolute("data:image/png;base64,AAA")).isNull()
        assertThat(ZhavaUrls.absolute("/data/documents/1/a.jpg")).isEqualTo("https://www.zhavamista.cz/data/documents/1/a.jpg")
        assertThat(ZhavaUrls.absolute("data/documents/1/a.jpg")).isEqualTo("https://www.zhavamista.cz/data/documents/1/a.jpg")
        assertThat(ZhavaUrls.absolute("https://cdn.example/a.jpg")).isEqualTo("https://cdn.example/a.jpg")
        assertThat(ZhavaUrls.absolute("http://www.zhavamista.cz/a.jpg")).isEqualTo("https://www.zhavamista.cz/a.jpg")
        assertThat(ZhavaUrls.absolute("//www.zhavamista.cz/a.jpg")).isEqualTo("https://www.zhavamista.cz/a.jpg")
    }

    @Test
    fun `resized rewrites documents and cache sizes`() {
        val orig = "https://www.zhavamista.cz/data/documents/1/2/3_a.jpg"
        assertThat(ZhavaUrls.resized(orig, 160, 120)).isEqualTo("https://www.zhavamista.cz/data/cache/r/w160-h120/1/2/3_a.jpg")
        val cached = "https://www.zhavamista.cz/data/cache/r/w320-h180/1/2/3_a.jpg"
        assertThat(ZhavaUrls.resized(cached, 600, 400)).isEqualTo("https://www.zhavamista.cz/data/cache/r/w600-h400/1/2/3_a.jpg")
        assertThat(ZhavaUrls.resized("https://cdn.example/a.jpg", 600, 400)).isEqualTo("https://cdn.example/a.jpg")
    }

    // ---- deep links -------------------------------------------------------------------------

    @Test
    fun `deep links to the original web map`() {
        assertThat(ZhavaUrls.pointPage(101)).isEqualTo("https://mapa.zhavamista.cz/point/101")
        assertThat(ZhavaUrls.routePage(555)).isEqualTo("https://mapa.zhavamista.cz/route/555")
        assertThat(ZhavaUrls.stationPage(11)).isEqualTo("https://mapa.zhavamista.cz/monitor/11")
        assertThat(ZhavaUrls.spectrumPage(77)).isEqualTo("https://mapa.zhavamista.cz/specter/77")
        assertThat(ZhavaUrls.mapAt(50.1, 14.4, 12)).isEqualTo("https://mapa.zhavamista.cz/?lat=50.100000&lng=14.400000&zoom=12")
        assertThat(ZhavaUrls.pageFor(RecordKind.POINT, 1)).isEqualTo(ZhavaUrls.pointPage(1))
        assertThat(ZhavaUrls.pageFor(RecordKind.ROUTE, 1)).isEqualTo(ZhavaUrls.routePage(1))
        assertThat(ZhavaUrls.pageFor(RecordKind.STATION, 1)).isEqualTo(ZhavaUrls.stationPage(1))
        assertThat(ZhavaUrls.pageFor(RecordKind.SPECTRUM, 1)).isEqualTo(ZhavaUrls.spectrumPage(1))
        assertThat(ZhavaUrls.pageFor(RecordKind.AREA, 3)).isEqualTo("https://mapa.zhavamista.cz/area/3")
        assertThat(ZhavaUrls.pageFor(RecordKind.ITEM, 4)).isEqualTo("https://mapa.zhavamista.cz/item/4")
    }

    // ---- image host allow-list --------------------------------------------------------------

    @Test
    fun `image loader only fetches https from zhavamista hosts`() {
        val ok = { u: String -> CachingImageLoader.allowed(u, app.fieldtick.zhava.ZhavaSourceInfo.INFO.photoHosts) }
        assertThat(ok("https://www.zhavamista.cz/data/documents/1.jpg")).isTrue()
        assertThat(ok("https://zhavamista.cz/data/documents/1.jpg")).isTrue()
        assertThat(ok("https://mapa.zhavamista.cz/a.png")).isTrue()
        assertThat(ok("http://www.zhavamista.cz/data/documents/1.jpg")).isFalse()
        assertThat(ok("https://zhavamista.cz.evil.example/a.jpg")).isFalse()
        assertThat(ok("https://evilzhavamista.cz/a.jpg")).isFalse()
        assertThat(ok("https://zhavamista.cz@evil.example/a.jpg")).isFalse()
        assertThat(ok("not a url")).isFalse()
        assertThat(ok("")).isFalse()
    }
}
