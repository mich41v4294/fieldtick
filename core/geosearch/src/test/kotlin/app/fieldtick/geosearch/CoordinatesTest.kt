package app.fieldtick.geosearch

import app.fieldtick.model.coverage.GeoPoint
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CoordinatesTest {
    private fun p(s: String, near: GeoPoint? = null) = Coordinates.parse(s, near)

    private fun assertAt(g: GeoPoint?, lat: Double, lon: Double, tol: Double = 1e-4) {
        assertThat(g).isNotNull()
        assertThat(g!!.lat).isWithin(tol).of(lat)
        assertThat(g.lon).isWithin(tol).of(lon)
    }

    @Test fun decimalPairs() {
        assertAt(p("50.3729, 12.9186"), 50.3729, 12.9186)
        assertAt(p("50.3729 12.9186"), 50.3729, 12.9186)
        assertAt(p("50.3729;12.9186"), 50.3729, 12.9186)
        assertAt(p("-33.86, 151.21"), -33.86, 151.21)
        assertAt(p("50,3729 12,9186"), 50.3729, 12.9186)
    }

    @Test fun decimalWithHemisphere() {
        assertAt(p("50.3729N 12.9186E"), 50.3729, 12.9186)
        assertAt(p("N50.3729 W12.9186"), 50.3729, -12.9186)
        assertAt(p("50.5 S, 12.9 E"), -50.5, 12.9)
    }

    @Test fun degreesMinutesSeconds() {
        assertAt(p("50°22'22\"N 12°55'07\"E"), 50.372778, 12.918611)
        assertAt(p("50°22′22″N, 12°55′07″E"), 50.372778, 12.918611)
        assertAt(p("N 50°22'22\" E 12°55'07\""), 50.372778, 12.918611)
        assertAt(p("50°22'22\"S 12°55'07\"W"), -50.372778, -12.918611)
    }

    @Test fun degreesDecimalMinutes() {
        assertAt(p("N 50 22.37 E 12 55.12"), 50 + 22.37 / 60, 12 + 55.12 / 60)
        assertAt(p("50 22.37 N 12 55.12 E"), 50 + 22.37 / 60, 12 + 55.12 / 60)
        assertAt(p("E 12 55.12 N 50 22.37"), 50 + 22.37 / 60, 12 + 55.12 / 60)
    }

    @Test fun geoUris() {
        assertAt(p("geo:50.3729,12.9186"), 50.3729, 12.9186)
        assertAt(p("geo:50.3729,12.9186,420?z=14"), 50.3729, 12.9186)
        assertAt(p("geo:0,0?q=50.37,12.91(Mine)"), 50.37, 12.91)
    }

    @Test fun rejectsNonsense() {
        assertThat(p("Jáchymov")).isNull()
        assertThat(p("91, 12")).isNull()
        assertThat(p("50.1, 181")).isNull()
        assertThat(p("12345")).isNull()
        assertThat(p("")).isNull()
        assertThat(p("N 50 75.0 E 12 10")).isNull()
        assertThat(p("N 50 22 N 12 10")).isNull()
    }

    @Test fun plusCodeFull() {
        assertAt(p("8FVC9G8F+6W"), 47.3655625, 8.5248125, 1e-5)
        assertAt(p("8fvc9g8f+6w"), 47.3655625, 8.5248125, 1e-5)
        // Zurich, 6 digits + 2 = 8-digit area
        val area = PlusCodes.decode("8FVC9G00+")!!
        assertThat(area.lat).isWithin(0.001).of(47.375)
    }

    @Test fun plusCodeRoundTrip() {
        for ((lat, lon) in listOf(50.3729 to 12.9186, -33.8568 to 151.2153, 0.0 to 0.0, 64.1 to -21.9)) {
            val code = PlusCodes.encode(lat, lon)
            assertThat(PlusCodes.isFull(code)).isTrue()
            assertAt(PlusCodes.decode(code), lat, lon, 1.3e-4)
        }
    }

    @Test fun plusCodeShortUsesReference() {
        val zurich = GeoPoint(47.37, 8.53)
        assertAt(p("9G8F+6W", zurich), 47.3655625, 8.5248125, 1e-5)
        assertThat(p("9G8F+6W")).isNull()
    }
}
