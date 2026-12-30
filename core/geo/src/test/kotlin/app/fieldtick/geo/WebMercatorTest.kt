package app.fieldtick.geo

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WebMercatorTest {
    @Test fun `known tile of a point`() {
        // Made-up point near 50 N 14 E at zoom 10: tile 553/346 (OSM slippy convention).
        assertThat(WebMercator.tileX(14.4378, 10)).isEqualTo(553)
        assertThat(WebMercator.tileY(50.0755, 10)).isEqualTo(346)
    }

    @Test fun `round trip tile coordinates`() {
        val z = 14
        val x = WebMercator.lonToTileX(14.4378, z)
        val y = WebMercator.latToTileY(50.0755, z)
        assertThat(WebMercator.tileXToLon(x, z)).isWithin(1e-9).of(14.4378)
        assertThat(WebMercator.tileYToLat(y, z)).isWithin(1e-9).of(50.0755)
        assertThat(WebMercator.latOfUnitY(WebMercator.unitY(-33.9))).isWithin(1e-9).of(-33.9)
    }

    @Test fun `indices clamp to the grid and poles clamp to the square`() {
        assertThat(WebMercator.tileX(-190.0, 5)).isEqualTo(0)
        assertThat(WebMercator.tileX(180.0, 5)).isEqualTo(31)
        assertThat(WebMercator.tileY(90.0, 5)).isEqualTo(0)
        assertThat(WebMercator.tileY(-90.0, 5)).isEqualTo(31)
        assertThat(WebMercator.unitY(90.0)).isWithin(1e-12).of(0.0)
    }

    @Test fun `tile bounds contain the point and meters are EPSG 3857`() {
        val b = WebMercator.tileBounds(12, WebMercator.tileX(14.4, 12), WebMercator.tileY(50.0, 12))
        assertThat(b.contains(GeoPoint(50.0, 14.4))).isTrue()
        val (x, y) = WebMercator.toMeters(0.0, 180.0)
        assertThat(x).isWithin(1e-6).of(Math.PI * Geo.WEB_MERCATOR_RADIUS_M)
        assertThat(y).isWithin(1e-6).of(0.0)
        assertThat(WebMercator.toMeters(85.0511287798066, 0.0).second).isWithin(1.0).of(Math.PI * Geo.WEB_MERCATOR_RADIUS_M)
    }

    @Test fun `resolution halves per zoom and shrinks with latitude`() {
        assertThat(WebMercator.metersPerPixel(0.0, 0.0)).isWithin(1e-6).of(WebMercator.CIRCUMFERENCE_M / 512.0)
        assertThat(WebMercator.metersPerPixel(0.0, 5.0)).isWithin(1e-9).of(WebMercator.metersPerPixel(0.0, 4.0) / 2.0)
        assertThat(WebMercator.metersPerPixel(60.0, 3.0)).isWithin(1e-6).of(WebMercator.metersPerPixel(0.0, 3.0) / 2.0)
        assertThat(WebMercator.metersPerPixel(0.0, 0.0, 256.0)).isWithin(1e-3).of(156_543.03392)
        assertThat(WebMercator.tileEdgeM(21, 50.0)).isWithin(1.0).of(12.3)
    }
}
