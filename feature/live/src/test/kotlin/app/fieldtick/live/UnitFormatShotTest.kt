package app.fieldtick.live

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.DoseRateUnit
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/**
 * Renders the shared phone unit formatter next to the old micro sign, to look at: the upright U+03BC is the first
 * line of every pair, the slanted U+00B5 the second ("old"). Written to build/ only (never a committed golden).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-xxhdpi")
class UnitFormatShotTest {
    @get:Rule val compose = createComposeRule()

    private val rows: List<String> = buildList {
        for (v in listOf(0.085, 1.234, 999.4, 999.5, 12_345.0, 2_500_000.0)) add(LiveFormat.doseRateText(v, DoseRateUnit.MICRO_SV_H, Locale.ENGLISH))
        add(LiveFormat.doseRateText(0.9995, DoseRateUnit.NANO_SV_H, Locale.ENGLISH))
        add(LiveFormat.doseRateText(9.9951, DoseRateUnit.MICRO_R_H, Locale.ENGLISH))
        add(LiveFormat.doseText(999.5, Locale.ENGLISH))
        add(LiveFormat.cps(1234.0, Locale.ENGLISH) + "\u00A0cps")
        add("old: 0.12\u00A0\u00B5Sv/h   new: 0.12\u00A0\u03BCSv/h")
    }

    private fun shot(name: String, dark: Boolean, locale: Locale) = compose.run {
        setContent {
            FieldTickTheme(darkTheme = dark) {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (r in rows) Text(r, style = MaterialTheme.typography.headlineSmall)
                        Text(LiveFormat.doseRateText(1234.0, DoseRateUnit.MICRO_SV_H, locale), style = MaterialTheme.typography.headlineSmall)
                    }
                }
            }
        }
        waitForIdle()
        onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun units_light() = shot("units_light", dark = false, locale = Locale.ENGLISH)
    @Test fun units_dark_cs() = shot("units_dark_cs", dark = true, locale = Locale.forLanguageTag("cs"))
}
