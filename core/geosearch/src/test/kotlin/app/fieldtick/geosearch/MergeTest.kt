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
