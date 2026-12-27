package app.fieldtick.community.data

import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CommunityAreasTest {
    private fun ring(s: Double, w: Double, n: Double, e: Double) = listOf(LatLon(s, w), LatLon(s, e), LatLon(n, e), LatLon(n, w))

    private fun area(id: Long, vararg rings: List<LatLon>, name: String = "A$id") = CommunityArea(id, name, null, rings.toList(), null, null)

    /** 0.04° square with a 0.02° square hole in the middle (around 50.02, 15.02). */
    private val donut = area(1, ring(50.00, 15.00, 50.04, 15.04), ring(50.01, 15.01, 50.03, 15.03))
    private val small = area(2, ring(50.015, 15.015, 50.025, 15.025)) // lies inside the donut's hole

    @Test
    fun `contains honours holes and the outer boundary`() {
        assertThat(CommunityAreas.contains(donut, LatLon(50.005, 15.005))).isTrue()
        assertThat(CommunityAreas.contains(donut, LatLon(50.02, 15.02))).isFalse()
        assertThat(CommunityAreas.contains(donut, LatLon(50.05, 15.02))).isFalse()
        assertThat(CommunityAreas.contains(donut, LatLon(Double.NaN, 15.0))).isFalse()
    }

    @Test
    fun `distance is zero inside and to the nearest edge outside`() {
        assertThat(CommunityAreas.distanceM(donut, LatLon(50.005, 15.005))).isEqualTo(0.0)
        // 0.01° north of the outer edge = about 1.1 km.
        assertThat(CommunityAreas.distanceM(donut, LatLon(50.05, 15.02))).isWithin(30.0).of(1_113.0)
        // In the hole: the nearest edge is the hole's, 0.01° of longitude away (about 715 m at 50°N).
        assertThat(CommunityAreas.distanceM(donut, LatLon(50.02, 15.02))).isWithin(30.0).of(0.01 * 71_550.0)
    }

    @Test
    fun `size subtracts holes`() {
        val outer = CommunityAreas.areaM2(area(3, ring(50.00, 15.00, 50.04, 15.04)))
        val withHole = CommunityAreas.areaM2(donut)
        assertThat(outer).isWithin(outer * 0.01).of(0.04 * 111_320.0 * 0.04 * 71_700.0)
        assertThat(withHole).isWithin(outer * 0.01).of(outer * 0.75)
    }

    @Test
    fun `label point lies inside, also for a hole in the middle and a concave shape`() {
        val p = CommunityAreas.labelPoint(donut)
        assertThat(CommunityAreas.contains(donut, p)).isTrue()
        // "U" shape: the centroid falls in the notch.
        val u = area(
            4,
            listOf(LatLon(50.0, 15.0), LatLon(50.0, 15.03), LatLon(50.03, 15.03), LatLon(50.03, 15.02), LatLon(50.01, 15.02), LatLon(50.01, 15.01), LatLon(50.03, 15.01), LatLon(50.03, 15.0)),
        )
        assertThat(CommunityAreas.contains(u, CommunityAreas.labelPoint(u))).isTrue()
    }

    @Test
    fun `hit test returns the smallest area first and bounds query prefilters`() {
        val big = area(5, ring(50.0, 15.0, 50.1, 15.1))
        val tiny = area(6, ring(50.04, 15.04, 50.05, 15.05))
        val hits = CommunityAreas.hitTest(listOf(big, tiny), LatLon(50.045, 15.045))
        assertThat(hits.map { it.id }).containsExactly(6L, 5L).inOrder()
        assertThat(CommunityAreas.intersecting(listOf(big, tiny, donut), GeoBounds(50.09, 15.09, 50.2, 15.2)).map { it.id }).containsExactly(5L)
    }

    @Test
    fun `places inside skip the hole and sort from the centre`() {
        fun pt(id: Long, lat: Double, lon: Double) = CommunityPoint(id, lat, lon, Reading(0.1, "µSv/h", 0.1), "P$id", null, null, null, null, false, false)
        val inside = CommunityAreas.placesInside(donut, listOf(pt(1, 50.005, 15.005), pt(2, 50.02, 15.02), pt(3, 50.035, 15.035), pt(4, 51.0, 15.0)))
        assertThat(inside.map { it.id }).containsExactly(1L, 3L)
    }

    @Test
    fun `geojson closes rings and carries id, name and selection`() {
        val json = CommunityAreas.polygonsGeoJson(listOf(donut), selectedId = 1)
        assertThat(json).contains("\"Polygon\"")
        assertThat(json).contains("\"selected\":true")
        // Outer + hole = two rings, each repeating its first vertex at the end.
        assertThat(Regex(Regex.escape("[15,50]")).findAll(json).count()).isEqualTo(2)
        assertThat(Regex(Regex.escape("[15.01,50.01]")).findAll(json).count()).isEqualTo(2)
        assertThat(CommunityAreas.labelsGeoJson(listOf(donut))).contains("\"name\":\"A1\"")
        assertThat(CommunityAreas.polygonsGeoJson(emptyList(), null)).isEqualTo(app.fieldtick.map.GeoJsonBuilder.EMPTY)
    }

    @Test
    fun `near me lists areas by distance with zero inside`() {
        val items = NearMe.nearest(LatLon(50.005, 15.005), emptyList(), emptyList(), areas = listOf(donut, small), sourceId = "s")
        assertThat(items.map { it.kind }).containsExactly(RecordKind.AREA, RecordKind.AREA)
        assertThat(items.first().id).isEqualTo(1L)
        assertThat(items.first().distanceM).isEqualTo(0.0)
        assertThat(items.last().distanceM).isGreaterThan(0.0)
    }

    @Test
    fun `the filter counts hidden areas`() {
        assertThat(CommunityFilter().showAreas).isTrue()
        assertThat(CommunityFilter(showAreas = false).activeCount).isEqualTo(1)
    }
}
