package app.fieldtick.settings.screenshots

import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.screenshotkit.PhoneTab
import app.fieldtick.screenshotkit.ReadmeShots
import app.fieldtick.screenshotkit.readmePhone
import app.fieldtick.settings.NoSettingsActions
import app.fieldtick.settings.ui.SettingsScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** README screenshot of the Settings tab (run by `./gradlew readmeScreenshots`). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = ReadmeShots.PHONE)
class SettingsReadmeShots {
    @get:Rule val compose = createComposeRule()

    @Test fun root() = compose.readmePhone("phone_settings", PhoneTab.SETTINGS) {
        SettingsScreen(Samples.settings, NoSettingsActions, onOpenSessions = {})
    }
}
