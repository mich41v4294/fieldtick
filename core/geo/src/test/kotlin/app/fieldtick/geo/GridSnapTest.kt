package app.fieldtick.geo

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.random.Random

class GridSnapTest {
    /** Verbatim copy of the pre-:core:geo implementation (core:export CoordinateBlur.blur), kept as the privacy oracle. */
    private fun legacy(lat: Double, lon: Double, meters: Int): Pair<Double, Double> {
        val mpd = 6_371_008.8 * Math.PI / 180.0
        val dLat = meters / mpd
        var sLat = (floor(lat / dLat) + 0.5) * dLat
        sLat = sLat.coerceIn(-90.0 + dLat / 2, 90.0 - dLat / 2)
        val cosLat = max(cos(Math.toRadians(sLat)), 1e-6)
        val dLon = (meters / (mpd * cosLat)).coerceAtMost(360.0)
        var sLon = (floor((lon + 180.0) / dLon) + 0.5) * dLon - 180.0
        if (sLon > 180.0) sLon -= 360.0
        if (sLon < -180.0) sLon += 360.0
        return sLat to sLon
    }

    @Test fun `bit-identical to the legacy implementation on random and edge points`() {
        val rnd = Random(2024)
        val sizes = listOf(1, 5, 25, 100, 250, 500, 1_000, 5_000, 25_000, 100_000, 1_000_000, 5_000_000)
        val pts = buildList {
            repeat(2_000) { add(rnd.nextDouble(-90.0, 90.0) to rnd.nextDouble(-180.0, 180.0)) }
            for (la in listOf(-90.0, -89.999, 0.0, 89.999, 90.0, 50.0, -0.0)) {
                for (lo in listOf(-180.0, -179.999, 0.0, 179.999, 180.0, 14.4)) add(la to lo)
            }
        }
        for (m in sizes) for ((la, lo) in pts) {
            val s = GridSnap.snap(la, lo, m)
            val (ll, lg) = legacy(la, lo, m)
            assertThat(s.lat.toRawBits()).isEqualTo(ll.toRawBits())
            assertThat(s.lon.toRawBits()).isEqualTo(lg.toRawBits())
        }
    }

    @Test fun `golden values`() {
        // 500 m cell around central Prague: a cell centre, identical for any point inside the cell.
        val a = GridSnap.snap(50.0755, 14.4378, 500)
        val b = GridSnap.snap(50.07551, 14.43781, 500)
        assertThat(b).isEqualTo(a)
        assertThat(Geo.distanceM(50.0755, 14.4378, a.lat, a.lon)).isLessThan(500.0)
        val c = GridSnap.snap(0.0, 0.0, 111_195)
        assertThat(c.lat).isWithin(1e-9).of(0.5 * 111_195 / Geo.METERS_PER_DEG_LAT)
        // Longitude cells start at -180, so the centre is half a cell past a multiple of the cell width.
        val dLon = 111_195 / (Geo.METERS_PER_DEG_LAT * kotlin.math.cos(Math.toRadians(c.lat)))
        val k = (c.lon + 180.0) / dLon - 0.5
        assertThat(k).isWithin(1e-9).of(Math.rint(k))
    }

    @Test fun `cell boundary - the lower edge belongs to the cell above it`() {
        val d = 1_000 / Geo.METERS_PER_DEG_LAT
        val centre = GridSnap.snap(5 * d, 0.0, 1_000).lat
        assertThat(centre).isWithin(1e-12).of(5.5 * d)
        // just below the edge falls into the previous cell
        assertThat(GridSnap.snap(5 * d - 1e-9, 0.0, 1_000).lat).isWithin(1e-12).of(4.5 * d)
        // just above stays in the same cell
        assertThat(GridSnap.snap(5 * d + 1e-9, 0.0, 1_000).lat).isWithin(1e-12).of(5.5 * d)
    }

    @Test fun `negative coordinates snap to the centre of their own cell`() {
        val d = 1_000 / Geo.METERS_PER_DEG_LAT
        // -0.3 d lies in the cell [-d, 0): centre -0.5 d
        assertThat(GridSnap.snap(-0.3 * d, 0.0, 1_000).lat).isWithin(1e-12).of(-0.5 * d)
        assertThat(GridSnap.snap(-2.0 * d, 0.0, 1_000).lat).isWithin(1e-12).of(-1.5 * d)
        val s = GridSnap.snap(-33.8688, -151.2093, 500)
        assertThat(s.lat).isLessThan(0.0)
        assertThat(s.lon).isLessThan(0.0)
        assertThat(Geo.distanceM(-33.8688, -151.2093, s.lat, s.lon)).isLessThan(500.0)
    }

    @Test fun `snap is idempotent and constant inside a cell`() {
        val rnd = Random(3)
        repeat(500) {
            val la = rnd.nextDouble(-85.0, 85.0)
            val lo = rnd.nextDouble(-180.0, 180.0)
            val s = GridSnap.snap(la, lo, 500)
            assertThat(GridSnap.snap(s.lat, s.lon, 500)).isEqualTo(s)
        }
    }

    @Test fun `output stays on the globe at the poles and the antimeridian`() {
        for (m in listOf(10, 500, 50_000, 5_000_000)) {
            for (la in listOf(-90.0, 90.0)) for (lo in listOf(-180.0, 0.0, 180.0)) {
                val s = GridSnap.snap(la, lo, m)
                assertThat(s.lat).isAtLeast(-90.0)
                assertThat(s.lat).isAtMost(90.0)
                assertThat(s.lon).isAtLeast(-180.0)
                assertThat(s.lon).isAtMost(180.0)
                assertThat(s.isValid).isTrue()
            }
        }
    }

    @Test fun `non-positive size is rejected`() {
        val r = runCatching { GridSnap.snap(1.0, 1.0, 0) }
        assertThat(r.isFailure).isTrue()
    }
}
