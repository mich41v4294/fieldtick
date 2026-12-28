package app.fieldtick.ui.car

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.fieldtick.car.CarPhase
import app.fieldtick.car.CarSurveyState
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.AppearanceMode
import app.fieldtick.model.DisplayConfig
import app.fieldtick.prefs.CarTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The car screen's own theme beats the app's appearance, and the top-bar switch flips it with one tap, also under the lock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CarThemeTest {
    @get:Rule val rule = createComposeRule()

    private val forcedLight = DisplayConfig(appearance = AppearanceMode.LIGHT)
    private val sunlight = DisplayConfig(sunlightMode = true)

    @Test fun `dark wins over a forced light app theme and over sunlight mode`() {
        assertThat(carShowsDark(CarTheme.DARK, forcedLight, systemDark = false)).isTrue()
        assertThat(carShowsDark(CarTheme.DARK, sunlight, systemDark = false)).isTrue()
        assertThat(carDisplayConfig(CarTheme.DARK, sunlight).sunlightMode).isFalse()
    }

    @Test fun `light wins over a dark app theme and a dark system`() {
        assertThat(carShowsDark(CarTheme.LIGHT, DisplayConfig(appearance = AppearanceMode.DARK), systemDark = true)).isFalse()
    }

    @Test fun `auto follows the app appearance, then the system`() {
        assertThat(carShowsDark(CarTheme.AUTO, forcedLight, systemDark = true)).isFalse()
        assertThat(carShowsDark(CarTheme.AUTO, DisplayConfig(), systemDark = true)).isTrue()
        assertThat(carShowsDark(CarTheme.AUTO, DisplayConfig(), systemDark = false)).isFalse()
        assertThat(carShowsDark(CarTheme.AUTO, sunlight, systemDark = true)).isFalse()
    }

    private fun tapSwitch(dark: Boolean): Boolean? {
        var asked: Boolean? = null
        val ui = CarScreenUi(
            state = CarSurveyState(phase = CarPhase.DRIVING, startBlock = null, doseRateMicroSvH = 0.3, speedKmh = 60, locked = true),
        )
        rule.setContent {
            FieldTickTheme(display = DisplayConfig(), darkTheme = dark) {
                CarScreen(ui, CarScreenActions(onToggleTheme = { asked = it }))
            }
        }
        rule.onNodeWithTag(CarTags.THEME).performClick()
        return asked
    }

    @Test fun `the switch reports a dark screen while driving under the motion lock`() {
        assertThat(tapSwitch(dark = true)).isTrue()
    }

    @Test fun `the switch reports a light screen`() {
        assertThat(tapSwitch(dark = false)).isFalse()
    }
}
