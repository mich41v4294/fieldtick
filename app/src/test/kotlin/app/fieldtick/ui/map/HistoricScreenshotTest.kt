package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.ScreenshotMatrix
import app.fieldtick.geo.GeoPoint
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.HistoricImagery
import app.fieldtick.map.MapViewport
import app.fieldtick.ui.map.layers.HistoricControls
import app.fieldtick.ui.map.layers.HistoricMapControl
import app.fieldtick.ui.map.layers.HistoricBackgroundBlock
import app.fieldtick.ui.map.layers.MapLayerPrefs
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Historic imagery section of the layers sheet and the floating map control: en/cs, font 1.0/2.0, light/dark. Capture only. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = ScreenshotMatrix.QUALIFIERS)
class HistoricScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun controls(lat: Double, lon: Double, enabled: Boolean = true): HistoricControls {
        val v = MapViewport(GeoBounds(lat - 0.05, lon - 0.05, lat + 0.05, lon + 0.05), 12.0, GeoPoint(lat, lon), 0.0)
        return HistoricControls.of(MapLayerPrefs(historic = enabled, historicEpoch = "cuzk-2000"), v, {}, {})
    }

    private val variants = ScreenshotMatrix.variants(fontScales = listOf(1.0f, 2.0f))

    @Test fun sheetSection() = ScreenshotMatrix.capture(compose, "historic_section", variants) {
        Column { HistoricBackgroundBlock(controls(50.08, 14.42)) }
    }

    @Test fun sheetSectionEmpty() = ScreenshotMatrix.capture(compose, "historic_section_empty", ScreenshotMatrix.variants(fontScales = listOf(1.0f))) {
        Column { HistoricBackgroundBlock(controls(40.4, -3.7)) }
    }

    @Test fun mapControl() = ScreenshotMatrix.capture(compose, "historic_map_control", variants) {
        Column(Modifier.padding(16.dp)) { HistoricMapControl(controls(50.08, 14.42), Modifier.fillMaxWidth()) }
    }
}
