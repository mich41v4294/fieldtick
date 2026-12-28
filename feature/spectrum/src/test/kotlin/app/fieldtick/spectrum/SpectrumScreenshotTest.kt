package app.fieldtick.spectrum

import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.signal.spectrum.SourceHint
import app.fieldtick.spectrum.plot.SpectrumPlotState
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Visual checks with realistic synthetic spectra. Record with
 * `./gradlew :feature:spectrum:testDebugUnitTest -Proborazzi.test.record=true`; images land in
 * build/outputs/roborazzi/. A curated, downscaled subset is committed under feature/spectrum/screenshots/.
 *
 * Tall virtual screens (h1400dp+) show the whole scrolling column in one image.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpectrumScreenshotTest {

    private val bg by lazy { series("bg", SyntheticSpectra.background(), "Background · 1 h") }

    @Test
    @Config(qualifiers = "w412dp-h1500dp-xhdpi")
    fun a_background_dark() {
        val s = series("bg-live", SyntheticSpectra.background(seed = 11), "Background · 1 h")
        val st = stateFor(s, view = SpectrumViewOptions(markers = setOf(Series.U238, Series.TH232, Series.K40)))
        shot("a_background_dark", TestTheme.DARK) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "w412dp-h1500dp-xhdpi")
    fun b_uraninite_light() {
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninite rock")
        val st = stateFor(s, background = bg)
        shot("b_uraninite_light", TestTheme.LIGHT) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "w412dp-h1500dp-xhdpi")
    fun c_monazite_rois_light() {
        val s = series("th", SyntheticSpectra.monazite(), "Monazite pebble")
        val st = stateFor(s, background = bg, view = SpectrumViewOptions(showRois = true, showBackground = false))
        shot("c_monazite_rois_light", TestTheme.LIGHT) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "w360dp-h1500dp-xhdpi")
    fun d_kfeldspar_dark() {
        val s = series("k", SyntheticSpectra.kFeldspar(), "K-feldspar")
        val st = stateFor(s, background = bg, view = SpectrumViewOptions(markers = setOf(Series.K40, Series.U238, Series.TH232)))
        shot("d_kfeldspar_dark_360", TestTheme.DARK) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "w412dp-h1500dp-xhdpi")
    fun e_cs137_zoom_crosshair_light() {
        val s = series("cs", SyntheticSpectra.cs137(), "Cs-137 check source")
        val st = stateFor(s, background = bg, view = SpectrumViewOptions(markers = setOf(Series.CS137, Series.U238), yScale = YScale.LINEAR, showBackground = false))
        shot("e_cs137_zoom_crosshair_light", TestTheme.LIGHT) {
            SpectrumScreen(st, SpectrumActions.None, plotState = SpectrumPlotState(450.0..850.0, 664.0))
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h1500dp-xhdpi")
    fun f_uraninite_subtracted_linear_light() {
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninite rock")
        val st = stateFor(s, background = bg, view = SpectrumViewOptions(subtractBackground = true, yScale = YScale.LINEAR, smooth = true))
        shot("f_uraninite_subtracted_linear_light", TestTheme.LIGHT) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "w412dp-h1500dp-xhdpi")
    fun g_compare_dark() {
        val s = series("th", SyntheticSpectra.monazite(), "Monazite pebble")
        val c = series("u", SyntheticSpectra.uraninite(), "Uraninite (Jáchymov)")
        val st = stateFor(s, background = bg, compare = c, view = SpectrumViewOptions(yUnit = YUnit.CPS_PER_KEV, showBackground = false, showPeaks = false, markers = setOf(Series.U238, Series.TH232)))
        shot("g_compare_dark", TestTheme.DARK) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "w412dp-h1500dp-xhdpi")
    fun h_low_count_light() {
        val s = series("low", SyntheticSpectra.lowCount(), "This spectrum")
        val st = stateFor(s, background = bg)
        shot("h_low_count_light", TestTheme.LIGHT) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xhdpi")
    fun i_empty_light() {
        shot("i_empty_light", TestTheme.LIGHT) { SpectrumScreen(SpectrumUiState(live = false, deviceLabel = "RC-110"), SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "w412dp-h1500dp-xhdpi")
    fun j_sunlight() {
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninite rock")
        val st = stateFor(s, background = bg, highContrast = true)
        shot("j_sunlight", TestTheme.SUNLIGHT) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "w360dp-h1800dp-xhdpi")
    fun k_large_font_360() {
        val s = series("th", SyntheticSpectra.monazite(), "Monazite pebble")
        val st = stateFor(s, background = bg)
        shot("k_large_font_360", TestTheme.LIGHT, fontScale = 1.5f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun l_landscape_dark() {
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninite rock")
        val st = stateFor(s, background = bg)
        shot("l_landscape_dark", TestTheme.DARK) { SpectrumScreen(st, SpectrumActions.None) }
    }

    private val snapshots = listOf(
        SnapshotItem("1", "Jáchymov dump: pitchblende vein", 1_766_496_300_000, 600.0, 913_456.0, SourceHint.URANIUM, HintConfidence.MEDIUM, isCompared = true),
        SnapshotItem("2", "Monazite pebble, Písek", 1_766_413_200_000, 612.0, 252_011.0, SourceHint.THORIUM, HintConfidence.HIGH),
        SnapshotItem("3", "Background · forest road", 1_766_406_000_000, 3600.0, 71_830.0, SourceHint.URANIUM_THORIUM, HintConfidence.HIGH, isBackground = true),
        SnapshotItem("4", "K-feldspar block", 1_766_320_000_000, 1800.0, 68_300.0, SourceHint.POTASSIUM, HintConfidence.LOW, device = "RC-103"),
        SnapshotItem("5", "Quick check", 1_766_310_000_000, 25.0, 487.0, SourceHint.NONE, HintConfidence.INSUFFICIENT),
    )

    @Test
    @Config(qualifiers = "w412dp-h915dp-xhdpi")
    fun m_snapshot_list_light() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Prague"))
        shot("m_snapshot_list_light", TestTheme.LIGHT) { SpectrumListScreen(SpectrumListUiState(snapshots), SpectrumListActions.None) }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xhdpi")
    fun n_snapshot_list_dark_360() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Prague"))
        shot("n_snapshot_list_dark_360", TestTheme.DARK) { SpectrumListScreen(SpectrumListUiState(snapshots), SpectrumListActions.None) }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xhdpi")
    fun o_snapshot_list_empty_dark() {
        shot("o_snapshot_list_empty_dark", TestTheme.DARK) { SpectrumListScreen(SpectrumListUiState(), SpectrumListActions.None) }
    }

    // ---- Czech locale: the translations must fit as well as the English texts ----------------------

    @Test
    @Config(qualifiers = "cs-w412dp-h1500dp-xhdpi")
    fun q_uraninite_light_cs() {
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninit")
        val st = stateFor(s, background = bg)
        shot("q_uraninite_light_cs", TestTheme.LIGHT) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-w360dp-h1800dp-xhdpi")
    fun r_low_count_light_cs_360() {
        val s = series("low", SyntheticSpectra.lowCount(), "Toto spektrum")
        val st = stateFor(s)
        shot("r_low_count_light_cs_360", TestTheme.LIGHT) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-w360dp-h800dp-xhdpi")
    fun s_snapshot_list_dark_cs_360() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Prague"))
        shot("s_snapshot_list_dark_cs_360", TestTheme.DARK) { SpectrumListScreen(SpectrumListUiState(snapshots), SpectrumListActions.None) }
    }

    @Test
    @Config(qualifiers = "sk-w360dp-h1800dp-xhdpi")
    fun t_kfeldspar_dark_sk_360() {
        val s = series("k", SyntheticSpectra.kFeldspar(), "K-živec")
        val st = stateFor(s, background = bg, view = SpectrumViewOptions(markers = setOf(Series.K40, Series.U238, Series.TH232)))
        shot("t_kfeldspar_dark_sk_360", TestTheme.DARK) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xhdpi")
    fun p_save_dialog_light() {
        shot("p_save_dialog_light", TestTheme.LIGHT) { SaveSnapshotDialog("Spectrum 23 Dec 14:05", {}, { _, _ -> }) }
    }

    // ---- Saved snapshot (read-only: back icon, "saved …" subtitle, export only) ----------------------

    @Test
    @Config(qualifiers = "w412dp-h1500dp-xhdpi")
    fun u_snapshot_light() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Prague"))
        val s = series("snap", SyntheticSpectra.monazite(), "Monazite pebble, Písek")
        val st = stateFor(s, background = bg).copy(live = false, mode = SpectrumMode.SNAPSHOT, snapshotWallMs = 1_766_413_200_000, deviceLabel = "RC-110 · RC-110-001234", snapshotName = "Monazite pebble, Písek")
        shot("u_snapshot_light", TestTheme.LIGHT) { SpectrumScreen(st, SpectrumActions.None, onBack = {}) }
    }

    @Test
    @Config(qualifiers = "cs-w360dp-h1600dp-xhdpi")
    fun v_snapshot_dark_cs_360() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Prague"))
        val s = series("snap", SyntheticSpectra.uraninite(), "Uraninit, Jáchymov")
        val st = stateFor(s, background = bg).copy(live = false, mode = SpectrumMode.SNAPSHOT, snapshotWallMs = 1_766_413_200_000, snapshotName = "Uraninit, Jáchymov")
        shot("v_snapshot_dark_cs_360", TestTheme.DARK) { SpectrumScreen(st, SpectrumActions.None, onBack = {}) }
    }

    // ---- Total energy tile: "with background" while the plot shows the net spectrum, longest (Slovak) labels at 360 dp ----

    @Test
    @Config(qualifiers = "sk-w360dp-h1000dp-xhdpi")
    fun w_total_energy_net_view_sk_360() {
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninit")
        val st = stateFor(s, background = bg, view = SpectrumViewOptions(subtractBackground = true, yScale = YScale.LINEAR))
        shot("w_total_energy_net_view_sk_360", TestTheme.LIGHT) { SpectrumScreen(st, SpectrumActions.None) }
    }
}
