package app.fieldtick.ui.settings

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.AlarmRange
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DeviceAlarmSpec
import app.fieldtick.detector.atom.AtomDriver
import app.fieldtick.detector.radiacode.RadiacodeConnection
import app.fieldtick.detector.raysid.RaysidDriver
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AppSettings
import app.fieldtick.prefs.KnownDetector
import app.fieldtick.prefs.PrefsKnownDetectorStore
import app.fieldtick.prefs.detectorDisplayName
import app.fieldtick.settings.DetectorPartUi
import app.fieldtick.settings.FeatureAvailabilityUi
import app.fieldtick.settings.NoSettingsActions
import app.fieldtick.settings.SettingsUiState
import app.fieldtick.settings.ui.AlarmsSettingsScreen
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings › Alarms availability from the driver layer's capabilities (never from a vendor list). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h3300dp-xhdpi")
class DetectorContextTest {
    @get:Rule val rule = createComposeRule()

    private val alarm = AlarmConfig(doseRateNotice = 0.5, doseRateWarning = 2.0)
    private val radiacode = ConnectedDetector(detectorDisplayName("RadiaCode", "RC-110"), RadiacodeConnection.CAPABILITIES)
    private val raysid = ConnectedDetector(detectorDisplayName("Raysid", RaysidDriver.MODEL), RaysidDriver.CAPABILITIES)
    private val atomCaps = Capabilities(
        setOf(Capability.LIVE_COUNT_RATE, Capability.DOSE_RATE, Capability.BATTERY, Capability.DIAGNOSTICS), nominalReadingIntervalMs = 1000,
    )
    private val atom = ConnectedDetector(detectorDisplayName(AtomDriver().displayName, "AtomFast"), atomCaps)
    private val cpsOnly = ConnectedDetector("MultiGeiger (SBM-20)", Capabilities(setOf(Capability.LIVE_COUNT_RATE), nominalReadingIntervalMs = 10_000))
    /** Alarm levels but no per-event sources or switches. */
    private val levelsOnly = ConnectedDetector(
        "Geiger X",
        Capabilities(
            setOf(Capability.LIVE_COUNT_RATE, Capability.DEVICE_ALARM_LEVELS, Capability.BATTERY), nominalReadingIntervalMs = 1000,
            deviceAlarmLevels = 2, deviceAlarms = DeviceAlarmSpec(2, doseRateMicroSvH = AlarmRange(0.1, 100.0, 0.1)),
        ),
    )

    @Test fun names() {
        assertThat(radiacode.name).isEqualTo("RadiaCode RC-110")
        assertThat(raysid.name).isEqualTo("Raysid")
        assertThat(atom.name).isEqualTo("AtomFast")
        assertThat(detectorDisplayName("KC761", "KC761B")).isEqualTo("KC761B")
        assertThat(detectorDisplayName(null, null)).isEmpty()
    }

    @Test fun fullPartialUnsupportedUnknown() {
        val full = detectorContext(radiacode, null, alarm)
        assertThat(full.backupAlarms.availability).isEqualTo(FeatureAvailabilityUi.AVAILABLE)
        assertThat(full.backupLevelsMicroSvH).containsExactly(0.5, 2.0).inOrder()
        assertThat(full.connected).isTrue()

        val partial = detectorContext(levelsOnly, null, alarm)
        assertThat(partial.backupAlarms.availability).isEqualTo(FeatureAvailabilityUi.PARTIAL)
        assertThat(partial.backupAlarms.missing).containsExactly(DetectorPartUi.CLICKS_OFF, DetectorPartUi.ALARM_SOUND, DetectorPartUi.ALARM_VIBRATION)

        // Raysid has one alarm level plus sound/vibration control, so backup alarms are partial.
        val raysidCtx = detectorContext(raysid, null, alarm)
        assertThat(raysidCtx.backupAlarms.availability).isEqualTo(FeatureAvailabilityUi.PARTIAL)
        assertThat(raysidCtx.batteryAlarm.availability).isEqualTo(FeatureAvailabilityUi.AVAILABLE)

        val none = detectorContext(cpsOnly, null, alarm)
        assertThat(none.backupAlarms.availability).isEqualTo(FeatureAvailabilityUi.UNSUPPORTED)
        assertThat(none.batteryAlarm.availability).isEqualTo(FeatureAvailabilityUi.UNSUPPORTED)

        val unknown = detectorContext(null, null, alarm)
        assertThat(unknown.backupAlarms.availability).isEqualTo(FeatureAvailabilityUi.UNKNOWN)
        assertThat(unknown.name).isNull()

        // Disconnected: the remembered detector's capabilities and name.
        val remembered = detectorContext(null, KnownDetector("k", "Raysid", "raysid", RaysidDriver.CAPABILITIES), alarm)
        assertThat(remembered.connected).isFalse()
        assertThat(remembered.name).isEqualTo("Raysid")
        assertThat(remembered.backupAlarms.availability).isEqualTo(FeatureAvailabilityUi.PARTIAL)
        val rememberedNone = detectorContext(null, KnownDetector("g", "Geiger X", "geiger", cpsOnly.capabilities), alarm)
        assertThat(rememberedNone.backupAlarms.availability).isEqualTo(FeatureAvailabilityUi.UNSUPPORTED)
    }

    @Test fun knownDetectorsSurviveARestartAndForget() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val a = PrefsKnownDetectorStore(ctx)
        a.remember(KnownDetector("RC-110-1", "RadiaCode RC-110", "radiacode", RadiacodeConnection.CAPABILITIES))
        val b = PrefsKnownDetectorStore(ctx)
        assertThat(b.last.value).isEqualTo(a.last.value)
        assertThat(b.get("RC-110-1")!!.capabilities).isEqualTo(RadiacodeConnection.CAPABILITIES)
        b.forget()
        assertThat(PrefsKnownDetectorStore(ctx).last.value).isNull()
    }

    private fun render(d: ConnectedDetector?) {
        val state = SettingsUiState(settings = AppSettings(alarm = alarm), detector = detectorContext(d, null, alarm))
        rule.setContent { MaterialTheme { AlarmsSettingsScreen(state, NoSettingsActions) } }
        rule.waitForIdle()
    }

    @Test fun raysidScreenNeverMentionsRadiacode() {
        render(raysid)
        rule.onNodeWithText("Write alarms to Raysid", substring = true).performScrollTo()
        rule.onNodeWithText("Not supported by Raysid", substring = true).performScrollTo()
        assertThat(rule.onAllNodesWithText("RadiaCode", substring = true, ignoreCase = true).fetchSemanticsNodes()).isEmpty()
    }

    @Test fun atomScreenNeverMentionsRadiacode() {
        render(atom)
        rule.onNodeWithText("Write alarms to AtomFast", substring = true).performScrollTo()
        assertThat(rule.onAllNodesWithText("RadiaCode", substring = true, ignoreCase = true).fetchSemanticsNodes()).isEmpty()
    }

    @Test fun radiacodeScreenDescribesWhatIsWritten() {
        render(radiacode)
        rule.onNodeWithText("Write alarms to RadiaCode RC-110", substring = true).performScrollTo()
        rule.onNodeWithText("clicks off, alarm beeps on", substring = true).performScrollTo()
    }
}
