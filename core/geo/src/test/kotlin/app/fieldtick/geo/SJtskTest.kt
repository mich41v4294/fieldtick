package app.fieldtick.geo

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.hypot

/**
 * Control values: the EPSG guidance-note example for the bare projection, and PROJ output
 * (`cs2cs +proj=longlat +datum=WGS84 +to +proj=krovak +lat_0=49.5 +lon_0=24.8333333333333 +alpha=30.2881397527778
 * +k=0.9999 +ellps=bessel +towgs84=570.8,85.7,462.8,4.998,1.587,5.261,3.56`) for the datum-shifted points.
 */
class SJtskTest {
    @Test fun `EPSG guidance note example of the bare Krovak projection`() {
        val phi = Math.toRadians(50.0 + 12.0 / 60 + 32.442 / 3600)
        val lambda = Math.toRadians(16.0 + 50.0 / 60 + 59.179 / 3600)
        val p = SJtsk.krovakForward(phi, lambda)
        assertThat(p.x).isWithin(0.02).of(-568_990.99)
        assertThat(p.y).isWithin(0.02).of(-1_050_538.63)
        val (phi2, lambda2) = SJtsk.krovakInverse(p.x, p.y)
        assertThat(Math.toDegrees(phi2)).isWithin(1e-9).of(Math.toDegrees(phi))
        assertThat(Math.toDegrees(lambda2)).isWithin(1e-9).of(Math.toDegrees(lambda))
    }

    private data class Control(val lat: Double, val lon: Double, val x: Double, val y: Double)

    // Praha, Cheb area, Brno, Liberec area, Slovakia (Kosice area), Olomouc area, Ostrava area.
    private val controls = listOf(
        Control(50.0875, 14.4214, -742_798.793, -1_043_010.458),
        Control(50.2254, 12.9149, -847_043.259, -1_012_089.395),
        Control(49.1951, 16.6068, -598_248.812, -1_160_744.686),
        Control(50.7361, 15.7395, -640_671.238, -983_409.228),
        Control(48.9, 21.2, -266_102.303, -1_219_433.017),
        Control(49.5, 17.0, -566_281.266, -1_130_022.530),
        Control(49.6, 18.35, -467_986.541, -1_128_080.354),
    )

    @Test fun `WGS84 to S-JTSK matches the PROJ control points within 5 cm`() {
        for (c in controls) {
            val p = SJtsk.wgs84ToSjtsk(c.lat, c.lon)
            assertThat(hypot(p.x - c.x, p.y - c.y)).isLessThan(0.05)
        }
    }

    @Test fun `S-JTSK to WGS84 matches the control points within 5 cm`() {
        for (c in controls) {
            val g = SJtsk.sjtskToWgs84(c.x, c.y)
            assertThat(Geo.distanceM(g.lat, g.lon, c.lat, c.lon)).isLessThan(0.05)
        }
    }

    @Test fun `round trip over the whole area is sub-millimetre`() {
        var lat = 48.4
        while (lat < 51.2) {
            var lon = 12.0
            while (lon < 22.7) {
                val p = SJtsk.wgs84ToSjtsk(lat, lon)
                val g = SJtsk.sjtskToWgs84(p.x, p.y)
                assertThat(Geo.distanceM(lat, lon, g.lat, g.lon)).isLessThan(0.001)
                lon += 0.7
            }
            lat += 0.4
        }
    }

    @Test fun `coordinates are negative over Czechia`() {
        val p = SJtsk.wgs84ToSjtsk(49.8, 15.5)
        assertThat(p.x).isLessThan(-400_000.0)
        assertThat(p.y).isLessThan(-900_000.0)
    }
}
