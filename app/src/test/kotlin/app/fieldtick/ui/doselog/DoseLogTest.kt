package app.fieldtick.ui.doselog

import app.fieldtick.data.doselog.DoseSessionInput
import app.fieldtick.data.doselog.DoseSource
import app.fieldtick.model.DoseLogConfig
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class DoseLogFormatTest {
    private val en = Locale.US
    private val cs = Locale("cs", "CZ")

    @Test fun unitsScaleWithTheValue() {
        assertThat(DoseLogFormat.doseText(0.0, en)).isEqualTo("0\u00A0\u03BCSv")
        assertThat(DoseLogFormat.doseText(0.004, en)).isEqualTo("0.004\u00A0\u03BCSv")
        assertThat(DoseLogFormat.doseText(0.35, en)).isEqualTo("0.35\u00A0\u03BCSv")
        assertThat(DoseLogFormat.doseText(12.34, en)).isEqualTo("12.3\u00A0\u03BCSv")
        assertThat(DoseLogFormat.doseText(456.7, en)).isEqualTo("457\u00A0\u03BCSv")
        // 999.5 must not read "1000 µSv": it moves up to mSv like everywhere else.
        assertThat(DoseLogFormat.doseText(999.4, en)).isEqualTo("999\u00A0\u03BCSv")
        assertThat(DoseLogFormat.doseText(999.5, en)).isEqualTo("1.00\u00A0mSv")
        assertThat(DoseLogFormat.doseText(1_234.0, en)).isEqualTo("1.23\u00A0mSv")
        assertThat(DoseLogFormat.doseText(25_000.0, en)).isEqualTo("25.0\u00A0mSv")
    }

    @Test fun decimalCommaAndBrokenValues() {
        assertThat(DoseLogFormat.doseText(12.34, cs)).isEqualTo("12,3\u00A0\u03BCSv")
        assertThat(DoseLogFormat.doseText(Double.NaN, en)).isEqualTo("0\u00A0\u03BCSv")
        assertThat(DoseLogFormat.doseText(-3.0, en)).isEqualTo("0\u00A0\u03BCSv")
    }

    @Test fun editableValueRoundTrips() {
        assertThat(DoseLogFormat.editable(0.1, en)).isEqualTo("0.1")
        assertThat(DoseLogFormat.editable(0.1, cs)).isEqualTo("0,1")
        assertThat(DoseLogFormat.editable(0.0, en)).isEmpty()
    }

    @Test fun wholeDaysForThePluralString() {
        assertThat(DoseLogFormat.wholeDays(0.4)).isNull()
        assertThat(DoseLogFormat.wholeDays(0.5)).isEqualTo(1)
        assertThat(DoseLogFormat.wholeDays(12.4)).isEqualTo(12)
        assertThat(DoseLogFormat.wholeDays(Double.NaN)).isNull()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DoseLogViewModelTest {
    private val zone = ZoneId.of("Europe/Prague")
    private val today = LocalDate.of(2026, 12, 26)
    private fun at(y: Int, m: Int, d: Int, h: Int = 12) = ZonedDateTime.of(y, m, d, h, 0, 0, 0, zone).toInstant().toEpochMilli()

    private class FakePort(val list: List<DoseSessionInput>) : DoseLogPort {
        val cfg = MutableStateFlow(DoseLogConfig())
        override val config: Flow<DoseLogConfig> = cfg
        override fun changes(): Flow<Int> = MutableStateFlow(0)
        override suspend fun inputs(zone: ZoneId) = list
        override suspend fun updateConfig(transform: (DoseLogConfig) -> DoseLogConfig) { cfg.value = transform(cfg.value) }
    }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun s(id: Long, start: Long, dose: Double, imported: Boolean = false) =
        DoseSessionInput(id, "u$id", "", start, start + 3_600_000, dose, DoseSource.INTEGRATED, imported = imported)

    @Test fun reportFollowsTheConfig() = runBlocking<Unit> {
        val port = FakePort(listOf(s(1, at(2026, 12, 26, 9), 2.0), s(2, at(2026, 12, 26, 11), 5.0, imported = true), s(3, at(2026, 3, 1), 7.0)))
        val vm = DoseLogViewModel(port, { zone }, { today })
        val first = withTimeout(5_000) { vm.state.first { it.loaded } }
        assertThat(first.report!!.today).isWithin(1e-9).of(2.0)
        assertThat(first.report!!.sinceStart).isWithin(1e-9).of(9.0)

        vm.setIncludeImported(true)
        val withImported = withTimeout(5_000) { vm.state.first { it.config.includeImported && it.report?.today == 7.0 } }
        assertThat(withImported.report!!.sinceStart).isWithin(1e-9).of(14.0)

        vm.setStartDate(LocalDate.of(2026, 12, 1))
        val clipped = withTimeout(5_000) { vm.state.first { it.config.startDate == "2026-12-01" && it.report?.sinceStart == 7.0 } }
        assertThat(clipped.report!!.sessionsCounted).isEqualTo(2)

        vm.setStartDate(null)
        withTimeout(5_000) { vm.state.first { it.config.startDate.isEmpty() && it.report?.sinceStart == 14.0 } }
    }

    @Test fun levelsAreNeverNegative() = runBlocking<Unit> {
        val port = FakePort(emptyList())
        val vm = DoseLogViewModel(port, { zone }, { today })
        vm.setDayLevel(-5.0)
        vm.setMonthLevel(250.0)
        withTimeout(5_000) { vm.state.first { it.config.monthLevelMicroSv == 250.0 } }
        assertThat(port.cfg.value.dayLevelMicroSv).isEqualTo(0.0)
    }

    @Test fun badStartDateInSettingsIsIgnored() {
        val r = buildDoseReport(emptyList(), DoseLogConfig(startDate = "garbage"), zone, today)
        assertThat(r.startDate).isNull()
    }
}
