package app.fieldtick.ui.audit

import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import app.fieldtick.data.db.CheckRunRecord
import app.fieldtick.data.db.CheckSourceRecord
import app.fieldtick.data.doselog.DoseSessionInput
import app.fieldtick.data.doselog.DoseSource
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseLogConfig
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.ui.checksource.CheckRunUiState
import app.fieldtick.ui.checksource.CheckRunViewModel
import app.fieldtick.ui.checksource.CheckSourcePort
import app.fieldtick.ui.checksource.CheckSourceViewModel
import app.fieldtick.ui.checksource.CheckRunScreen
import app.fieldtick.ui.checksource.CheckSourceDetailScreen
import app.fieldtick.ui.checksource.CheckSourceListScreen
import app.fieldtick.ui.doselog.DoseLogContent
import app.fieldtick.ui.doselog.DoseLogPort
import app.fieldtick.ui.doselog.DoseLogUiState
import app.fieldtick.ui.doselog.DoseLogViewModel
import app.fieldtick.ui.doselog.buildDoseReport
import app.fieldtick.ui.live.LiveFixtures
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Audit captures of the dose log and the check-source screens (no goldens): build/roborazzi-baseline/build/outputs/roborazzi/ra_*. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class RecordsAuditBase(private val tag: String, private val dark: Boolean, private val font: Float) {
    @get:Rule val rule = createComposeRule()

    private val zone = ZoneId.of("Europe/Prague")
    private val today = LocalDate.of(2026, 12, 26)
    private fun at(y: Int, m: Int, d: Int, h: Int = 12) = ZonedDateTime.of(y, m, d, h, 0, 0, 0, zone).toInstant().toEpochMilli()

    private class DosePort(val list: List<DoseSessionInput>) : DoseLogPort {
        val cfg = MutableStateFlow(DoseLogConfig(dayLevelMicroSv = 5.0))
        override val config: Flow<DoseLogConfig> = cfg
        override fun changes(): Flow<Int> = MutableStateFlow(0)
        override suspend fun inputs(zone: ZoneId) = list
        override suspend fun updateConfig(transform: (DoseLogConfig) -> DoseLogConfig) { cfg.value = transform(cfg.value) }
    }

    private class CsPort(val sourceList: List<CheckSourceRecord>, val runList: List<CheckRunRecord>) : CheckSourcePort {
        override val sources: Flow<List<CheckSourceRecord>> = MutableStateFlow(sourceList)
        override val allRuns: Flow<List<CheckRunRecord>> = MutableStateFlow(runList)
        override suspend fun source(id: Long) = sourceList.firstOrNull { it.id == id }
        override suspend fun runs(sourceId: Long) = runList.filter { it.sourceId == sourceId }
        override suspend fun addSource(name: String, note: String, halfLifeDays: Double?): Long? = null
        override suspend fun updateSource(id: Long, name: String, note: String, halfLifeDays: Double?) = true
        override suspend fun deleteSource(id: Long) = true
        override suspend fun saveRun(run: CheckRunRecord) = 1L
        override suspend fun deleteRun(id: Long) = true
        override suspend fun recentBackground(driver: String, key: String, simulated: Boolean): CheckRunRecord? = null
    }

    private fun run(id: Long, day: Int, net: Double) = CheckRunRecord(
        id = id, sourceId = 1, deviceDriver = "radiacode", deviceKey = "RC-110-000042", deviceModel = "RC-110", wallMs = at(2026, 11, day),
        sourceCps = net + 20, sourceCpsSigma = 1.2, sourceDurationMs = 240_000, backgroundCps = 20.0, backgroundCpsSigma = 0.6, backgroundDurationMs = 300_000,
        backgroundWallMs = at(2026, 11, day), netCps = net, netCpsSigma = 1.4, netDoseMicroSvH = net / 77.0, netDoseSigma = 0.02,
        stopReason = "TARGET_REACHED", targetRelativeUncertainty = 0.03,
    )

    private fun shot(name: String, content: @Composable () -> Unit) {
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, font)) {
                FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark, colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                    // The themed window background: without it the dark scheme's pale text sits on the white host window.
                    androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) { content() }
                }
            }
        }
        rule.waitForIdle(); Thread.sleep(300); rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/ra_${name}_$tag.png")
    }

    private fun doseState(empty: Boolean): DoseLogUiState {
        val inputs = if (empty) emptyList() else listOf(
            DoseSessionInput(1, "u1", "Jáchymov dump", at(2026, 12, 19, 9), at(2026, 12, 19, 13), 9.4, DoseSource.INTEGRATED),
            DoseSessionInput(2, "u2", "Příbram", at(2026, 12, 13, 10), at(2026, 12, 13, 12), 2.1, DoseSource.INTEGRATED),
            DoseSessionInput(3, "u3", "", at(2026, 11, 28, 9), at(2026, 11, 28, 15), 1.3, DoseSource.DEVICE),
        )
        val c = DoseLogConfig(dayLevelMicroSv = 5.0)
        return DoseLogUiState(loaded = true, config = c, report = buildDoseReport(inputs, c, zone, today), today = today, zone = zone)
    }

    @Test fun doseLog() = shot("dose_log") {
        DoseLogContent(doseState(false), remember { DoseLogViewModel(DosePort(emptyList()), { zone }, { today }) }, {}, PaddingValues())
    }

    @Test fun doseLogEmpty() = shot("dose_log_empty") {
        DoseLogContent(doseState(true), remember { DoseLogViewModel(DosePort(emptyList()), { zone }, { today }) }, {}, PaddingValues())
    }

    private val sources = listOf(
        CheckSourceRecord(id = 1, name = "Reference potassium salt, marked side", note = "bag in the left drawer", halfLifeDays = null, createdAtWallMs = at(2026, 10, 1)),
        CheckSourceRecord(id = 2, name = "Cs-137", note = "", halfLifeDays = 10_976.0, createdAtWallMs = at(2026, 10, 2)),
    )
    private val runs = listOf(run(1, 2, 48.0), run(2, 9, 47.1), run(3, 16, 49.5), run(4, 23, 41.0))

    @Test fun checkSourceList() = shot("check_list") {
        val vm = remember { CheckSourceViewModel(CsPort(sources, runs), MutableStateFlow(LiveFixtures.simulatorSurvey()), MutableStateFlow(UiPrefs()), { }, null) }
        val state by vm.state.collectAsState()
        CheckSourceListScreen(state, vm, {}, {})
    }

    @Test fun checkSourceListEmpty() = shot("check_list_empty") {
        val vm = remember { CheckSourceViewModel(CsPort(emptyList(), emptyList()), MutableStateFlow(LiveFixtures.simulatorSurvey()), MutableStateFlow(UiPrefs()), { }, null) }
        val state by vm.state.collectAsState()
        CheckSourceListScreen(state, vm, {}, {})
    }

    @Test fun checkSourceDetail() = shot("check_detail") {
        val vm = remember { CheckSourceViewModel(CsPort(sources, runs), MutableStateFlow(LiveFixtures.simulatorSurvey()), MutableStateFlow(UiPrefs()), { }, 1L) }
        val state by vm.state.collectAsState()
        state.detail?.let { CheckSourceDetailScreen(it, state, vm, {}, {}) }
    }

    @Test fun checkRunNoDetector() = shot("check_run_no_detector") {
        val vm = remember { CheckRunViewModel(CsPort(sources, runs), MutableStateFlow(app.fieldtick.engine.SurveyState()), MutableStateFlow(UiPrefs()), 1L) }
        CheckRunScreen(CheckRunUiState(loaded = true, source = sources[0]), vm, {}, {})
    }
}

@Config(sdk = [35], qualifiers = "cs-rCZ-w360dp-h2600dp-xhdpi")
class RecordsAuditCs20Dark : RecordsAuditBase("cs360_f20_dark", true, 2.0f)

@Config(sdk = [35], qualifiers = "sk-rSK-w360dp-h1800dp-xhdpi")
class RecordsAuditSk13 : RecordsAuditBase("sk360_f13", false, 1.3f)

@Config(sdk = [35], qualifiers = "w840dp-h1400dp-xhdpi")
class RecordsAuditTablet : RecordsAuditBase("en_tablet", false, 1.0f)
