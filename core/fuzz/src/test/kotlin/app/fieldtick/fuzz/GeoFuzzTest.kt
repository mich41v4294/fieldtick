package app.fieldtick.fuzz

import app.fieldtick.geosearch.Coordinates
import app.fieldtick.geosearch.Gazetteer
import app.fieldtick.geosearch.GazetteerBuilder
import app.fieldtick.geosearch.GeoLinks
import app.fieldtick.geosearch.PlusCodes
import app.fieldtick.model.coverage.GeoPoint
import com.code_intelligence.jazzer.junit.FuzzTest
import com.code_intelligence.jazzer.api.FuzzedDataProvider

/** Text a user pastes or a QR / share intent delivers, and the bundled place-name index. */
class GeoFuzzTest {
    @FuzzTest(maxDuration = "60s")
    fun coordinatesAndLinks(data: FuzzedDataProvider) {
        val near = GeoPoint(data.consumeRegularDouble(-90.0, 90.0), data.consumeRegularDouble(-180.0, 180.0))
        val s = data.consumeRemainingAsString()
        Fz.run {
            Coordinates.parse(s); Coordinates.parse(s, near)
            PlusCodes.parse(s, near); PlusCodes.isFull(s); PlusCodes.decode(s); PlusCodes.recover(s, near)
            GeoLinks.parse(s); GeoLinks.parse(s, near); GeoLinks.parseUrl(s)
        }
    }

    @FuzzTest(maxDuration = "60s")
    fun plusCodeRoundTrip(data: FuzzedDataProvider) {
        val lat = data.consumeDouble(); val lon = data.consumeDouble(); val len = data.consumeInt(-5, 30)
        Fz.run(IllegalArgumentException::class.java) {
            val code = PlusCodes.encode(lat, lon, len)
            PlusCodes.decode(code)
        }
    }

    /** A damaged or hostile gazetteer file must fail on open or answer searches, never crash the search box. */
    @FuzzTest(maxDuration = "60s")
    fun gazetteer(data: ByteArray) {
        val g = Fz.run(IllegalArgumentException::class.java) { Gazetteer.open(data) } ?: return
        Fz.run { g.search("praha"); g.search("a", limit = 5, scan = 50); g.search(String(data, Charsets.UTF_8).take(40)) }
    }

    @FuzzTest(maxDuration = "30s")
    fun geoNamesLine(data: ByteArray) {
        val b = GazetteerBuilder()
        Fz.run { b.addGeoNamesLine(String(data, Charsets.UTF_8)) }
    }
}
