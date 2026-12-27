package app.fieldtick.geosearch

import app.fieldtick.model.coverage.GeoPoint
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale
import kotlin.random.Random

/** Property and table tests: Plus Code round trips over the whole globe, and coordinates typed with a decimal comma. */
class CoordinatesPropertyTest {
    @Test fun plusCodeEncodeDecodeStaysInsideItsCellEverywhere() {
        val rnd = Random(42)
        val cell = 1.0 / 8000 // 10-digit code cell, degrees
        val edge = listOf(-90.0, 90.0, 0.0, -0.0, 89.99999, -89.99999)
        val lons = listOf(-180.0, 180.0, 179.99999, -179.99999, 0.0)
        val pts = buildList {
            for (la in edge) for (lo in lons) add(la to lo)
            repeat(2000) { add(rnd.nextDouble(-90.0, 90.0) to rnd.nextDouble(-180.0, 180.0)) }
        }
        for ((lat, lon) in pts) {
            val code = PlusCodes.encode(lat, lon)
            assertThat(PlusCodes.isFull(code)).isTrue()
            val d = PlusCodes.decode(code)!!
            val latErr = Math.abs(d.lat - lat.coerceIn(-90.0, 90.0))
            // Longitude 180 wraps to -180: same meridian.
            var lonErr = Math.abs(d.lon - lon)
            if (lonErr > 180) lonErr = 360 - lonErr
            assertThat(latErr).isAtMost(cell)
            assertThat(lonErr).isAtMost(cell)
            // Decoding gives the cell centre, so re-encoding it gives the same code.
            assertThat(PlusCodes.encode(d.lat, d.lon)).isEqualTo(code)
        }
    }

    @Test fun decimalCommaAndDotAgreeUnderAnyDefaultLocale() {
        val saved = Locale.getDefault()
        try {
            for (loc in listOf(Locale.forLanguageTag("cs-CZ"), Locale.forLanguageTag("sk-SK"), Locale.forLanguageTag("ar-EG"), Locale.ROOT)) {
                Locale.setDefault(loc)
                val want = GeoPoint(50.3729, 12.9186)
                for (s in listOf("50,3729 12,9186", "50,3729; 12,9186", "50.3729, 12.9186", "50,3729°N 12,9186°E", "N 50,3729 E 12,9186", "geo:50.3729,12.9186")) {
                    val g = Coordinates.parse(s)
                    assertThat(g).isNotNull()
                    assertThat(g!!.lat).isWithin(1e-9).of(want.lat)
                    assertThat(g.lon).isWithin(1e-9).of(want.lon)
                }
            }
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test fun extremeCoordinatesAreAcceptedAndOutOfRangeRejected() {
        assertThat(Coordinates.parse("90, 180")).isEqualTo(GeoPoint(90.0, 180.0))
        assertThat(Coordinates.parse("-90, -180")).isEqualTo(GeoPoint(-90.0, -180.0))
        assertThat(Coordinates.parse("90.0001, 10")).isNull()
        assertThat(Coordinates.parse("10, 180.0001")).isNull()
        assertThat(Coordinates.parse("0°0'0\"S 0°0'0\"W")).isEqualTo(GeoPoint(0.0, 0.0))
        assertThat(Coordinates.parse("N 91° 0' E 10° 0'")).isNull()
    }
}
