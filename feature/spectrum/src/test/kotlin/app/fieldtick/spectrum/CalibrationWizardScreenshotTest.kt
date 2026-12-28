package app.fieldtick.spectrum

import app.fieldtick.signal.calibration.FitDegree
import app.fieldtick.signal.calibration.FitWarning
import app.fieldtick.signal.calibration.PeakNote
import app.fieldtick.signal.calibration.ReferenceSource
import app.fieldtick.spectrum.calibration.CalPeakUi
import app.fieldtick.spectrum.calibration.CalSourceUi
import app.fieldtick.spectrum.calibration.CalibrationActions
import app.fieldtick.spectrum.calibration.CalibrationPage
import app.fieldtick.spectrum.calibration.CalibrationUiState
import app.fieldtick.spectrum.calibration.CalibrationWizardScreen
import app.fieldtick.spectrum.calibration.CaptureUi
import app.fieldtick.spectrum.calibration.CurrentCalibrationUi
import app.fieldtick.spectrum.calibration.DeviceWriteUi
import app.fieldtick.spectrum.calibration.DriftUi
import app.fieldtick.spectrum.calibration.FitUi
import app.fieldtick.spectrum.calibration.HistoryItemUi
import app.fieldtick.spectrum.calibration.HistoryOrigin
import app.fieldtick.spectrum.calibration.ResidualUi
import app.fieldtick.spectrum.calibration.WriteDialog
import app.fieldtick.spectrum.calibration.WriteProblem
import app.fieldtick.spectrum.calibration.WriteResult
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Visual checks of every step of the energy calibration wizard (local only; images land in build/outputs/roborazzi/). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalibrationWizardScreenshotTest {

    /** Animations off (progress bars would otherwise keep the compose clock busy for ever). */
    @Before
    fun noAnimations() {
        android.provider.Settings.Global.putFloat(
            androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>().contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f,
        )
    }

    private val t0 = 1_766_570_400_000L
    private val counts by lazy { SyntheticSpectra.monazite().counts }

    private fun base() = CalibrationUiState(
        deviceLabel = "RC-110", connected = true,
        sources = ReferenceSource.entries.map { CalSourceUi(it, selected = it == ReferenceSource.TH232 || it == ReferenceSource.K40, captured = it == ReferenceSource.TH232) },
        selectedCount = 4,
        current = CurrentCalibrationUi(2, listOf(0.42, 2.9981, 0.0), t0, 4, 1.37),
        canUndo = true,
        oldCoefficients = listOf(0.42, 2.9981, 0.0),
        device = DeviceWriteUi(supported = true, original = listOf(0.0, 3.0, 0.0), deviceCoefficients = listOf(0.42, 2.9981, 0.0)),
    )

    private fun peaks() = listOf(
        CalPeakUi(238.6, "Pb-212", ReferenceSource.TH232, 79.0, 79.6, 0.21, 48.0, true, null, false),
        CalPeakUi(583.2, "Tl-208", ReferenceSource.TH232, 194.0, 195.1, 0.45, 21.0, true, null, false),
        CalPeakUi(911.2, "Ac-228", ReferenceSource.TH232, 303.0, 306.0, 1.2, 5.0, false, PeakNote.CROWDED, false),
        CalPeakUi(2614.5, "Tl-208", ReferenceSource.TH232, 871.0, 869.8, 0.9, 12.0, true, PeakNote.WEAK, false),
        CalPeakUi(1460.8, "K-40", ReferenceSource.K40, null, null, null, null, false, PeakNote.NOT_FOUND, false),
    )

    private fun fit(warn: Set<FitWarning> = emptySet()) = FitUi(
        FitDegree.LINEAR, listOf(0.61, 3.0112, 0.0), listOf(0.34, 0.0007, 0.0),
        listOf(
            ResidualUi("Pb-212", 238.6, 79.6, 0.31, 0.9), ResidualUi("Tl-208", 583.2, 195.1, -0.42, 1.1),
            ResidualUi("Tl-208", 2614.5, 869.8, 0.12, 0.4),
        ),
        1.1, 0.34, 1, warn,
    )

    private fun st(s: CalibrationUiState, name: String, theme: TestTheme = TestTheme.LIGHT, fs: Float? = null) =
        shot(name, theme, fs) { CalibrationWizardScreen(s, CalibrationActions.None) }

    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi")
    fun sources_light() = st(base().copy(drift = DriftUi(measuredKeV = 662.9, offsetKeV = 1.2, sigmaKeV = 0.4, log = listOf(t0 to 1.2, t0 - 86_400_000 to 0.4))), "cal_1_sources_light")

    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi")
    fun sources_dark_empty() = st(
        CalibrationUiState(deviceLabel = "RC-110", connected = true, drift = DriftUi(noPeak = true)), "cal_1_sources_dark_fresh", TestTheme.DARK,
    )

    @Test @Config(qualifiers = "w360dp-h900dp-xhdpi")
    fun disconnected() = st(CalibrationUiState(), "cal_0_disconnected")

    @Test @Config(qualifiers = "w360dp-h900dp-xhdpi")
    fun measure_running() = st(
        base().copy(page = CalibrationPage.MEASURE, capture = CaptureUi(ReferenceSource.TH232, 1, 2, true, 754.0, 83_211, 912, 0.45f, false, false, 1024)),
        "cal_2_measure_running",
    )

    @Test @Config(qualifiers = "w360dp-h900dp-xhdpi")
    fun measure_ready_dark() = st(
        base().copy(page = CalibrationPage.MEASURE, capture = CaptureUi(ReferenceSource.TH232, 1, 2, true, 1254.0, 183_211, 2912, 1f, true, true, 1024)),
        "cal_2_measure_ready_dark", TestTheme.DARK,
    )

    @Test @Config(qualifiers = "w360dp-h900dp-xhdpi")
    fun measure_idle() = st(
        base().copy(page = CalibrationPage.MEASURE, capture = CaptureUi(ReferenceSource.K40, 2, 2, false, 0.0, 0, 0, 0f, false, false, 1024)),
        "cal_2_measure_idle",
    )

    @Test @Config(qualifiers = "w360dp-h900dp-xhdpi")
    fun measure_channels_changed() = st(
        base().copy(page = CalibrationPage.MEASURE, capture = CaptureUi(ReferenceSource.TH232, 2, 2, true, 600.0, 9000, 100, 0.2f, false, false, 1024, 512, 1)),
        "cal_2_measure_channels_changed",
    )

    @Test @Config(qualifiers = "w360dp-h1500dp-xhdpi")
    fun peaks_light() = st(
        base().copy(page = CalibrationPage.PEAKS, peaks = peaks(), selectedPeak = 583.2, chartCounts = counts, chartSources = listOf(ReferenceSource.TH232, ReferenceSource.K40), selectedCount = 3),
        "cal_3_peaks_light",
    )

    @Test @Config(qualifiers = "w360dp-h1500dp-xhdpi")
    fun peaks_dark_sk_scale() = st(
        base().copy(page = CalibrationPage.PEAKS, peaks = peaks(), chartCounts = counts, selectedCount = 1), "cal_3_peaks_dark_fs13", TestTheme.DARK, 1.3f,
    )

    @Test @Config(qualifiers = "w360dp-h2200dp-xhdpi")
    fun fit_good_light() = st(
        base().copy(page = CalibrationPage.FIT, peaks = peaks(), chartCounts = counts, fit = fit(), canQuadratic = false),
        "cal_4_fit_good_light",
    )

    @Test @Config(qualifiers = "w360dp-h2400dp-xhdpi")
    fun fit_warn_dark() = st(
        base().copy(
            page = CalibrationPage.FIT, peaks = peaks(), chartCounts = counts, canQuadratic = true,
            fit = fit(setOf(FitWarning.NARROW_RANGE, FitWarning.LARGE_RESIDUAL, FitWarning.NOT_MONOTONIC)),
            device = DeviceWriteUi(supported = true, problem = WriteProblem.POOR_FIT, original = listOf(0.0, 3.0, 0.0), result = WriteResult.MISMATCH),
            saveFailed = true,
        ),
        "cal_4_fit_warn_dark", TestTheme.DARK,
    )

    @Test @Config(qualifiers = "w360dp-h2400dp-xhdpi")
    fun fit_written_fs13() = st(
        base().copy(page = CalibrationPage.FIT, peaks = peaks(), chartCounts = counts, fit = fit(), device = DeviceWriteUi(supported = true, original = listOf(0.0, 3.0, 0.0), result = WriteResult.WRITTEN)),
        "cal_4_fit_written_fs13", TestTheme.LIGHT, 1.3f,
    )

    @Test @Config(qualifiers = "w360dp-h900dp-xhdpi")
    fun fit_need_more() = st(base().copy(page = CalibrationPage.FIT, fit = null), "cal_4_fit_need_more")

    @Test @Config(qualifiers = "w360dp-h900dp-xhdpi")
    fun dialog_write() = st(
        base().copy(page = CalibrationPage.FIT, peaks = peaks(), fit = fit(), device = DeviceWriteUi(supported = true, deviceCoefficients = listOf(0.42, 2.9981, 0.0), dialog = WriteDialog.WRITE)),
        "cal_5_dialog_write",
    )

    @Test @Config(qualifiers = "w360dp-h900dp-xhdpi")
    fun dialog_restore_dark() = st(
        base().copy(page = CalibrationPage.FIT, peaks = peaks(), fit = fit(), device = DeviceWriteUi(supported = true, original = listOf(0.0, 3.0, 0.0), dialog = WriteDialog.RESTORE)),
        "cal_5_dialog_restore_dark", TestTheme.DARK,
    )

    @Test @Config(qualifiers = "w360dp-h900dp-xhdpi")
    fun dialog_poor() = st(base().copy(page = CalibrationPage.FIT, peaks = peaks(), fit = fit(setOf(FitWarning.HIGH_CHI2)), confirmPoorApply = true), "cal_5_dialog_poor")

    @Test @Config(qualifiers = "w360dp-h1000dp-xhdpi")
    fun history_light() = st(
        base().copy(
            page = CalibrationPage.HISTORY,
            history = listOf(
                HistoryItemUi("a", 1, t0 - 864_000_000, HistoryOrigin.APP, 4, 1.37, listOf(0.42, 2.9981, 0.0), false),
                HistoryItemUi("b", 2, t0 - 400_000_000, HistoryOrigin.DEVICE_WRITE, 5, 0.81, listOf(0.61, 3.0112, 0.0), false),
                HistoryItemUi("c", 3, t0, HistoryOrigin.DEVICE_RESTORE, 0, 0.0, listOf(0.0, 3.0, 0.0), true),
            ),
        ),
        "cal_6_history_light",
    )

    @Test @Config(qualifiers = "w360dp-h600dp-xhdpi")
    fun history_empty_dark() = st(CalibrationUiState(page = CalibrationPage.HISTORY, connected = true), "cal_6_history_empty_dark", TestTheme.DARK)

    @Test @Config(qualifiers = "sk-w360dp-h1100dp-xhdpi")
    fun sources_sk_fs16() = st(base().copy(drift = DriftUi(drifted = true, measuredKeV = 662.9, offsetKeV = 9.2, sigmaKeV = 0.4)), "cal_1_sources_sk_fs16", TestTheme.LIGHT, 1.6f)

    @Test @Config(qualifiers = "w360dp-h900dp-xhdpi")
    fun measure_link_lost() = st(
        base().copy(
            connected = false, linkLost = true, page = CalibrationPage.MEASURE,
            capture = CaptureUi(ReferenceSource.TH232, 1, 2, true, 754.0, 83_211, 912, 0.45f, false, false, 1024, paused = true),
        ),
        "cal_7_measure_link_lost",
    )

    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi")
    fun peaks_other_unit_dark() = st(
        base().copy(page = CalibrationPage.PEAKS, peaks = peaks(), chartCounts = counts, otherUnit = "RC-110 · RC-110-000999"),
        "cal_7_peaks_other_unit_dark", TestTheme.DARK,
    )

    @Test @Config(qualifiers = "w360dp-h2400dp-xhdpi")
    fun fit_write_unconfirmed() = st(
        base().copy(
            connected = false, linkLost = true, page = CalibrationPage.FIT, peaks = peaks(), chartCounts = counts, fit = fit(),
            device = DeviceWriteUi(supported = true, problem = WriteProblem.DISCONNECTED, original = listOf(0.0, 3.0, 0.0), result = WriteResult.UNCONFIRMED),
        ),
        "cal_7_fit_write_unconfirmed",
    )

    @Test @Config(qualifiers = "cs-w360dp-h900dp-xhdpi")
    fun measure_resumed_cs() = st(
        base().copy(
            page = CalibrationPage.MEASURE, resumedFromMs = t0,
            capture = CaptureUi(ReferenceSource.TH232, 1, 2, true, 1254.0, 183_211, 2912, 0.7f, false, true, 1024),
        ),
        "cal_7_measure_resumed_cs",
    )
}
