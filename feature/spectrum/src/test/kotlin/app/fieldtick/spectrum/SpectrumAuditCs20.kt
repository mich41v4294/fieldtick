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
class SpectrumAuditCs20 {

    private val bg by lazy { series("bg", SyntheticSpectra.background(), "Background · 1 h") }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun a_background_dark() {
        val s = series("bg-live", SyntheticSpectra.background(seed = 11), "Background · 1 h")
        val st = stateFor(s, view = SpectrumViewOptions(markers = setOf(Series.U238, Series.TH232, Series.K40)))
        shot("sa20_a_background_dark", TestTheme.DARK, 2.0f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun b_uraninite_light() {
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninite rock")
        val st = stateFor(s, background = bg)
        shot("sa20_b_uraninite_light", TestTheme.LIGHT, 2.0f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun c_monazite_rois_light() {
        val s = series("th", SyntheticSpectra.monazite(), "Monazite pebble")
        val st = stateFor(s, background = bg, view = SpectrumViewOptions(showRois = true, showBackground = false))
        shot("sa20_c_monazite_rois_light", TestTheme.LIGHT, 2.0f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun d_kfeldspar_dark() {
        val s = series("k", SyntheticSpectra.kFeldspar(), "K-feldspar")
        val st = stateFor(s, background = bg, view = SpectrumViewOptions(markers = setOf(Series.K40, Series.U238, Series.TH232)))
        shot("sa20_d_kfeldspar_dark_360", TestTheme.DARK, 2.0f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun e_cs137_zoom_crosshair_light() {
        val s = series("cs", SyntheticSpectra.cs137(), "Cs-137 check source")
        val st = stateFor(s, background = bg, view = SpectrumViewOptions(markers = setOf(Series.CS137, Series.U238), yScale = YScale.LINEAR, showBackground = false))
        shot("sa20_e_cs137_zoom_crosshair_light", TestTheme.LIGHT, 2.0f) {
            SpectrumScreen(st, SpectrumActions.None, plotState = SpectrumPlotState(450.0..850.0, 664.0))
        }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun f_uraninite_subtracted_linear_light() {
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninite rock")
        val st = stateFor(s, background = bg, view = SpectrumViewOptions(subtractBackground = true, yScale = YScale.LINEAR, smooth = true))
        shot("sa20_f_uraninite_subtracted_linear_light", TestTheme.LIGHT, 2.0f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun g_compare_dark() {
        val s = series("th", SyntheticSpectra.monazite(), "Monazite pebble")
        val c = series("u", SyntheticSpectra.uraninite(), "Uraninite (Jáchymov)")
        val st = stateFor(s, background = bg, compare = c, view = SpectrumViewOptions(yUnit = YUnit.CPS_PER_KEV, showBackground = false, showPeaks = false, markers = setOf(Series.U238, Series.TH232)))
        shot("sa20_g_compare_dark", TestTheme.DARK, 2.0f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun h_low_count_light() {
        val s = series("low", SyntheticSpectra.lowCount(), "This spectrum")
        val st = stateFor(s, background = bg)
        shot("sa20_h_low_count_light", TestTheme.LIGHT, 2.0f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun i_empty_light() {
        shot("sa20_i_empty_light", TestTheme.LIGHT, 2.0f) { SpectrumScreen(SpectrumUiState(live = false, deviceLabel = "RC-110"), SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun j_sunlight() {
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninite rock")
        val st = stateFor(s, background = bg, highContrast = true)
        shot("sa20_j_sunlight", TestTheme.SUNLIGHT, 2.0f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun k_large_font_360() {
        val s = series("th", SyntheticSpectra.monazite(), "Monazite pebble")
        val st = stateFor(s, background = bg)
        shot("sa20_k_large_font_360", TestTheme.LIGHT, fontScale = 1.5f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun l_landscape_dark() {
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninite rock")
        val st = stateFor(s, background = bg)
        shot("sa20_l_landscape_dark", TestTheme.DARK, 2.0f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    private val snapshots = listOf(
        SnapshotItem("1", "Jáchymov dump: pitchblende vein", 1_766_496_300_000, 600.0, 913_456.0, SourceHint.URANIUM, HintConfidence.MEDIUM, isCompared = true),
        SnapshotItem("2", "Monazite pebble, Písek", 1_766_413_200_000, 612.0, 252_011.0, SourceHint.THORIUM, HintConfidence.HIGH),
        SnapshotItem("3", "Background · forest road", 1_766_406_000_000, 3600.0, 71_830.0, SourceHint.URANIUM_THORIUM, HintConfidence.HIGH, isBackground = true),
        SnapshotItem("4", "K-feldspar block", 1_766_320_000_000, 1800.0, 68_300.0, SourceHint.POTASSIUM, HintConfidence.LOW, device = "RC-103"),
        SnapshotItem("5", "Quick check", 1_766_310_000_000, 25.0, 487.0, SourceHint.NONE, HintConfidence.INSUFFICIENT),
    )

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun m_snapshot_list_light() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Prague"))
        shot("sa20_m_snapshot_list_light", TestTheme.LIGHT, 2.0f) { SpectrumListScreen(SpectrumListUiState(snapshots), SpectrumListActions.None) }
    }

    // The English counterpart of s_snapshot_list_dark_cs_360 (the two used to be byte-identical Czech renders).
    @Test
    @Config(qualifiers = "w360dp-h3600dp-xhdpi")
    fun n_snapshot_list_dark_360() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Prague"))
        shot("sa20_n_snapshot_list_dark_360", TestTheme.DARK, 2.0f) { SpectrumListScreen(SpectrumListUiState(snapshots), SpectrumListActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun o_snapshot_list_empty_dark() {
        shot("sa20_o_snapshot_list_empty_dark", TestTheme.DARK, 2.0f) { SpectrumListScreen(SpectrumListUiState(), SpectrumListActions.None) }
    }

    // ---- Czech locale: the translations must fit as well as the English texts ----------------------

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun q_uraninite_light_cs() {
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninit")
        val st = stateFor(s, background = bg)
        shot("sa20_q_uraninite_light_cs", TestTheme.LIGHT, 2.0f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun r_low_count_light_cs_360() {
        val s = series("low", SyntheticSpectra.lowCount(), "Toto spektrum")
        val st = stateFor(s)
        shot("sa20_r_low_count_light_cs_360", TestTheme.LIGHT, 2.0f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun s_snapshot_list_dark_cs_360() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Prague"))
        shot("sa20_s_snapshot_list_dark_cs_360", TestTheme.DARK, 2.0f) { SpectrumListScreen(SpectrumListUiState(snapshots), SpectrumListActions.None) }
    }

    @Test
    @Config(qualifiers = "sk-rSK-w360dp-h3600dp-xhdpi")
    fun t_kfeldspar_dark_sk_360() {
        val s = series("k", SyntheticSpectra.kFeldspar(), "K-živec")
        val st = stateFor(s, background = bg, view = SpectrumViewOptions(markers = setOf(Series.K40, Series.U238, Series.TH232)))
        shot("sa20_t_kfeldspar_dark_sk_360", TestTheme.DARK, 2.0f) { SpectrumScreen(st, SpectrumActions.None) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun p_save_dialog_light() {
        shot("sa20_p_save_dialog_light", TestTheme.LIGHT, 2.0f) { SaveSnapshotDialog(fixtureSnapshotName(), {}, { _, _ -> }) }
    }

    // ---- Saved snapshot (read-only: back icon, "saved …" subtitle, export only) ----------------------

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun u_snapshot_light() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Prague"))
        val s = series("snap", SyntheticSpectra.monazite(), "Monazite pebble, Písek")
        val st = stateFor(s, background = bg).copy(live = false, mode = SpectrumMode.SNAPSHOT, snapshotWallMs = 1_766_413_200_000, deviceLabel = "RC-110 · RC-110-001234", snapshotName = "Monazite pebble, Písek")
        shot("sa20_u_snapshot_light", TestTheme.LIGHT, 2.0f) { SpectrumScreen(st, SpectrumActions.None, onBack = {}) }
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w360dp-h3600dp-xhdpi")
    fun v_snapshot_dark_cs_360() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Prague"))
        val s = series("snap", SyntheticSpectra.uraninite(), "Uraninit, Jáchymov")
        val st = stateFor(s, background = bg).copy(live = false, mode = SpectrumMode.SNAPSHOT, snapshotWallMs = 1_766_413_200_000, snapshotName = "Uraninit, Jáchymov")
        shot("sa20_v_snapshot_dark_cs_360", TestTheme.DARK, 2.0f) { SpectrumScreen(st, SpectrumActions.None, onBack = {}) }
    }
}
