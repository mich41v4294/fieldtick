package app.fieldtick.geosearch

import app.fieldtick.model.coverage.GeoPoint
import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Checks the committed asset (app/src/main/assets/gazetteer/places.ftgz) answers the queries users type; skipped when it is not generated. */
class RealAssetTest {
    private val file = File("../../app/src/main/assets/gazetteer/places.ftgz")

    private fun names(g: Gazetteer, q: String) = g.search(q, limit = 5).map { it.place.name }

    @Test fun commonQueries() {
        assumeTrue(file.exists())
        val g = Gazetteer.open(file.readBytes())
        assertThat(g.size).isGreaterThan(30_000)
        assertThat(names(g, "jachymov")).contains("Jáchymov")
        // GeoNames' primary name is sometimes the English one (Prague, Munich, Vienna); both spellings must find it.
        for ((q, expected) in listOf(
            "prague" to setOf("Prague", "Praha"), "praha" to setOf("Prague", "Praha"),
            "mnichov" to setOf("München", "Munich"), "munich" to setOf("München", "Munich"),
            "drazdany" to setOf("Dresden"), "vienna" to setOf("Wien", "Vienna"), "viden" to setOf("Wien", "Vienna"),
            "krakow" to setOf("Kraków", "Krakow"), "ostr" to setOf("Ostrava"),
        )) {
            com.google.common.truth.Truth.assertWithMessage("$q -> ${names(g, q)}").that(names(g, q).filter { it in expected }).isNotEmpty()
        }
        // Ambiguous prefix: seen from the Ore Mountains the nearby town comes first, however many bigger Kar* places exist.
        val near = GeoPoint(50.37, 12.91)
        assertThat(SearchRanking.places(g.search("kar"), near).first().title).isEqualTo("Karlovy Vary")
        assertThat(names(g, "klinovec").first()).isEqualTo("Klínovec")
    }
}
