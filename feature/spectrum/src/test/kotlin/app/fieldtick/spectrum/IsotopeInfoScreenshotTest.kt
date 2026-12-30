package app.fieldtick.spectrum

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.signal.spectrum.NuclideCatalog
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The nuclide info sheet body on the sheet's surface (the modal window itself is not drawn by Robolectric). Record with
 * `./gradlew :feature:spectrum:testDebugUnitTest -Proborazzi.test.record=true`; images land in build/outputs/roborazzi/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IsotopeInfoScreenshotTest {
    @Composable
    private fun SheetBody(id: String) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = FtSpacing.l, vertical = FtSpacing.l)) {
                Text(id, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = FtSpacing.s))
                IsotopeInfoContent(NuclideCatalog.facts(id)!!)
            }
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h1300dp-xhdpi")
    fun isotope_pb214_light() = shot("isotope_pb214_light", TestTheme.LIGHT) { SheetBody("Pb-214") }

    @Test
    @Config(qualifiers = "w412dp-h1300dp-xhdpi")
    fun isotope_tl208_dark() = shot("isotope_tl208_dark", TestTheme.DARK) { SheetBody("Tl-208") }

    @Test
    @Config(qualifiers = "cs-w412dp-h1300dp-xhdpi")
    fun isotope_cs137_cs_light() = shot("isotope_cs137_cs_light", TestTheme.LIGHT) { SheetBody("Cs-137") }

    @Test
    @Config(qualifiers = "sk-w412dp-h1300dp-xhdpi")
    fun isotope_k40_sk_dark() = shot("isotope_k40_sk_dark", TestTheme.DARK) { SheetBody("K-40") }

    @Test
    @Config(qualifiers = "w360dp-h2400dp-xhdpi")
    fun isotope_am241_font2_light() = shot("isotope_am241_font2_light", TestTheme.LIGHT, fontScale = 2.0f) { SheetBody("Am-241") }
}
