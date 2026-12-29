package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.geology.GeologyResult
import app.fieldtick.map.geology.GeologyUnit
import app.fieldtick.model.DisplayConfig
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The geology identify card (synthetic unit) in English, Czech and on a 360 dp phone. Capture only. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xxhdpi")
class GeologyCardScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val granite = GeologyUnit(
        name = "Example granite (Pg)",
        lithology = listOf("granite", "shale"),
        topAgeMa = 443.1, baseAgeMa = 486.85, topInterval = "Ordovician", baseInterval = "Cambrian",
        description = "Coarse porphyritic granite with biotite; intrudes the older sedimentary sequence.",
        sourceCredit = "Doe, J., 2013, Bedrock geology of Test County",
        sourceUrl = "https://example.org/report/1",
    )

    private fun shoot(name: String, state: GeologyCardState, qualifiers: String? = null) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
                Surface(Modifier.fillMaxWidth()) {
                    Box(Modifier.padding(8.dp)) { GeologyCard(state, onClose = {}, onRetry = {}, onOpenLink = {}, modifier = Modifier.fillMaxWidth()) }
                }
            }
        }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/geology_$name.png")
    }

    private fun found(unit: GeologyUnit = granite) = GeologyCardState.Done(48.1, 17.1, 10, GeologyResult.Found(unit, fromCache = false))

    @Test fun enFound() = shoot("en", found())
    @Test fun csFound() = shoot("cs", found(), qualifiers = "+cs")
    @Test fun skFoundCached() = shoot("sk", GeologyCardState.Done(48.1, 17.1, 10, GeologyResult.Found(granite, fromCache = true)), qualifiers = "+sk")
    @Test fun enNoHint() = shoot("en_no_hint", found(granite.copy(name = "Alluvial deposits", lithology = listOf("sand", "gravel"), description = null)))
    @Test fun enOffline() = shoot("en_offline", GeologyCardState.Done(48.1, 17.1, 10, GeologyResult.Offline))
    @Test fun enLoading() = shoot("en_loading", GeologyCardState.Loading(48.1, 17.1, 10))
}
