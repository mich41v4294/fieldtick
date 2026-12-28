package app.fieldtick.geosearch

import app.fieldtick.model.coverage.GeoPoint
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MergeTest {
    private val me = GeoPoint(50.37, 12.91)
    private val items = listOf(
        LocalItem(LocalKind.FIND, "1", "Uraninite vein", "Find FT-7K3P-Q9XM", listOf("FT-7K3P-Q9XM", "pitchblende near the adit"), 50.38, 12.92),
        LocalItem(LocalKind.WAYPOINT, "w1", "Jáchymov shaft 12", "GPX", emptyList(), 50.375, 12.9),
        LocalItem(LocalKind.AREA, "a1", "Plot north", "", emptyList(), 50.4, 12.95),
    )

    @Test fun localMatchesLabelIdWithoutDashesAndNote() {
        assertThat(SearchRanking.local(items, "ft7k3pq9xm", me).map { it.ref }).containsExactly("1")
        assertThat(SearchRanking.local(items, "FT-7K3P", me).map { it.ref }).containsExactly("1")
        assertThat(SearchRanking.local(items, "pitchblende", me).map { it.ref }).containsExactly("1")
        assertThat(SearchRanking.local(items, "jachymov", me).single().kind).isEqualTo(ResultKind.WAYPOINT)
    }

    @Test fun placesNearbyBeforeFarThenPopulation() {
        val far = GazetteerPlace("Pražma", 40.0, 20.0, PlaceKind.CITY, "XX", 9_000_000)
        val near = GazetteerPlace("Pražma", 50.1, 12.8, PlaceKind.VILLAGE, "CZ", 100)
        val r = SearchRanking.places(listOf(far, near).map { GazetteerMatch(it, true, false) }, me)
        assertThat(r.first().lat).isEqualTo(50.1)
        // exact beats everything
        val exact = GazetteerMatch(far, true, true)
        assertThat(SearchRanking.places(listOf(GazetteerMatch(near, true, false), exact), me).first().lat).isEqualTo(40.0)
    }

    @Test fun identicalPlacesCollapseToTheClosestAndNamesTheNearestLargerTown() {
        val a = GazetteerPlace("Jáchymov", 50.3712, 12.9136, PlaceKind.VILLAGE, "CZ", 2400)
        val dup = GazetteerPlace("Jachymov", 50.3720, 12.9140, PlaceKind.VILLAGE, "CZ", 0)
        val farSame = GazetteerPlace("Jáchymov", 49.9, 15.0, PlaceKind.VILLAGE, "CZ", 300)
        val other = GazetteerPlace("Jáchymov", 50.3712, 12.9136, PlaceKind.TOWN, "CZ", 2400)
        val ostrov = GazetteerPlace("Ostrov", 50.3055, 12.9406, PlaceKind.TOWN, "CZ", 16000)
        val kv = GazetteerPlace("Karlovy Vary", 50.2319, 12.8720, PlaceKind.CITY, "CZ", 48000)
        val b = GazetteerBuilder()
        for (p in listOf(a, farSame, ostrov, kv)) b.add(p.name, emptyList(), p.lat, p.lon, p.kind, p.country, p.population)
        val gz = Gazetteer.open(b.build())
        val r = SearchRanking.places(listOf(farSame, dup, a, other).map { GazetteerMatch(it, true, true) }, me, gazetteer = gz)
        // The duplicate pair collapses (a is closer to me than dup); the far village and the town stay.
        assertThat(r).hasSize(3)
        assertThat(r.count { it.kind == ResultKind.VILLAGE && it.lat > 50.0 }).isEqualTo(1)
        assertThat(r.first { it.kind == ResultKind.VILLAGE && it.lat > 50.0 }.lat).isEqualTo(50.3712)
        // Every row of one name carries its own context: the villages differ by the town they lie next to.
        assertThat(r.first { it.kind == ResultKind.VILLAGE && it.lat > 50.0 }.near).isEqualTo("Ostrov")
        assertThat(r.first { it.lat == 49.9 }.near).isNotEqualTo(r.first { it.lat == 50.3712 && it.kind == ResultKind.VILLAGE }.near)
    }

    @Test fun nearestLargerUsesTheGridAndStaysFastOnABigGazetteer() {
        val b = GazetteerBuilder()
        val rnd = java.util.Random(7)
        repeat(200_000) { b.add("P$it", emptyList(), 45.0 + rnd.nextDouble() * 10, 5.0 + rnd.nextDouble() * 20, PlaceKind.VILLAGE, "XX", if (it % 40 == 0) 12_000 else 300) }
        b.add("Ostrov", emptyList(), 50.3055, 12.9406, PlaceKind.TOWN, "CZ", 16_000)
        val gz = Gazetteer.open(b.build())
        val target = GazetteerPlace("Jáchymov", 50.3712, 12.9136, PlaceKind.VILLAGE, "CZ", 2400)
        gz.nearestLarger(listOf(target)) // builds the grid once
        val t0 = System.nanoTime()
        repeat(10) { gz.nearestLarger(List(10) { target }) }
        val ms = (System.nanoTime() - t0) / 1e6
        assertThat(gz.nearestLarger(listOf(target)).single()!!.population).isAtLeast(12_000)
        // 100 lookups touch a few grid cells each, never the 200k places.
        assertThat(ms).isLessThan(200.0)
    }

    @Test fun onlineDedupesAgainstOffline() {
        val off = SearchRanking.places(listOf(GazetteerMatch(GazetteerPlace("Jáchymov", 50.37, 12.91, PlaceKind.TOWN, "CZ", 2400), true, true)), me)
        val on = listOf(
            OnlinePlace("Jachymov", "Karlovy Vary", 50.3703, 12.9101, PlaceKind.TOWN, OnlinePlace.Source.PHOTON),
            OnlinePlace("Jáchymov, Praha", "", 50.0, 14.4, PlaceKind.OTHER, OnlinePlace.Source.PHOTON),
        )
        val r = SearchRanking.online(on, off, me)
        assertThat(r.map { it.title }).containsExactly("Jáchymov, Praha")
    }

    @Test fun mergeOrderIsCoordinatesLocalPlacesOnline() {
        fun r(s: ResultSection) = SearchResult(s, ResultKind.PLACE, s.name, "t", "", 0.0, 0.0, null)
        val m = SearchRanking.merge(r(ResultSection.COORDINATES), listOf(r(ResultSection.LOCAL)), listOf(r(ResultSection.PLACES)), listOf(r(ResultSection.ONLINE)))
        assertThat(m.map { it.section }).containsExactly(ResultSection.COORDINATES, ResultSection.LOCAL, ResultSection.PLACES, ResultSection.ONLINE).inOrder()
    }
}
