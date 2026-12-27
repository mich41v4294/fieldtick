package app.fieldtick.geosearch

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GazetteerTest {
    private fun line(id: Int, name: String, alts: String, lat: Double, lon: Double, cls: String, code: String, cc: String, pop: Int) =
        listOf(id, name, name, alts, lat, lon, cls, code, cc, "", "", "", "", "", pop, 0).joinToString("\t")

    private val dump = listOf(
        line(1, "Jáchymov", "Joachimsthal,Sankt Joachimsthal,Jachymov", 50.37, 12.91, "P", "PPL", "CZ", 2400),
        line(2, "Praha", "Prague,Prag,Praga", 50.088, 14.42, "P", "PPLC", "CZ", 1_300_000),
        line(3, "Příbram", "", 49.69, 14.01, "P", "PPLA2", "CZ", 33_000),
        line(4, "Prievidza", "", 48.77, 18.62, "P", "PPLA3", "SK", 46_000),
        line(5, "Praha", "", 49.0, 17.0, "P", "PPL", "CZ", 50),
        line(6, "Mine Rovnost", "", 50.38, 12.92, "S", "MNAU", "CZ", 0),
        line(7, "Klínovec", "", 50.396, 12.967, "T", "MT", "CZ", 0),
        line(8, "Some River", "", 50.0, 14.0, "H", "STM", "CZ", 0),
        line(9, "Paris", "", 48.85, 2.35, "P", "PPLC", "FR", 2_000_000),
    ).joinToString("\n")

    private fun build(countries: Set<String> = setOf("CZ", "SK")): Gazetteer {
        val b = GazetteerBuilder(countries)
        dump.lines().forEach { b.addGeoNamesLine(it) }
        return Gazetteer.open(b.build())
    }

    @Test fun filtersByCountryAndFeature() {
        val g = build()
        assertThat(g.size).isEqualTo(7) // not the river, not Paris
        assertThat(g.search("paris")).isEmpty()
        assertThat(g.search("some river")).isEmpty()
    }

    @Test fun diacriticInsensitivePrefix() {
        val g = build()
        assertThat(g.search("jachymov").map { it.place.name }).containsExactly("Jáchymov")
        assertThat(g.search("JÁCHY").map { it.place.name }).containsExactly("Jáchymov")
        assertThat(g.search("pribr").map { it.place.name }).containsExactly("Příbram")
        assertThat(g.search("klinovec").single().place.kind).isEqualTo(PlaceKind.MOUNTAIN)
        assertThat(g.search("rovnost").single().place.kind).isEqualTo(PlaceKind.MINE)
    }

    @Test fun alternatesAndLaterWords() {
        val g = build()
        assertThat(g.search("prague").single().place.name).isEqualTo("Praha")
        assertThat(g.search("joachim").map { it.place.name }.distinct()).containsExactly("Jáchymov")
        // later word of a name
        assertThat(g.search("rovnost").map { it.place.name }).contains("Mine Rovnost")
    }

    @Test fun biggerPlaceFirstAndShortQueryEmpty() {
        val g = build()
        val r = g.search("pra").map { it.place }
        assertThat(r.first().population).isEqualTo(1_300_000)
        assertThat(g.search("p")).isEmpty()
    }

    @Test fun coordinatesAndCountryRoundTrip() {
        val g = build()
        val p = g.search("prievidza").single().place
        assertThat(p.lat).isWithin(1e-5).of(48.77)
        assertThat(p.country).isEqualTo("SK")
        assertThat(p.kind).isEqualTo(PlaceKind.TOWN)
    }

    @Test fun buildIsDeterministicAndEmptyWorks() {
        assertThat(build().let { build() }).isNotNull()
        val a = GazetteerBuilder().also { b -> dump.lines().forEach(b::addGeoNamesLine) }.build()
        val b = GazetteerBuilder().also { b -> dump.lines().reversed().forEach(b::addGeoNamesLine) }.build()
        assertThat(a).isEqualTo(b)
        assertThat(Gazetteer.EMPTY.search("praha")).isEmpty()
    }
}
