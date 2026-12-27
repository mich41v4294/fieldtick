package app.fieldtick.community.ui

import app.fieldtick.community.data.Capability
import app.fieldtick.community.data.CommunityRouteDetail
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.Licence
import app.fieldtick.community.data.MarkerShape
import app.fieldtick.community.data.RouteSample
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.community.data.SourceTexts
import app.fieldtick.map.Attribution
import app.fieldtick.map.GeoJsonBuilder
import app.fieldtick.map.LatLon
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommunityMapPluginTest {
    @Test
    fun `schematic draws every route with selection and source style`() {
        val plugin = CommunityMapPlugin(info(), density = 1f)
        plugin.setRoutes(listOf(detail(1), detail(2)), selectedId = 2, json = GeoJsonBuilder.EMPTY)

        val schematic = plugin.schematic()

        assertThat(schematic.lines).hasSize(2)
        assertThat(schematic.lines.map { it.selected }).containsExactly(false, true).inOrder()
        assertThat(schematic.lines.all { it.dashed }).isTrue()
    }

    @Test
    fun `scrubbed route sample becomes a selected halo mark in the schematic`() {
        val plugin = CommunityMapPlugin(info(), density = 1f)
        plugin.setRoutes(listOf(detail(1)), selectedId = 1, json = GeoJsonBuilder.EMPTY)
        assertThat(plugin.schematic().marks).isEmpty()

        plugin.setScrubbed(LatLon(50.001, 14.001), 0.3)
        val mark = plugin.schematic().marks.single()
        assertThat(mark.at).isEqualTo(LatLon(50.001, 14.001))
        assertThat(mark.selected).isTrue()

        plugin.setScrubbed(null, null)
        assertThat(plugin.schematic().marks).isEmpty()
    }

    private fun detail(id: Long) = CommunityRouteDetail(
        id = id, name = "R$id", description = null, createdMs = null, authorNick = null,
        device = null, locationName = null, minMicroSvH = null, maxMicroSvH = null,
        avgMicroSvH = null, durationS = null, pointsCount = 2,
        samples = listOf(RouteSample(50.0, 14.0, 0.2, null), RouteSample(50.001, 14.001, 0.3, null)),
    )

    private fun info() = SourceInfo(
        id = "test", displayName = "Test", badge = "T", domain = "example.org", homepage = "https://example.org",
        attribution = Attribution("© Test", "https://example.org"), licence = Licence("CC0", "https://example.org"),
        capabilities = setOf(Capability.ROUTES), coverage = Coverage.Bulk, pointShape = MarkerShape.HEXAGON,
        layerPrefix = "t", texts = SourceTexts(0, 0, 0), routeLineDashed = true,
    )
}
