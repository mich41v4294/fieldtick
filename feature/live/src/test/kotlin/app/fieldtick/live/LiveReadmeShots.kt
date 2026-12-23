package app.fieldtick.live

import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.live.rock.RockWizardActions
import app.fieldtick.live.rock.RockWizardSamples
import app.fieldtick.live.rock.RockWizardScreen
import app.fieldtick.screenshotkit.PhoneTab
import app.fieldtick.screenshotkit.ReadmeShots
import app.fieldtick.screenshotkit.readmePhone
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * README screenshots of the Live tab and the rock measurement (run by `./gradlew readmeScreenshots`).
 * The hotspot shots are in the app module (`LiveAlarmReadmeShots`): their alarm banner texts come
 * from the app's resources, as in the real app.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = ReadmeShots.PHONE)
class LiveReadmeShots {
    @get:Rule val compose = createComposeRule()

    @Test fun liveCalm() = compose.readmePhone("phone_live_calm", PhoneTab.LIVE) { LiveScreen(LiveSamples.calm(), LiveActions()) }

    @Test fun liveCalmDark() = compose.readmePhone("phone_live_calm_dark", PhoneTab.LIVE, dark = true) {
        LiveScreen(LiveSamples.calm(), LiveActions())
    }

    @Test fun rockResult() = compose.readmePhone("phone_rock_result", PhoneTab.LIVE, settleMs = 1_500) {
        RockWizardScreen(RockWizardSamples.result(), object : RockWizardActions {})
    }
}
