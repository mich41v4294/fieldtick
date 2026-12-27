package app.fieldtick.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.alarms.ActiveAlarm
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.alarms.DeviceAlarmKind
import app.fieldtick.engine.android.ResourceEngineTexts
import app.fieldtick.model.AlarmLevel
import app.fieldtick.ui.records.SpectrumLabels
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/** The engine's user-visible texts follow the app locale (en / cs / sk). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ResourceEngineTextsTest {
    private val texts get() = ResourceEngineTexts(ApplicationProvider.getApplicationContext())

    private fun alarm(kind: AlarmKind, level: AlarmLevel, value: Double?, threshold: Double? = null, device: DeviceAlarmKind? = null) =
        ActiveAlarm(kind, level, value, threshold, 0, 0, false, device)

    @Test
    fun doseRateAlarmFollowsTheChosenUnit() {
        val t = ResourceEngineTexts(ApplicationProvider.getApplicationContext()) { app.fieldtick.model.DoseRateUnit.MICRO_R_H }
        assertThat(t.alarmText(alarm(AlarmKind.DOSE_RATE, AlarmLevel.WARNING, 12.4, 10.0))).isEqualTo("Dose rate 1.24\u00A0mR/h (limit\u00A01.00\u00A0mR/h)")
        assertThat(t.alarmTitle(AlarmLevel.CONNECTION_LOST)).isEqualTo("FieldTick: connection lost")
    }

    @Test
    fun english() {
        val t = texts
        assertThat(t.alarmText(alarm(AlarmKind.DOSE_RATE, AlarmLevel.WARNING, 12.4, 10.0))).isEqualTo("Dose rate 12.4\u00A0\u03BCSv/h (limit\u00A010.0\u00A0\u03BCSv/h)")
        assertThat(t.alarmText(alarm(AlarmKind.RELATIVE, AlarmLevel.NOTICE, 3.46))).isEqualTo("Interesting: ×3.5 background")
        // Values stay with their units on the watch's narrow alarm card (no-break spaces).
        assertThat(t.alarmText(alarm(AlarmKind.DOSE_RATE, AlarmLevel.WARNING, 12.4, 10.0))).doesNotContainMatch("\\d \\S|limit \\d")
        assertThat(t.alarmText(alarm(AlarmKind.CONNECTION, AlarmLevel.CONNECTION_LOST, 16.0))).isEqualTo("Detector connection lost")
        assertThat(t.alarmText(alarm(AlarmKind.DEVICE_DOSE_RATE, AlarmLevel.NOTICE, null, device = DeviceAlarmKind.DOSE_RATE_ALARM1)))
            .isEqualTo("Detector dose-rate alarm, level 1")
        assertThat(t.alarmTitle(AlarmLevel.DANGER)).isEqualTo("FieldTick: HIGH ALARM")
        assertThat(t.backToNormal()).isEqualTo("Back to normal")
        // The English rock note is what older builds stored (discard matching relies on it).
        assertThat(t.rockFindNote()).isEqualTo(EnglishEngineTexts.ROCK_FIND_NOTE)
    }

    @Test
    @Config(qualifiers = "cs")
    fun czechUsesCommaDecimalsAndCzechWords() {
        val t = texts
        assertThat(t.alarmText(alarm(AlarmKind.DOSE_RATE, AlarmLevel.NOTICE, 1.46, 1.0))).isEqualTo("Dávkový příkon 1,46\u00A0\u03BCSv/h (limit\u00A01,00\u00A0\u03BCSv/h)")
        assertThat(t.alarmText(alarm(AlarmKind.HOTSPOT, AlarmLevel.NOTICE, 4.25))).isEqualTo("Anomálie 4,3\u00A0σ")
        assertThat(t.alarmTitle(AlarmLevel.WARNING)).isEqualTo("FieldTick: varování")
        assertThat(t.backToNormal()).isEqualTo("Opět v normě")
        assertThat(t.findNoteFromWatch()).isEqualTo("Označeno z hodinek")
        assertThat(t.rockSpectrumName(rockOnly = true)).isEqualTo("Měření kamene")
    }

    @Test
    @Config(qualifiers = "sk")
    fun slovak() {
        val t = texts
        assertThat(t.alarmText(alarm(AlarmKind.SESSION_DOSE, AlarmLevel.WARNING, 10.2))).isEqualTo("Dávka za meranie 10,2\u00A0\u03BCSv")
        assertThat(t.backToNormal()).isEqualTo("Opäť v norme")
        assertThat(t.rockNotSaved("disk")).isEqualTo("Neuložené: disk")
    }

    @Test
    fun numbersUseTheLocaleSeparator() {
        assertThat(ResourceEngineTexts.number(0.25, Locale.ENGLISH)).isEqualTo("0.25")
        assertThat(ResourceEngineTexts.number(0.25, Locale.forLanguageTag("cs"))).isEqualTo("0,25")
        assertThat(ResourceEngineTexts.number(1234.0, Locale.forLanguageTag("sk"))).isEqualTo("1234")
    }

    @Test
    @Config(qualifiers = "cs")
    fun snapshotNamesUseTheLocalisedDatePattern() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val labels = SpectrumLabels(
            snapshotPrefix = ctx.getString(app.fieldtick.R.string.rec_spectrum_prefix),
            locale = Locale.forLanguageTag("cs"),
            datePattern = ctx.getString(app.fieldtick.R.string.rec_spectrum_name_pattern),
        )
        val wall = java.time.ZonedDateTime.of(2026, 12, 23, 14, 5, 0, 0, java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val name = app.fieldtick.ui.records.SpectrumSeriesFactory.defaultName(labels, wall, java.time.ZoneOffset.UTC)
        assertThat(name).isEqualTo("Spektrum 23. 12. 14:05")
    }

    @Test
    @Config(qualifiers = "sk")
    fun slovakSnapshotNamesAreNumericToo() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val labels = SpectrumLabels(
            snapshotPrefix = ctx.getString(app.fieldtick.R.string.rec_spectrum_prefix),
            locale = Locale.forLanguageTag("sk"),
            datePattern = ctx.getString(app.fieldtick.R.string.rec_spectrum_name_pattern),
        )
        val wall = java.time.ZonedDateTime.of(2026, 12, 23, 15, 49, 0, 0, java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        assertThat(app.fieldtick.ui.records.SpectrumSeriesFactory.defaultName(labels, wall, java.time.ZoneOffset.UTC)).isEqualTo("Spektrum 23. 12. 15:49")
    }
}
