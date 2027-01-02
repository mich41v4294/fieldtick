package app.fieldtick.ui.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.HeatHistoryPrefs
import app.fieldtick.map.HeatSessionChoice
import app.fieldtick.map.HeatStat
import app.fieldtick.map.MapFind
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.AppSettings
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val T = 1_766_000_000_000L

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class HeatHistoryUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun rangeAndSelectionBecomeAFilter() {
        val now = 100 * 86_400_000L
        assertThat(HeatHistoryPrefs().toFilter(now).isUnrestricted).isTrue()
        val f = HeatHistoryPrefs(rangeDays = 30, deviceKey = "RC-1", sessionIds = setOf(3L)).toFilter(now)
        assertThat(f.fromMs).isEqualTo(70 * 86_400_000L)
        assertThat(f.toMs).isNull()
        assertThat(f.deviceKey).isEqualTo("RC-1")
        assertThat(f.sessionIds).containsExactly(3L)
    }

    private fun show(state: MapUiState, heat: HeatHistoryPrefs, onFind: (String) -> Unit = {}, layersOpen: Boolean = false, sessions: List<HeatSessionChoice> = emptyList(), onHeat: (HeatHistoryPrefs) -> Unit = {}) {
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
                CompositionLocalProvider(
                    LocalInspectionMode provides true,
                    LocalMapSurface provides { p, m -> Box(m.fillMaxSize().testTag("fake_map").clickable { p.onFindClick("7") }) },
                ) {
                    MapContent(
                        state = state, onFindClick = onFind, onLongPress = {}, onViewport = {}, onCloseFocus = {}, onOpenOfflineMaps = {},
                        layersOpen = layersOpen, layersScreen = app.fieldtick.ui.map.layers.LayersScreen.ADVANCED, heat = heat, onHeat = onHeat, heatSessions = sessions,
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    private val stateWithFind = MapUiState(
        finds = listOf(MapFind("7", 49.0, 17.0, "Dump north", 2.4, wallMs = T)),
        settings = AppSettings(display = DisplayConfig(doseRateUnit = DoseRateUnit.MICRO_SV_H, dynamicColor = false)),
    )

    @Test fun tappingAFindShowsValueUnitAndDateThenOpensOnRequest() {
        var opened: String? = null
        show(stateWithFind, HeatHistoryPrefs(), onFind = { opened = it })
        compose.onNodeWithTag("fake_map").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Dump north").assertIsDisplayed()
        compose.onNodeWithText("2.40\u00A0\u03BCSv/h", substring = true).assertIsDisplayed()
        assertThat(opened).isNull() // a tap only selects
        compose.onNodeWithText("Open").performClick()
        assertThat(opened).isEqualTo("7")
    }

    @Test fun legendShowsTheUsersThresholdsInTheirUnit() {
        show(stateWithFind, HeatHistoryPrefs(enabled = true, stat = HeatStat.MEAN))
        // The legend is a pill at the bottom of the map that opens one card.
        compose.onNodeWithContentDescription("Legend").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Average reading in each cell (\u03BCSv/h)").assertIsDisplayed()
        compose.onNodeWithText("100").assertIsDisplayed()
    }

    @Test fun defaultMapHasNoFloatingLegend() {
        show(stateWithFind, HeatHistoryPrefs())
        compose.onNodeWithText("Highest reading in each cell (\u03BCSv/h)").assertDoesNotExist()
        compose.onNodeWithText("High alarm").assertDoesNotExist()
    }

    @Test fun findShapesAreExplainedInTheMapLegend() {
        show(stateWithFind, HeatHistoryPrefs())
        // The legend is a small pill until it is tapped; it no longer lives inside the layers sheet.
        compose.onNodeWithText("High alarm").assertDoesNotExist()
        compose.onNodeWithContentDescription("Legend").performClick()
        compose.onNodeWithText("High alarm").assertIsDisplayed()
        // The hollow grey ring of a find without a measurement is explained too.
        compose.onNodeWithText("Not measured").assertIsDisplayed()
    }

    @Test fun layersSheetOffersTheHeatMapAndItsFiltersBehindAdjust() {
        var last: HeatHistoryPrefs? = null
        show(MapUiState(), HeatHistoryPrefs(enabled = true), layersOpen = true, sessions = listOf(HeatSessionChoice(1, "Walk", T, 100)), onHeat = { last = it })
        compose.onNodeWithText("Survey history heat map").performScrollTo().assertIsDisplayed()
        // The tuning options are one tap away, not always open.
        compose.onNodeWithText("Last 30 days").assertDoesNotExist()
        compose.onNodeWithContentDescription("Adjust History heat").performScrollTo().performClick()
        compose.onNodeWithText("Last 30 days").performScrollTo().performClick()
        assertThat(last!!.rangeDays).isEqualTo(30)
        compose.onNodeWithText("Average").performScrollTo().performClick()
        assertThat(last!!.stat).isEqualTo(HeatStat.MEAN)
    }
}
