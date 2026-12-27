package app.fieldtick.ui.map.search

import app.fieldtick.geosearch.LocalKind
import app.fieldtick.geosearch.SearchRanking
import app.fieldtick.map.GroupMapMember
import app.fieldtick.map.GroupMapState
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.CustomMapPoint
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class MapSearchSourcesTest {
    @Test fun distancesUseNonBreakingUnits() {
        assertThat(formatDistance(42.0, Locale.ENGLISH)).isEqualTo("40\u00A0m")
        assertThat(formatDistance(1_540.0, Locale.ENGLISH)).isEqualTo("1.5\u00A0km")
        assertThat(formatDistance(48_900.0, Locale.ENGLISH)).isEqualTo("49\u00A0km")
        assertThat(formatDistance(1_540.0, Locale.forLanguageTag("cs"))).isEqualTo("1,5\u00A0km")
    }

    @Test fun importedWaypointsAreSearchableAndUnnamedOnesSkipped() {
        val layer = CustomMapLayer(
            name = "Old adits", sourceId = 7,
            waypoints = listOf(CustomMapPoint(lat = 50.37, lon = 12.91, name = "Štola č. 3"), CustomMapPoint(lat = 1.0, lon = 2.0)),
        )
        val items = MapSearchSources.waypoints(listOf(layer))
        assertThat(items).hasSize(1)
        assertThat(items.single().kind).isEqualTo(LocalKind.WAYPOINT)
        assertThat(SearchRanking.local(items, "stola", null)).hasSize(1)
    }

    @Test fun groupMembersWithPositionsAreSearchable() {
        val g = GroupMapState(members = listOf(GroupMapMember("m1", "Honza", 0, 50.0, 14.0, lastHeardMs = 1_000)), nowMs = 2_000)
        assertThat(MapSearchSources.members(g).single().title).isEqualTo("Honza")
    }
}
