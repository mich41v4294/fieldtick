package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.model.DisplayConfig
import app.fieldtick.ui.map.layers.LegendKind
import app.fieldtick.ui.map.layers.MapLegend
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The bottom-row map overlay: the "Legend" pill (bottom start) and the Near me button (bottom of the control column) share one
 * bottom edge. The layout mirrors MapRoute's narrow overlay (controls above an empty bottom-cards column); the map is a placeholder.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xxhdpi")
class MapOverlayBaselineTest {
    @get:Rule val compose = createComposeRule()

    private fun show(glove: Boolean, font: Float, name: String) {
        RuntimeEnvironment.setFontScale(font)
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
                CompositionLocalProvider(LocalGloveMode provides glove) {
                    Box(Modifier.fillMaxSize()) {
                        var cardsPx by remember { mutableFloatStateOf(0f) }
                        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier.align(Alignment.End)
                                    .padding(end = 16.dp, bottom = 16.dp + if (cardsPx > 0f) 8.dp else 0.dp),
                            ) {
                                ExtendedFloatingActionButton(onClick = {}, modifier = Modifier.height(if (glove) 72.dp else 56.dp).testTag("near_me")) {
                                    Icon(Icons.Rounded.NearMe, null)
                                    Text("Near me")
                                }
                            }
                            Column(Modifier.onSizeChanged { cardsPx = it.height.toFloat() }) {}
                        }
                        MapLegend(
                            kinds = listOf(LegendKind.FINDS, LegendKind.HEAT),
                            open = false, onOpen = {}, coverageFootprint = "3 m", communityNames = emptyList(), onCommunityDetails = {}, heat = {},
                            modifier = Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 16.dp).testTag("legend"),
                        )
                    }
                }
            }
        }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/map_overlay_baseline_$name.png")
        val legend = compose.onNodeWithTag("legend").fetchSemanticsNode().boundsInRoot.bottom
        val nearMe = compose.onNodeWithTag("near_me").fetchSemanticsNode().boundsInRoot.bottom
        assertThat(nearMe).isEqualTo(legend)
    }

    @Test fun normal() = show(false, 1f, "normal")
    @Test fun glove() = show(true, 1f, "glove")
    @Test fun font15() = show(false, 1.5f, "font150")
    @Test fun font20() = show(false, 2f, "font200")
}
