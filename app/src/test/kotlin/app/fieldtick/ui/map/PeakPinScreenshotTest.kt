package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import app.fieldtick.R as AppR
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.BaseMap
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.map.ui.NavigateToFindCard
import app.fieldtick.map.ui.PeakMapPlugin
import app.fieldtick.map.ui.PeakPin
import app.fieldtick.map.ui.SurveyMap
import app.fieldtick.model.DisplayConfig
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The peak locator's pin on the map (schematic render, as the map's other screenshot tests) and its Navigate-to card, en and cs at 360 dp. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xxhdpi")
class PeakPinScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val track = (0..20).map { MapTrackPoint(50.0900 + it * 0.00002, 12.9090 + it * 0.00007, 0.1 + if (it in 9..12) 0.4 else 0.0) }
    private val pin = PeakPin(50.09020, 12.90985, radiusM = 5.0)
    private val here = MapPosition(50.09040, 12.91040, accuracyM = 4f, headingDeg = 70f)

    private fun shoot(name: String, qualifiers: String? = null) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        val plugin = PeakMapPlugin().also { it.update(pin) }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    Column(Modifier.fillMaxSize().padding(8.dp)) {
                        SurveyMap(
                            baseMap = BaseMap.TOPO, track = track, heatCells = emptyList(), finds = emptyList(), position = here,
                            modifier = Modifier.fillMaxWidth().height(380.dp), plugins = listOf(plugin),
                            followPosition = false, showControls = false,
                        )
                        NavigateToFindCard(
                            targetName = stringResource(AppR.string.ft_nav_name_peak),
                            target = LatLon(pin.lat, pin.lon), position = here,
                            subtitle = stringResource(AppR.string.ft_nav_sub_peak),
                            actionLabel = stringResource(AppR.string.ft_peak_mark_find), onAction = {}, onClose = {},
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun pinEn360() = shoot("map_peak_pin_360")
    @Test fun pinCs360() = shoot("map_peak_pin_cs_360", "cs-w360dp-h740dp-xxhdpi")

    @Test fun circleIsClosedAndRoughlyTheRadius() {
        val ring = PeakMapPlugin.circle(50.0, 14.0, 10.0)
        org.junit.Assert.assertEquals(ring.first(), ring.last())
        val m = 111_195.0
        for ((lon, lat) in ring) {
            val dx = (lon - 14.0) * m * Math.cos(Math.toRadians(50.0))
            val dy = (lat - 50.0) * m
            org.junit.Assert.assertEquals(10.0, Math.hypot(dx, dy), 0.05)
        }
    }

    @Test fun geoJsonIsEmptyWithoutAPin() {
        org.junit.Assert.assertFalse(PeakMapPlugin.areaJson(emptyList()).contains("Polygon"))
        org.junit.Assert.assertTrue(PeakMapPlugin.areaJson(listOf(pin)).contains("Polygon"))
        org.junit.Assert.assertTrue(PeakMapPlugin.pinJson(listOf(pin)).contains("Point"))
    }
}
