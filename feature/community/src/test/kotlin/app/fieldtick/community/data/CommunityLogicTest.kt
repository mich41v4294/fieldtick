package app.fieldtick.community.data

import app.fieldtick.map.GeoMath
import app.fieldtick.map.LatLon
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Test

class CommunityLogicTest {
    private val now = java.time.Instant.parse("2026-12-23T12:00:00Z").toEpochMilli()
    private val day = CommunityFilters.DAY

    private fun pt(
        id: Long,
        microSvH: Double? = 0.2,
        lat: Double = 50.0,
        lon: Double = 14.0,
        photo: Boolean = false,
        createdMs: Long? = null,
        device: String? = null,
        title: String? = "P$id",
    ) = CommunityPoint(
        id = id, lat = lat, lon = lon,
        reading = if (microSvH == null) Reading(42.0, "cps", null) else Reading(microSvH, "µSv/h", microSvH),
        title = title,
        imageUrl = if (photo) "https://www.zhavamista.cz/data/documents/$id.jpg" else null,
        thumbUrl = null, createdMs = createdMs, device = device, temporary = false, obsolete = false,
    )

    private fun route(id: Long, min: Double?, max: Double?, createdMs: Long? = null, device: String? = null) =
        CommunityRoute(id, "R$id", min, max, 10, device, createdMs, "geiger_fan")

    private fun List<CommunityPoint>.matching(f: CommunityFilter) = filter { CommunityFilters.matches(it, f, now) }.map { it.id }

    // ---- filters ----------------------------------------------------------------------------

    @Test
    fun `default filter shows everything and counts nothing`() {
        val pts = listOf(pt(1), pt(2, null), pt(3, 50.0, photo = true))
        assertThat(pts.matching(CommunityFilter())).containsExactly(1L, 2L, 3L)
        assertThat(CommunityFilter().activeCount).isEqualTo(0)
        assertThat(CommunityFilter().doseActive).isFalse()
    }

    @Test
    fun `hidden points match nothing`() {
        assertThat(listOf(pt(1)).matching(CommunityFilter(showPoints = false))).isEmpty()
    }

    @Test
    fun `only photos`() {
        val pts = listOf(pt(1), pt(2, photo = true))
        assertThat(pts.matching(CommunityFilter(onlyPhotos = true))).containsExactly(2L)
        assertThat(CommunityFilter(onlyPhotos = true).activeCount).isEqualTo(1)
    }

    @Test
    fun `dose range filter, unconvertible units excluded while active`() {
        val pts = listOf(pt(1, 0.1), pt(2, 0.5), pt(3, 1.0), pt(4, 20.0), pt(5, null))
        assertThat(pts.matching(CommunityFilter(minMicroSvH = 0.5))).containsExactly(2L, 3L, 4L)
        assertThat(pts.matching(CommunityFilter(maxMicroSvH = 1.0))).containsExactly(1L, 2L, 3L)
        assertThat(pts.matching(CommunityFilter(minMicroSvH = 0.4, maxMicroSvH = 2.0))).containsExactly(2L, 3L)
        // Slider ends are unbounded: very high values are kept at max = DOSE_SLIDER_MAX.
        assertThat(listOf(pt(9, 500.0)).matching(CommunityFilter(minMicroSvH = 1.0))).containsExactly(9L)
        assertThat(CommunityFilter(minMicroSvH = 0.5, maxMicroSvH = 2.0).activeCount).isEqualTo(1)
    }

    @Test
    fun `date preset drops old items but keeps undated ones`() {
        val pts = listOf(
            pt(1, createdMs = now - 10 * day),
            pt(2, createdMs = now - 40 * day),
            pt(3, createdMs = now - 400 * day),
            pt(4, createdMs = null),
        )
        assertThat(pts.matching(CommunityFilter(date = DatePreset.MONTH))).containsExactly(1L, 4L)
        assertThat(pts.matching(CommunityFilter(date = DatePreset.YEAR))).containsExactly(1L, 2L, 4L)
        assertThat(pts.matching(CommunityFilter(date = DatePreset.ALL))).containsExactly(1L, 2L, 3L, 4L)
    }

    @Test
    fun `device filter by family`() {
        val pts = listOf(pt(1, device = "RadiaCode-110"), pt(2, device = "Radiacode 103G"), pt(3, device = "Raysid"), pt(4, device = null))
        assertThat(pts.matching(CommunityFilter(device = "RadiaCode"))).containsExactly(1L, 2L)
        assertThat(pts.matching(CommunityFilter(device = "Raysid"))).containsExactly(3L)
    }

    @Test
    fun `device families`() {
        assertThat(deviceFamily("RadiaCode-110")).isEqualTo("RadiaCode")
        assertThat(deviceFamily(" radiacode 102 ")).isEqualTo("RadiaCode")
        assertThat(deviceFamily("RC-103")).isEqualTo("RadiaCode")
        assertThat(deviceFamily("Raysid")).isEqualTo("Raysid")
        assertThat(deviceFamily("GammaOko 2")).isEqualTo("Gamaoko")
        assertThat(deviceFamily("Ecotest Terra-P")).isEqualTo("Ecotest")
        assertThat(deviceFamily("GMC-320+")).isEqualTo("GQ GMC")
        assertThat(deviceFamily("AtomFast")).isEqualTo("AtomFast/AtomSpectra")
        assertThat(deviceFamily("Polimaster PM1703")).isEqualTo("Polimaster")
        // Gamma-Scout (a German Geiger counter) is not a Gamaoko.
        assertThat(deviceFamily("Gamma-Scout Online")).isNotEqualTo("Gamaoko")
    }

    @Test
    fun `route filter uses min-max overlap`() {
        fun ok(r: CommunityRoute, f: CommunityFilter) = CommunityFilters.matchesRoute(r, f, now)
        val f = CommunityFilter(minMicroSvH = 0.5, maxMicroSvH = 2.0)
        assertThat(ok(route(1, 0.1, 0.3), f)).isFalse() // entirely below
        assertThat(ok(route(2, 0.1, 0.8), f)).isTrue() // overlaps
        assertThat(ok(route(3, 3.0, 9.0), f)).isFalse() // entirely above
        assertThat(ok(route(4, null, null), f)).isTrue() // unknown range kept
        assertThat(ok(route(5, 0.1, 0.2), CommunityFilter(showRoutes = false))).isFalse()
        assertThat(ok(route(6, 0.1, 0.2, createdMs = now - 40 * day), CommunityFilter(date = DatePreset.MONTH))).isFalse()
        assertThat(ok(route(7, 0.1, 0.2, createdMs = null), CommunityFilter(date = DatePreset.MONTH))).isTrue()
        assertThat(ok(route(8, 0.1, 0.2, device = "Raysid"), CommunityFilter(device = "RadiaCode"))).isFalse()
    }

    @Test
    fun `only active hides points a source marks as not operating`() {
        val points = listOf(pt(1), pt(2).copy(obsolete = true))
        assertThat(points.matching(CommunityFilter())).containsExactly(1L, 2L)
        assertThat(points.matching(CommunityFilter(onlyActive = true))).containsExactly(1L)
        assertThat(CommunityFilter(onlyActive = true).activeCount).isEqualTo(1)
        assertThat(FilterCapabilities.of(points).hasInactive).isTrue()
        assertThat(FilterCapabilities.of(listOf(pt(1))).hasInactive).isFalse()
    }

    @Test
    fun `filter capabilities`() {
        val caps = FilterCapabilities.of(
            listOf(pt(1, device = "RadiaCode-110"), pt(2, device = "RadiaCode-103"), pt(3, device = "Raysid", photo = true), pt(4, createdMs = now)),
        )
        assertThat(caps.hasDates).isTrue()
        assertThat(caps.hasPhotos).isTrue()
        assertThat(caps.devices).containsExactly("RadiaCode", "Raysid").inOrder()
        assertThat(FilterCapabilities.of(listOf(pt(1)))).isEqualTo(FilterCapabilities(false, emptyList(), false))
    }

    // ---- dose slider ------------------------------------------------------------------------

    @Test
    fun `slider ends map exactly to the unbounded ends`() {
        assertThat(CommunityFilters.sliderToDose(0f)).isEqualTo(CommunityFilter.DOSE_SLIDER_MIN)
        assertThat(CommunityFilters.sliderToDose(1f)).isEqualTo(CommunityFilter.DOSE_SLIDER_MAX)
        assertThat(CommunityFilters.sliderToDose(-1f)).isEqualTo(CommunityFilter.DOSE_SLIDER_MIN)
        assertThat(CommunityFilters.sliderToDose(2f)).isEqualTo(CommunityFilter.DOSE_SLIDER_MAX)
        val f = CommunityFilter(minMicroSvH = CommunityFilters.sliderToDose(0f), maxMicroSvH = CommunityFilters.sliderToDose(1f))
        assertThat(f.doseActive).isFalse()
        assertThat(CommunityFilters.doseToSlider(CommunityFilter.DOSE_SLIDER_MIN)).isEqualTo(0f)
        assertThat(CommunityFilters.doseToSlider(CommunityFilter.DOSE_SLIDER_MAX)).isEqualTo(1f)
    }

    @Test
    fun `slider is logarithmic`() {
        // 0.01 … 100 spans 4 decades: the middle is 1 µSv/h, quarters are 0.1 and 10.
        assertThat(CommunityFilters.sliderToDose(0.5f)).isWithin(1e-9).of(1.0)
        assertThat(CommunityFilters.sliderToDose(0.25f)).isWithin(1e-9).of(0.1)
        assertThat(CommunityFilters.sliderToDose(0.75f)).isWithin(1e-9).of(10.0)
        assertThat(CommunityFilters.doseToSlider(1.0)).isWithin(1e-6f).of(0.5f)
        assertThat(CommunityFilters.doseToSlider(1e-6)).isEqualTo(0f)
        assertThat(CommunityFilters.doseToSlider(1e6)).isEqualTo(1f)
    }

    @Test
    fun `slider round trip`() {
        for (i in 0..100) {
            val pos = i / 100f
            val dose = CommunityFilters.sliderToDose(pos)
            assertThat(CommunityFilters.doseToSlider(dose)).isWithin(0.01f).of(pos)
        }
        for (v in listOf(0.01, 0.03, 0.1, 0.3, 0.5, 1.0, 3.0, 10.0, 30.0, 100.0)) {
            assertThat(CommunityFilters.sliderToDose(CommunityFilters.doseToSlider(v))).isWithin(v * 1e-9).of(v)
        }
    }

    @Test
    fun `slider positions are monotonic`() {
        var last = 0.0
        for (i in 0..1000) {
            val d = CommunityFilters.sliderToDose(i / 1000f)
            assertThat(d).isAtLeast(last)
            last = d
        }
    }

    @Test
    fun `roundNice keeps two significant digits`() {
        assertThat(CommunityFilters.roundNice(0.0123)).isWithin(1e-12).of(0.012)
        assertThat(CommunityFilters.roundNice(3.456)).isWithin(1e-12).of(3.5)
        assertThat(CommunityFilters.roundNice(456.0)).isWithin(1e-9).of(460.0)
        assertThat(CommunityFilters.roundNice(0.0)).isEqualTo(0.0)
        assertThat(CommunityFilters.roundNice(-1.0)).isEqualTo(-1.0)
    }

    // ---- near me ----------------------------------------------------------------------------

    private val home = LatLon(50.0, 14.0)
    private fun north(m: Double) = home.lat + m / GeoMath.METERS_PER_DEG_LAT
    private fun east(m: Double) = home.lon + m / GeoMath.metersPerDegLon(home.lat)

    private fun station(id: Long, lat: Double, lon: Double) =
        CommunityStation(id, "S$id", "Station $id", lat, lon, "x", null, null, null, Reading(0.1, "µSv/h", 0.1), null)

    @Test
    fun `near me sorts by distance with bearings and mixes stations`() {
        val pts = listOf(
            pt(1, lat = north(100.0), lon = home.lon, photo = true),
            pt(2, lat = home.lat, lon = east(1_000.0)),
            pt(3, lat = north(60_000.0), lon = home.lon), // beyond 50 km
        )
        val st = listOf(station(9, north(-500.0), home.lon))
        val r = NearMe.nearest(home, pts, st)
        assertThat(r.map { it.kind to it.id }).containsExactly(
            RecordKind.POINT to 1L,
            RecordKind.STATION to 9L,
            RecordKind.POINT to 2L,
        ).inOrder()
        assertThat(r[0].distanceM).isWithin(2.0).of(100.0)
        assertThat(r[0].hasPhoto).isTrue()
        assertThat(r[1].distanceM).isWithin(5.0).of(500.0)
        assertThat(r[2].distanceM).isWithin(10.0).of(1_000.0)
        assertThat(r[0].bearingDeg).isWithin(0.5).of(0.0)
        assertThat(r[1].bearingDeg).isWithin(0.5).of(180.0)
        assertThat(r[2].bearingDeg).isWithin(0.5).of(90.0)
        assertThat(r[1].title).isEqualTo("Station 9")
    }

    @Test
    fun `near me limit and max distance`() {
        val pts = (1..40).map { pt(it.toLong(), lat = north(it * 100.0), lon = home.lon) }
        val limited = NearMe.nearest(home, pts, emptyList(), limit = 5)
        assertThat(limited.map { it.id }).containsExactly(1L, 2L, 3L, 4L, 5L).inOrder()
        val near = NearMe.nearest(home, pts, emptyList(), maxDistanceM = 450.0)
        assertThat(near.map { it.id }).containsExactly(1L, 2L, 3L, 4L).inOrder()
        assertThat(NearMe.nearest(home, pts, emptyList()).size).isEqualTo(25) // default limit
    }

    @Test
    fun `near me from an invalid position is empty`() {
        assertThat(NearMe.nearest(LatLon(Double.NaN, 14.0), listOf(pt(1)), emptyList())).isEmpty()
        assertThat(NearMe.nearest(LatLon(95.0, 14.0), listOf(pt(1)), emptyList())).isEmpty()
    }

    // ---- compare finds ----------------------------------------------------------------------

    @Test
    fun `own finds near a community point`() {
        val finds = listOf(
            OwnFind("far", north(2_500.0), home.lon, "Far", 1.0),
            OwnFind("mid", north(1_500.0), home.lon, "Mid", 0.5),
            OwnFind("near", north(100.0), home.lon, "Near", null),
        )
        val r = CompareFinds.near(home.lat, home.lon, finds)
        assertThat(r.map { it.find.id }).containsExactly("near", "mid").inOrder()
        assertThat(r[0].distanceM).isWithin(2.0).of(100.0)
        assertThat(CompareFinds.near(home.lat, home.lon, finds, limit = 1).map { it.find.id }).containsExactly("near")
        assertThat(CompareFinds.near(home.lat, home.lon, finds, radiusM = 3_000.0)).hasSize(3)
        assertThat(CompareFinds.near(home.lat, home.lon, emptyList())).isEmpty()
    }

    // ---- colours ----------------------------------------------------------------------------

    @Test
    fun `colour stops are strictly increasing with valid hex colours`() {
        val c = CommunityColors()
        for (stops in listOf(c.stops(), c.stops(0.05, 50.0, 6), c.stops(0.1, 0.2, 30), c.stops(0.03, 300.0, 2))) {
            assertThat(stops.size).isAtLeast(2)
            for (i in 1 until stops.size) assertThat(stops[i].first).isGreaterThan(stops[i - 1].first)
            for ((_, hex) in stops) assertThat(hex).matches("#[0-9A-F]{6}")
        }
        val s = c.stops()
        assertThat(s.first().first).isWithin(1e-12).of(0.03)
        assertThat(s.last().first).isWithin(1e-9).of(300.0)
    }

    @Test
    fun `unknown dose colour is neutral grey`() {
        val c = CommunityColors()
        assertThat(c.argb(null)).isEqualTo(CommunityColors.UNKNOWN_ARGB)
        assertThat(c.argb(Double.NaN)).isEqualTo(CommunityColors.UNKNOWN_ARGB)
        assertThat(c.hex(null)).isEqualTo("#8A8F98")
        assertThat(c.hex(0.1)).isNotEqualTo(c.hex(10.0))
    }

    // ---- GeoJSON ----------------------------------------------------------------------------

    private fun features(geojson: String): JsonArray {
        val root = Json.parseToJsonElement(geojson).jsonObject
        assertThat(root["type"]!!.jsonPrimitive.content).isEqualTo("FeatureCollection")
        return root["features"]!!.jsonArray
    }

    private fun JsonObject.props() = this["properties"]!!.jsonObject
    private fun JsonObject.coords() = this["geometry"]!!.jsonObject["coordinates"]!!.jsonArray

    @Test
    fun `points GeoJSON carries id, value, colour, photo flag and weight`() {
        val colors = CommunityColors()
        val pts = listOf(pt(7, 0.85, lat = 50.1, lon = 14.4, photo = true), pt(8, null, lat = 49.5, lon = 13.5))
        val f = features(CommunityGeoJson.points(pts, colors))
        assertThat(f).hasSize(2)

        val a = f[0].jsonObject
        assertThat(a.coords().map { it.jsonPrimitive.double }).containsExactly(14.4, 50.1).inOrder() // lon, lat
        val pa = a.props()
        assertThat(pa["id"]!!.jsonPrimitive.long).isEqualTo(7)
        assertThat(pa["k"]!!.jsonPrimitive.content).isEqualTo("p")
        assertThat(pa["v"]!!.jsonPrimitive.double).isWithin(1e-9).of(0.85)
        assertThat(pa["c"]!!.jsonPrimitive.content).isEqualTo(colors.hex(0.85))
        assertThat(pa["ph"]!!.jsonPrimitive.boolean).isTrue()
        assertThat(pa["w"]!!.jsonPrimitive.double).isWithin(1e-6).of(CommunityGeoJson.heatWeight(0.85)) // 7 decimals in GeoJSON

        val pb = f[1].jsonObject.props()
        assertThat(pb["v"]!!.jsonPrimitive.double).isEqualTo(-1.0)
        assertThat(pb["c"]!!.jsonPrimitive.content).isEqualTo("#8A8F98")
        assertThat(pb["ph"]!!.jsonPrimitive.boolean).isFalse()

        assertThat(features(CommunityGeoJson.points(emptyList(), colors))).isEmpty()
    }

    @Test
    fun `stations GeoJSON`() {
        val f = features(CommunityGeoJson.stations(listOf(station(3, 50.0, 14.0)), CommunityColors()))
        val p = f.single().jsonObject.props()
        assertThat(p["k"]!!.jsonPrimitive.content).isEqualTo("s")
        assertThat(p["id"]!!.jsonPrimitive.long).isEqualTo(3)
    }

    private fun samples(vararg v: Double) = v.mapIndexed { i, x -> RouteSample(50.0 + i * 0.001, 14.0 + i * 0.001, x, null) }

    @Test
    fun `route merges equal-colour runs and keeps continuity`() {
        val colors = CommunityColors()
        val s = samples(0.1, 0.1, 0.1, 1.0, 1.0, 1.0, 1.0, 0.1, 0.1, 5.0, 5.0, 0.1)
        val f = features(CommunityGeoJson.route(s, colors)).map { it.jsonObject }
        assertThat(f.size).isAtLeast(2)
        assertThat(f.size).isLessThan(s.size - 1) // merged
        val runs = f.map { feat ->
            assertThat(feat["geometry"]!!.jsonObject["type"]!!.jsonPrimitive.content).isEqualTo("LineString")
            feat.coords().map { c -> c.jsonArray.let { it[1].jsonPrimitive.double to it[0].jsonPrimitive.double } }
        }
        val colours = f.map { it.props()["c"]!!.jsonPrimitive.content }
        for (i in 1 until runs.size) {
            // Continuity: each run starts where the previous one ended.
            assertThat(runs[i].first()).isEqualTo(runs[i - 1].last())
            // Merged: adjacent runs differ in colour.
            assertThat(colours[i]).isNotEqualTo(colours[i - 1])
        }
        // Every sample appears exactly once along the joined line, in order.
        val joined = runs.first() + runs.drop(1).flatMap { it.drop(1) }
        assertThat(joined).hasSize(s.size)
        joined.zip(s).forEach { (c, smp) ->
            assertThat(c.first).isWithin(1e-6).of(smp.lat)
            assertThat(c.second).isWithin(1e-6).of(smp.lon)
        }
    }

    @Test
    fun `route of constant dose is a single line`() {
        val s = samples(0.2, 0.2, 0.2, 0.2, 0.2)
        val f = features(CommunityGeoJson.route(s, CommunityColors()))
        assertThat(f).hasSize(1)
        assertThat(f[0].jsonObject.coords()).hasSize(5)
    }

    @Test
    fun `route with two samples and colour change at the last segment`() {
        assertThat(features(CommunityGeoJson.route(samples(0.1, 0.1), CommunityColors()))).hasSize(1)
        val f = features(CommunityGeoJson.route(samples(0.1, 0.1, 0.1, 50.0), CommunityColors())).map { it.jsonObject }
        assertThat(f).hasSize(2)
        assertThat(f[0].coords()).hasSize(3)
        assertThat(f[1].coords()).hasSize(2)
    }

    @Test
    fun `multiple routes keep ids and selected flag`() {
        fun detail(id: Long, samples: List<RouteSample>) = CommunityRouteDetail(
            id = id, name = "R$id", description = null, createdMs = null, authorNick = null,
            device = null, locationName = null, minMicroSvH = null, maxMicroSvH = null,
            avgMicroSvH = null, durationS = null, pointsCount = samples.size, samples = samples,
        )
        val first = detail(1, samples(0.1, 0.2))
        val second = detail(2, samples(0.3, 0.4))
        val features = features(CommunityGeoJson.routes(listOf(first, second), 2, CommunityColors())).map { it.jsonObject }
        assertThat(features).hasSize(2)
        assertThat(features.map { it.props()["route_id"]!!.jsonPrimitive.long }).containsExactly(1L, 2L).inOrder()
        assertThat(features[0].props()["selected"]!!.jsonPrimitive.boolean).isFalse()
        assertThat(features[1].props()["selected"]!!.jsonPrimitive.boolean).isTrue()
    }

    @Test
    fun `route with fewer than two samples`() {
        assertThat(features(CommunityGeoJson.route(emptyList(), CommunityColors()))).isEmpty()
        val one = features(CommunityGeoJson.route(samples(0.3), CommunityColors()))
        assertThat(one).hasSize(1)
        assertThat(one[0].jsonObject["geometry"]!!.jsonObject["type"]!!.jsonPrimitive.content).isEqualTo("Point")
    }

    @Test
    fun `single feature helper`() {
        val f = features(CommunityGeoJson.single(50.0, 14.0, "#ff0000"))
        assertThat(f.single().jsonObject.props()["c"]!!.jsonPrimitive.content).isEqualTo("#ff0000")
    }

    @Test
    fun `route quantisation is idempotent and keeps non-positive values`() {
        for (v in listOf(0.07, 0.1, 0.42, 1.0, 3.3, 77.0)) {
            val q = CommunityGeoJson.quantize(v)
            assertThat(q / v).isWithin(0.1).of(1.0) // within half a 1/12-decade step
            assertThat(CommunityGeoJson.quantize(q)).isWithin(q * 1e-12).of(q)
        }
        assertThat(CommunityGeoJson.quantize(0.0)).isEqualTo(0.0)
    }

    @Test
    fun `heat weight bounds`() {
        assertThat(CommunityGeoJson.heatWeight(null)).isEqualTo(0.05)
        assertThat(CommunityGeoJson.heatWeight(0.0)).isEqualTo(0.02)
        assertThat(CommunityGeoJson.heatWeight(0.05)).isEqualTo(0.02)
        assertThat(CommunityGeoJson.heatWeight(0.5)).isWithin(1e-9).of(0.5)
        assertThat(CommunityGeoJson.heatWeight(5.0)).isWithin(1e-9).of(1.0)
        assertThat(CommunityGeoJson.heatWeight(5_000.0)).isEqualTo(1.0)
        var last = 0.0
        for (i in 0..200) {
            val w = CommunityGeoJson.heatWeight(0.01 * 1.05.let { Math.pow(it, i.toDouble()) })
            assertThat(w).isIn(com.google.common.collect.Range.closed(0.02, 1.0))
            assertThat(w).isAtLeast(last)
            last = w
        }
    }
}
