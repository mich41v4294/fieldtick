package app.fieldtick.ui.map.search

import app.fieldtick.geosearch.LocalKind
import app.fieldtick.geosearch.SearchRanking
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.CustomMapPoint
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Regression for imported OsmAnd-style GPX files: their points often have no `<name>`, only an HTML `<desc>` with
 * "name: ..." lines. Such points used to be dropped from the map search (blank raw name), and the search matched
 * raw HTML tags instead of the readable field values.
 */
class MapSearchImportedDetailsTest {
    private val layer = CustomMapLayer(
        name = "Old workings", sourceId = 9,
        waypoints = listOf(
            CustomMapPoint(lat = 50.1, lon = 14.1, name = "", description = "<b>name:</b> Old shaft<br/><b>kind:</b> adit<br/>"),
            CustomMapPoint(lat = 50.2, lon = 14.2, name = "Named adit", description = "<b>depth:</b> 30.500<br/>"),
            CustomMapPoint(lat = 1.0, lon = 2.0), // nothing to name it by
        ),
    )

    @Test fun aNamelessPointIsTitledAndFoundByItsNameField() {
        val items = MapSearchSources.waypoints(listOf(layer))
        assertThat(items.map { it.title }).containsExactly("Old shaft", "Named adit")
        assertThat(items.all { it.kind == LocalKind.WAYPOINT }).isTrue()
        assertThat(SearchRanking.local(items, "shaft", null).map { it.title }).containsExactly("Old shaft")
    }

    @Test fun fieldValuesAreSearchableButTagsAreNot() {
        val items = MapSearchSources.waypoints(listOf(layer))
        assertThat(SearchRanking.local(items, "adit", null)).isNotEmpty()
        assertThat(items.flatMap { it.extraText }.none { '<' in it || '>' in it }).isTrue()
        assertThat(SearchRanking.local(items, "30.5", null).map { it.title }).contains("Named adit")
    }

    @Test fun theSearchRefPointsBackToTheLayerAndIndex() {
        // The ref is what the map hands to CustomPointLookup to open the details instead of starting navigation.
        val items = MapSearchSources.waypoints(listOf(layer))
        assertThat(items.first { it.title == "Old shaft" }.id).isEqualTo("9:0")
        assertThat(items.first { it.title == "Named adit" }.id).isEqualTo("9:1")
    }
}
