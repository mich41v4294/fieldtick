package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HeatGridTest {
    @Test
    fun `key is a pure function of position and cell size`() {
        val a = HeatCellKey.of(50.372345, 12.915678, 4.0)
        val b = HeatCellKey.of(50.372345, 12.915678, 4.0)
        assertThat(a).isEqualTo(b)
        // Different session/aggregator, different insert order → same key.
        val g1 = HeatGridAggregator(4.0).apply { add(50.0, 14.0, 0.1); add(50.372345, 12.915678, 0.2) }
        val g2 = HeatGridAggregator(4.0).apply { add(50.372345, 12.915678, 0.2) }
        assertThat(g1.snapshot().map { it.key }).contains(g2.snapshot().single().key)
        assertThat(HeatCellKey.of(50.372345, 12.915678, 5.0)).isNotEqualTo(a)
    }

    @Test
    fun `cells are about cellMeters square and contain their samples`() {
        for (lat in listOf(47.8, 49.5, 51.0)) {
            val k = HeatCellKey.of(lat, 17.123, 4.0)
            val b = k.bounds()
            assertThat(LatLon(lat, 17.123) in b).isTrue()
            assertThat(b.heightMeters).isWithin(0.05).of(4.0)
            assertThat(b.widthMeters).isWithin(0.1).of(4.0)
        }
    }

    @Test
    fun `adjacent points one cell apart get adjacent keys`() {
        val k1 = HeatCellKey.of(50.0, 14.0, 4.0)
        val k2 = HeatCellKey.of(50.0 + 4.0 / GeoMath.METERS_PER_DEG_LAT, 14.0, 4.0)
        assertThat(k2.row - k1.row).isEqualTo(1)
    }

    @Test
    fun `aggregates count mean and max`() {
        val g = HeatGridAggregator(4.0)
        g.add(50.0, 14.0, 0.1)
        g.add(50.0, 14.0, 0.3)
        g.add(50.0, 14.0, 0.2)
        val c = g.snapshot().single()
        assertThat(c.sampleCount).isEqualTo(3)
        assertThat(c.meanDoseRateMicroSvH).isWithin(1e-12).of(0.2)
        assertThat(c.maxDoseRateMicroSvH).isEqualTo(0.3)
    }

    @Test
    fun `rejects bad samples`() {
        val g = HeatGridAggregator(4.0)
        assertThat(g.add(Double.NaN, 14.0, 0.1)).isNull()
        assertThat(g.add(50.0, 14.0, Double.POSITIVE_INFINITY)).isNull()
        assertThat(g.add(50.0, 14.0, -0.1)).isNull()
        assertThat(g.add(89.0, 14.0, 0.1)).isNull()
        assertThat(g.size).isEqualTo(0)
        assertThat(g.version).isEqualTo(0)
    }

    @Test
    fun `memory is bounded by evicting least recently updated cells`() {
        val g = HeatGridAggregator(4.0, maxCells = 100)
        val step = 4.0 / GeoMath.METERS_PER_DEG_LAT
        for (i in 0 until 150) g.add(50.0 + i * step * 1.01, 14.0, 0.1)
        assertThat(g.size).isEqualTo(100)
        // The first cell was evicted, the last kept.
        assertThat(g.cell(HeatCellKey.of(50.0, 14.0, 4.0))).isNull()
        assertThat(g.cell(HeatCellKey.of(50.0 + 149 * step * 1.01, 14.0, 4.0))).isNotNull()
    }

    @Test
    fun `snapshot is sorted coolest to hottest`() {
        val g = HeatGridAggregator(4.0)
        g.add(50.0, 14.0, 2.0)
        g.add(50.001, 14.0, 0.1)
        g.add(50.002, 14.0, 0.5)
        assertThat(g.snapshot().map { it.meanDoseRateMicroSvH }).isInOrder()
    }

    @Test
    fun `incremental grid only bins appended points and resets on new session`() {
        val inc = IncrementalHeatGrid(4.0)
        val pts = (0 until 10).map { MapTrackPoint(50.0 + it * 1e-4, 14.0, 0.1 * it) }
        assertThat(inc.update(pts.take(5))).isTrue()
        assertThat(inc.aggregator.snapshot().sumOf { it.sampleCount }).isEqualTo(5)
        assertThat(inc.update(pts.take(5))).isFalse()
        assertThat(inc.update(pts)).isTrue()
        assertThat(inc.aggregator.snapshot().sumOf { it.sampleCount }).isEqualTo(10)
        // New session (different first point) → rebuild.
        val other = listOf(MapTrackPoint(49.0, 18.0, 0.2))
        assertThat(inc.update(other)).isTrue()
        assertThat(inc.aggregator.snapshot().sumOf { it.sampleCount }).isEqualTo(1)
        // Cell size change → rebuild.
        assertThat(inc.update(other, cellMeters = 10.0)).isTrue()
        assertThat(inc.aggregator.cellMeters).isEqualTo(10.0)
        // Cleared list.
        assertThat(inc.update(emptyList())).isTrue()
        assertThat(inc.aggregator.size).isEqualTo(0)
        assertThat(inc.update(emptyList())).isFalse()
    }
}
