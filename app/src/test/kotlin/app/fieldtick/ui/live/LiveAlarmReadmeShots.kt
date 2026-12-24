package app.fieldtick.ui.live

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.R
import app.fieldtick.live.AlarmUi
import app.fieldtick.live.AlarmsUiState
import app.fieldtick.live.LiveActions
import app.fieldtick.live.LiveFormat
import app.fieldtick.live.LiveSamples
import app.fieldtick.live.LiveScreen
import app.fieldtick.model.AlarmLevel
import app.fieldtick.screenshotkit.PhoneTab
import app.fieldtick.screenshotkit.ReadmeShots
import app.fieldtick.screenshotkit.readmePhone
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * README screenshots of the Live tab during a hotspot alarm. They live in the app module because the
 * banner texts are the app's own (ResourceLiveStrings: "Significant anomaly", "+12σ above
 * background" and their translations), so the Czech shot is Czech throughout.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = ReadmeShots.PHONE)
class LiveAlarmReadmeShots {
    @get:Rule val compose = createComposeRule()

    @Composable
    private fun HotspotLive() {
        val locale = LocalConfiguration.current.locales[0]
        val sample = LiveSamples.notice(LocalContext.current.resources)
        val alarm = AlarmUi(
            id = "HOTSPOT",
            level = AlarmLevel.NOTICE,
            title = stringResource(R.string.ft_alarm_hotspot),
            detail = stringResource(R.string.ft_alarm_detail_sigma, LiveFormat.sigma(12.0, locale)),
            sinceWallMs = sample.alarms.active.first().sinceWallMs,
        )
        LiveScreen(sample.copy(alarms = AlarmsUiState(listOf(alarm))), LiveActions())
    }

    @Test fun hotspotDark() = compose.readmePhone("phone_live_hotspot_dark", PhoneTab.LIVE, dark = true) { HotspotLive() }

    @Config(qualifiers = ReadmeShots.PHONE_CS)
    @Test fun hotspotCzech() = compose.readmePhone("phone_live_hotspot_cs", PhoneTab.LIVE, locale = Locale.forLanguageTag("cs-CZ")) { HotspotLive() }
}
