package app.fieldtick.ui.car

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.car.CarPhase
import app.fieldtick.car.CarSurveyState
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Car screen with an alarm banner at font scale 1.3, portrait and landscape, English and Slovak: the banner must not
 * cover the big number (pictures go to build/ only; look at them after `-Proborazzi.test.record=true`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, fontScale = 1.3f)
class CarScreenShotTest {
    @get:Rule val rule = createComposeRule()

    private fun shot(name: String, rate: Double = 12.3, text: String = "Dose rate 12.3\u00A0\u03BCSv/h \u2265 10") {
        val ui = CarScreenUi(
            state = CarSurveyState(phase = CarPhase.DRIVING, startBlock = null, doseRateMicroSvH = rate, speedKmh = 48, locked = true, level = AlarmLevel.WARNING, hotspotCount = 0, revisitCount = 1),
            alarm = CarAlarmUi(AlarmLevel.WARNING, text, needsAcknowledge = true),
        )
        rule.setContent { FieldTickTheme(display = DisplayConfig(), darkTheme = true) { CarScreen(ui, CarScreenActions()) } }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Config(qualifiers = "w360dp-h760dp-xxhdpi")
    @Test fun portrait_en() = shot("car_alarm_font13_portrait_en")

    @Config(qualifiers = "w760dp-h360dp-xxhdpi")
    @Test fun landscape_en() = shot("car_alarm_font13_landscape_en")

    @Config(qualifiers = "sk-rSK-w360dp-h760dp-xxhdpi")
    @Test fun portrait_sk() = shot("car_alarm_font13_portrait_sk", text = "Dávkový príkon 12,3\u00A0\u03BCSv/h (limit\u00A010)")

    @Config(qualifiers = "sk-rSK-w760dp-h360dp-xxhdpi")
    @Test fun landscape_sk() = shot("car_alarm_font13_landscape_sk", text = "Dávkový príkon 12,3\u00A0\u03BCSv/h (limit\u00A010)")

    @Config(qualifiers = "w360dp-h760dp-xxhdpi")
    @Test fun portrait_mSv() = shot("car_alarm_font13_portrait_msv", rate = 1234.0, text = "Dose rate 1.23\u00A0mSv/h (limit\u00A010\u00A0\u03BCSv/h)")
}
