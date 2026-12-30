package app.fieldtick.map

import app.fieldtick.geo.WebMercator
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * The LIDAR border mask: simplified national polygons that stop rectangular coverage boxes from
 * painting provider no-data tiles over neighbouring countries. Data and geometry live in
 * [CountryBorders]; these tests pin the masking behaviour the map relies on.
 */
class CountryBordersTest {
    private fun rings(provider: LidarProvider): List<DoubleArray> =
        requireNotNull(CountryBorders.rings(provider.id)) { "no border mask for ${provider.id}" }

    private fun tileOf(lat: Double, lon: Double, z: Int): GeoBounds {
        val x = WebMercator.lonToTileX(lon, z).toInt()
        val y = WebMercator.latToTileY(lat, z).toInt()
        return WebMercator.tileBounds(z, x, y)
    }

    @Test
    fun `every LIDAR provider has a border mask intersecting its coverage box`() {
        for (provider in LidarSources.ALL) {
            val rs = rings(provider)
            assertThat(rs).isNotEmpty()
            assertThat(CountryBorders.intersects(rs, provider.coverage)).isTrue()
            assertThat(provider.insideBorders(provider.coverage)).isTrue()
        }
    }

    @Test
    fun `classify separates outside partial and inside tiles`() {
        val at = rings(LidarProvider.AT)
        assertThat(CountryBorders.classify(at, tileOf(48.137, 11.575, 10))).isEqualTo(CountryBorders.OUTSIDE) // Munich
        assertThat(CountryBorders.classify(at, tileOf(47.07, 15.43, 14))).isEqualTo(CountryBorders.INSIDE) // Graz
        assertThat(CountryBorders.classify(at, WebMercator.tileBounds(8, 138, 90))).isEqualTo(CountryBorders.PARTIAL) // Villach/SI border
    }

    @Test
    fun `binary asset decodes with the expected regions`() {
        val ids = LidarSources.ALL.map { it.id }
        for (id in ids) assertThat(CountryBorders.rings(id)).isNotNull()
        assertThat(CountryBorders.rings("nope")).isNull()
    }

    @Test
    fun `every LIDAR provider has closed rings with a real border`() {
        assertThat(CountryBorders.hasAllLidarProviders()).isTrue()
        assertThat(CountryBorders.rings("SI")).isNotNull() // lookup is case-insensitive
        assertThat(CountryBorders.rings("nope")).isNull()
        for (provider in LidarSources.ALL) {
            val rs = rings(provider)
            assertThat(rs).isNotEmpty()
            assertThat(rs.sumOf { it.size }).isAtLeast(60) // a real border, not a stub
            for (ring in rs) {
                assertThat(ring.size % 2).isEqualTo(0)
                assertThat(ring.size).isAtLeast(8)
                // Closed ring: first point repeated at the end.
                assertThat(ring[0]).isEqualTo(ring[ring.size - 2])
                assertThat(ring[1]).isEqualTo(ring[ring.size - 1])
            }
        }
    }

    @Test
    fun `capitals and inland points are inside their own country`() {
        val inside = mapOf(
            LidarProvider.CZ to listOf(50.08 to 14.43, 49.19 to 16.61, 49.59 to 17.25), // Prague, Brno, Olomouc
            LidarProvider.SK to listOf(48.58 to 19.13, 48.72 to 21.26, 49.22 to 18.74), // Zvolen, Košice, Žilina
            LidarProvider.PL to listOf(52.23 to 21.01, 54.35 to 18.65, 50.06 to 19.94), // Warsaw, Gdańsk, Kraków
            LidarProvider.DE to listOf(52.52 to 13.40, 48.13 to 11.57, 53.55 to 9.99), // Berlin, München, Hamburg
            LidarProvider.AT to listOf(48.21 to 16.37, 47.26 to 11.40, 47.07 to 15.43), // Vienna, Innsbruck, Graz
            LidarProvider.HU to listOf(47.50 to 19.04, 47.53 to 21.63, 46.25 to 20.14), // Budapest, Debrecen, Szeged
            // Ljubljana, Maribor, Novo mesto, Murska Sobota
            LidarProvider.SI to listOf(46.05 to 14.51, 46.55 to 15.65, 45.80 to 15.16, 46.66 to 16.16),
        )
        for ((provider, points) in inside) {
            for ((lat, lon) in points) {
                assertWithMessage("$provider should contain ($lat,$lon)")
                    .that(CountryBorders.contains(rings(provider), lon, lat)).isTrue()
            }
        }
    }

    @Test
    fun `foreign points inside a coverage box are outside the border`() {
        // The bbox-spill cases that produced the reported black/gray rectangles: each point is
        // inside the rectangular box (so bbox pruning does not apply) but outside the country.
        val spill = listOf(
            Triple(LidarProvider.AT, 48.13 to 11.57, "München (DE)"),
            Triple(LidarProvider.AT, 46.49 to 11.35, "Bolzano (IT)"),
            Triple(LidarProvider.AT, 46.50 to 8.90, "AT box SW corner (CH/IT)"),
            Triple(LidarProvider.SI, 46.61 to 13.85, "Villach (AT)"),
            Triple(LidarProvider.SI, 45.65 to 13.77, "Trieste (IT)"),
            Triple(LidarProvider.SI, 45.45 to 13.45, "Carso (IT)"),
            Triple(LidarProvider.SI, 45.50 to 16.60, "SI box SE corner (HU/HR)"),
            Triple(LidarProvider.CZ, 48.35 to 18.85, "CZ box SE corner (SK)"),
            Triple(LidarProvider.SK, 47.65 to 22.60, "SK box SE corner (HU/UA)"),
            Triple(LidarProvider.HU, 48.14 to 17.11, "Bratislava (SK)"),
            Triple(LidarProvider.HU, 45.75 to 22.85, "HU box SE corner (RO)"),
            Triple(LidarProvider.PL, 48.95 to 24.70, "PL box SE corner (UA)"),
            Triple(LidarProvider.DE, 47.37 to 8.54, "Zürich (CH)"),
            Triple(LidarProvider.DE, 45.30 to 20.40, "DE box SE corner (RS)"),
        )
        for ((provider, point, label) in spill) {
            val (lat, lon) = point
            val box = GeoBounds(provider.coverage.south, provider.coverage.west, provider.coverage.north, provider.coverage.east)
            assertWithMessage("$label should be inside the $provider coverage box")
                .that(box.contains(LatLon(lat, lon))).isTrue()
            assertWithMessage("$label must be outside the $provider border")
                .that(CountryBorders.contains(rings(provider), lon, lat)).isFalse()
        }
    }

    @Test
    fun `points beyond the box are excluded by the polygon too`() {
        // Sanity: clearly foreign cities are outside even though the boxes do not reach them.
        assertThat(CountryBorders.contains(rings(LidarProvider.AT), 8.54, 47.37)).isFalse() // Zürich
        assertThat(CountryBorders.contains(rings(LidarProvider.SK), 16.37, 48.21)).isFalse() // Vienna
        assertThat(CountryBorders.contains(rings(LidarProvider.PL), 13.40, 52.52)).isFalse() // Berlin
        assertThat(CountryBorders.contains(rings(LidarProvider.CZ), 16.37, 48.21)).isFalse() // Vienna
    }

    @Test
    fun `tile bounds of a capital intersect their own country`() {
        val capitals = listOf(
            LidarProvider.CZ to (50.08 to 14.43),
            LidarProvider.SK to (48.58 to 19.13),
            LidarProvider.PL to (52.23 to 21.01),
            LidarProvider.DE to (52.52 to 13.40),
            LidarProvider.AT to (48.21 to 16.37),
            LidarProvider.HU to (47.50 to 19.04),
            LidarProvider.SI to (46.05 to 14.51),
        )
        for ((provider, point) in capitals) {
            val (lat, lon) = point
            assertWithMessage("$provider capital tile must survive the border mask")
                .that(provider.insideBorders(tileOf(lat, lon, 10))).isTrue()
            assertWithMessage("$provider z14 capital tile must intersect its border")
                .that(CountryBorders.intersects(rings(provider), tileOf(lat, lon, 14))).isTrue()
        }
    }

    @Test
    fun `tiles outside the country but inside the box are masked`() {
        // München z10 (47.99–48.23N, 11.25–11.60E): inside the AT box, ~60 km north of the border.
        val munich = tileOf(48.137, 11.575, 10)
        assertThat(munich.intersects(LidarProvider.AT.coverage)).isTrue()
        assertThat(CountryBorders.intersects(rings(LidarProvider.AT), munich)).isFalse()
        // North of Slovenia inside its box: z10/553/360 spans 46.80–47.04N, 14.41–14.77E.
        val northOfSi = WebMercator.tileBounds(10, 553, 360)
        assertThat(northOfSi.intersects(LidarProvider.SI.coverage)).isTrue()
        assertThat(CountryBorders.intersects(rings(LidarProvider.SI), northOfSi)).isFalse()
        val westOfSi = WebMercator.tileBounds(10, 550, 360)
        assertThat(CountryBorders.intersects(rings(LidarProvider.SI), westOfSi)).isFalse()
        // South-west of Hungary inside its box: z8/139/91 spans 45.09–46.07N, 15.47–16.88E.
        val swOfHu = WebMercator.tileBounds(8, 139, 91)
        assertThat(swOfHu.intersects(LidarProvider.HU.coverage)).isTrue()
        assertThat(CountryBorders.intersects(rings(LidarProvider.HU), swOfHu)).isFalse()
    }

    @Test
    fun `border tiles that contain country territory are kept`() {
        // z8/138/90 (Villach area) is mostly Austrian but its southern half is Slovenian territory.
        val villachArea = WebMercator.tileBounds(8, 138, 90)
        assertThat(CountryBorders.intersects(rings(LidarProvider.SI), villachArea)).isTrue()
        assertThat(LidarProvider.SI.insideBorders(villachArea)).isTrue()
        // A small box fully inside a country always intersects.
        val insideCz = GeoBounds(50.0, 14.4, 50.1, 14.5)
        assertThat(LidarProvider.CZ.insideBorders(insideCz)).isTrue()
        // A box far away never does.
        assertThat(LidarProvider.CZ.insideBorders(GeoBounds(40.0, 0.0, 40.1, 0.1))).isFalse()
    }

    // --- Accuracy of the OpenStreetMap-derived asset (tools/borders/build_borders.py) ---

    /** Distance in metres from a point to the boundary of a polygon (all rings), local equirectangular frame. */
    private fun distanceToBoundaryM(rings: List<DoubleArray>, lon: Double, lat: Double): Double {
        val kx = 111_320.0 * Math.cos(Math.toRadians(lat))
        val ky = 111_320.0
        var best = Double.MAX_VALUE
        for (ring in rings) {
            var i = 0
            while (i < ring.size - 2) {
                val ax = (ring[i] - lon) * kx; val ay = (ring[i + 1] - lat) * ky
                val bx = (ring[i + 2] - lon) * kx; val by = (ring[i + 3] - lat) * ky
                val dx = bx - ax; val dy = by - ay
                val l2 = dx * dx + dy * dy
                val t = if (l2 == 0.0) 0.0 else ((-ax * dx - ay * dy) / l2).coerceIn(0.0, 1.0)
                val d = Math.hypot(ax + t * dx, ay + t * dy)
                if (d < best) best = d
                i += 2
            }
        }
        return best
    }

    @Test
    fun `tripoints lie on the borders of all three countries within 15 m`() {
        // Tripoints taken from the OSM snapshot itself: DE/CZ/AT near Haidmuehle, DE/CZ/PL near Zittau,
        // CZ/AT/SK on the Morava, CZ/PL/SK near Cadca.
        val tripoints = listOf(
            Triple(listOf(LidarProvider.DE, LidarProvider.CZ, LidarProvider.AT), 13.839552, 48.771618),
            Triple(listOf(LidarProvider.DE, LidarProvider.CZ, LidarProvider.PL), 14.823356, 50.870575),
            Triple(listOf(LidarProvider.CZ, LidarProvider.AT, LidarProvider.SK), 16.940195, 48.616541),
            Triple(listOf(LidarProvider.CZ, LidarProvider.PL, LidarProvider.SK), 18.850907, 49.517149),
        )
        for ((providers, lon, lat) in tripoints) for (p in providers) {
            assertWithMessage("$p border passes the tripoint $lat,$lon")
                .that(distanceToBoundaryM(rings(p), lon, lat)).isAtMost(15.0)
        }
    }

    /** Exactly one of the two masks contains every sampled point of a land box covered by the pair. */
    private fun assertSeam(a: LidarProvider, b: LidarProvider, south: Double, west: Double, north: Double, east: Double) {
        val ra = rings(a)
        val rb = rings(b)
        val rnd = java.util.Random(7)
        repeat(4000) {
            val lat = south + rnd.nextDouble() * (north - south)
            val lon = west + rnd.nextDouble() * (east - west)
            assertWithMessage("$a/$b seam at $lat,$lon: exactly one mask must contain the point")
                .that(CountryBorders.contains(ra, lon, lat) != CountryBorders.contains(rb, lon, lat)).isTrue()
        }
    }

    @Test
    fun `neighbouring masks meet along the shared border without gap or overlap`() {
        assertSeam(LidarProvider.CZ, LidarProvider.DE, 49.4, 12.5, 50.6, 14.2)
        assertSeam(LidarProvider.CZ, LidarProvider.AT, 48.72, 14.2, 48.95, 16.0)
        assertSeam(LidarProvider.CZ, LidarProvider.SK, 48.8, 17.4, 49.3, 18.0)
        assertSeam(LidarProvider.CZ, LidarProvider.PL, 50.0, 16.4, 50.5, 17.0)
    }

    @Test
    fun `shared border vertices are identical in both masks`() {
        fun vertices(p: LidarProvider) = rings(p).flatMap { r -> (0 until r.size step 2).map { r[it] to r[it + 1] } }.toSet()
        val shared = vertices(LidarProvider.CZ).intersect(vertices(LidarProvider.DE))
        assertThat(shared.size).isAtLeast(1000)
    }

    @Test
    fun `border asset stays within the size budget`() {
        val bytes = CountryBorders::class.java.getResourceAsStream("/fieldtick/borders.bin")!!.use { it.readBytes() }
        assertThat(bytes.size).isLessThan(800_000)
        assertThat(String(bytes, 0, 4, Charsets.US_ASCII)).isEqualTo("FTB1")
    }
}
