package app.fieldtick.sessions.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.fieldtick.sessions.fixtures.CatalogueFixtures
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.model.Catalogue
import app.fieldtick.sessions.model.CatalogueChain
import app.fieldtick.sessions.model.CatalogueControls
import app.fieldtick.sessions.model.CatalogueFilter
import app.fieldtick.sessions.model.CatalogueGroup
import app.fieldtick.sessions.model.CatalogueItem
import app.fieldtick.sessions.model.CatalogueSort
import app.fieldtick.sessions.model.CatalogueUiState
import app.fieldtick.sessions.model.RockRankingUiState
import app.fieldtick.sessions.model.RocksView
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.model.SpectrumCurve
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import com.google.common.truth.Truth.assertThat
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.exp

/**
 * Renders of the rock catalogue (grid, compare, mineral sheet) in light/dark, cs/sk, font 1.3, compact and expanded
 * widths. Not curated: they go to build/outputs/roborazzi and are only looked at, never committed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h1000dp-xhdpi")
class RockCatalogueShotTest {
    @get:Rule val rule = createComposeRule()

    private val items = CatalogueFixtures.demo()

    private fun state(
        controls: CatalogueControls = CatalogueControls(),
        list: List<CatalogueItem> = items,
        view: RocksView = RocksView.CATALOGUE,
        loading: Boolean = false,
    ) = RockRankingUiState(FakeData.rocks, view = view, catalogue = CatalogueUiState(list, controls, loading))

    /** A curve with Gaussian peaks at the given energies (keV) for the compare overlay. */
    private fun curve(vararg peaks: Pair<Double, Double>): SpectrumCurve {
        val bins = Catalogue.OVERLAY_BINS
        val w = Catalogue.OVERLAY_MAX_KEV / bins
        val raw = DoubleArray(bins) { b ->
            val e = (b + 0.5) * w
            0.4 * exp(-e / 700.0) + peaks.sumOf { (pe, amp) -> amp * exp(-(e - pe) * (e - pe) / (2 * 40.0 * 40.0)) }
        }
        val total = raw.sum()
        return SpectrumCurve(Catalogue.OVERLAY_MAX_KEV, FloatArray(bins) { (raw[it] / total).toFloat() }, 300.0, 12_000.0)
    }

    private val actions = object : RockRankingActions {
        override suspend fun spectrumCurve(item: CatalogueItem): SpectrumCurve? = when (item.find.id) {
            1L, 2L, 9L -> curve(609.0 to 1.2, 1120.0 to 0.5, 1764.0 to 0.6)
            3L -> curve(609.0 to 0.8, 2614.0 to 1.0, 911.0 to 0.5)
            5L -> curve(1461.0 to 1.4)
            else -> null
        }
    }

    @Composable private fun Screen(s: RockRankingUiState) = RockRankingScreen(s, actions)

    /** Plain bitmap capture (nothing tracked is written): build/ux-r3-shots/<name>.png. */
    private fun bitmapShot(name: String, dark: Boolean, fontScale: Float, content: @Composable () -> Unit) {
        rule.setContent { ShotFrame(dark, false, fontScale, content) }
        rule.waitForIdle()
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        val file = java.io.File("build/ux-r3-shots/$name.png").also { it.parentFile!!.mkdirs() }
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Config(qualifiers = "cs-rCZ-w360dp-h1000dp-xhdpi")
    @Test fun ux_r3_catalogue_tile_and_measure_fab_cs_font13() = bitmapShot("catalogue_cs_font13", true, 1.3f) { Screen(state()) }

    @Test fun ux_r3_ranking_measure_fab_en() = bitmapShot("ranking_fab_en", false, 1f) { Screen(state(view = RocksView.RANKING)) }

    @Test fun unitStaysTogetherOnItsOwnLine() {
        assertThat(unitOnOwnLine("0,013\u00A0±\u00A00,020\u00A0\u03BCSv/h")).isEqualTo("0,013\u00A0±\u00A00,020\n\u03BCSv/\u2060h")
        assertThat(unitOnOwnLine("—")).isEqualTo("—")
    }

    // ---- grid ---------------------------------------------------------------------------------

    @Test fun grid_light_en() = rule.snap("catalogue_grid_light_en") { Screen(state()) }

    @Config(qualifiers = "cs-rCZ-w360dp-h1000dp-xhdpi")
    @Test fun grid_dark_cs_font13() = rule.snap("catalogue_grid_dark_cs_font13", dark = true, fontScale = 1.3f) { Screen(state()) }

    @Config(qualifiers = "sk-rSK-w412dp-h1000dp-xhdpi")
    @Test fun grid_grouped_by_site_sk() = rule.snap("catalogue_grid_by_site_sk") {
        Screen(state(CatalogueControls(group = CatalogueGroup.SITE, sort = CatalogueSort.NEWEST)))
    }

    @Config(qualifiers = "w840dp-h900dp-xhdpi")
    @Test fun grid_expanded_by_chain() = rule.snap("catalogue_grid_expanded_by_chain") {
        Screen(state(CatalogueControls(group = CatalogueGroup.CHAIN)))
    }

    @Test fun grid_filtered() = rule.snap("catalogue_grid_filtered", dark = true) {
        Screen(state(CatalogueControls(CatalogueFilter(chains = setOf(CatalogueChain.URANIUM), withPhotoOnly = true))))
    }

    @Test fun grid_empty() = rule.snap("catalogue_grid_empty") { Screen(state(list = emptyList())) }

    @Test fun grid_no_match() = rule.snap("catalogue_grid_no_match") {
        Screen(state(CatalogueControls(CatalogueFilter(query = "zzz"))))
    }

    @Test fun grid_loading() = rule.snap("catalogue_grid_loading") { Screen(state(list = emptyList(), loading = true)) }

    @Test fun grid_large_collection() = rule.snap("catalogue_grid_1200") {
        val big = (1L..1200L).map { i -> CatalogueFixtures.item(i, "Rock $i", net = (i % 97) / 10.0, hint = listOf("URANIUM", "THORIUM", "POTASSIUM", null)[(i % 4).toInt()], site = "Site ${i % 7}", photo = i % 3 == 0L) }
        Screen(state(list = big))
    }

    @Test fun ranking_view_has_the_toggle() = rule.snap("catalogue_ranking_with_toggle") { Screen(state(view = RocksView.RANKING)) }

    // ---- compare ------------------------------------------------------------------------------

    @Composable private fun Compare(ids: List<Long>) {
        RockCompareScreen(items.filter { it.find.id in ids }, SessionsDisplay(), actions, onClose = {}, onSheet = {})
    }

    @Config(qualifiers = "w412dp-h2400dp-xhdpi")
    @Test fun compare_two_light() = rule.snap("catalogue_compare_two_light") { Compare(listOf(1, 3)) }

    @Config(qualifiers = "cs-rCZ-w360dp-h2600dp-xhdpi")
    @Test fun compare_four_dark_cs_font13() = rule.snap("catalogue_compare_four_dark_cs_font13", dark = true, fontScale = 1.3f) { Compare(listOf(1, 2, 3, 5)) }

    @Config(qualifiers = "sk-rSK-w840dp-h1800dp-xhdpi")
    @Test fun compare_three_expanded_sk() = rule.snap("catalogue_compare_three_expanded_sk") { Compare(listOf(1, 2, 9)) }

    @Config(qualifiers = "w412dp-h1800dp-xhdpi")
    @Test fun compare_without_background_and_spectra() = rule.snap("catalogue_compare_no_bg") { Compare(listOf(7, 4, 6)) }

    /** Like [snap], but waits for the sheet's asynchronous page preview (rendered off the main thread). */
    private fun snapLater(name: String, dark: Boolean = false, fontScale: Float = 1f, content: @Composable () -> Unit) {
        rule.setContent { ShotFrame(dark, false, fontScale, content) }
        rule.waitForIdle()
        Thread.sleep(3000)
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(shotPath(name))
    }

    @Config(qualifiers = "w412dp-h2200dp-xhdpi")
    @Test fun compare_three_stacked() = rule.snap("catalogue_compare_three_stacked") { Compare(listOf(1, 2, 3)) }

    // ---- mineral sheet ------------------------------------------------------------------------

    @Config(qualifiers = "w412dp-h1700dp-xhdpi")
    @Test fun sheet_single_light() = snapLater("catalogue_sheet_single_light") {
        MineralSheetContent(items.take(1), SessionsDisplay(defaultBlurMeters = 500), onRequest = {})
    }

    @Config(qualifiers = "cs-rCZ-w360dp-h1900dp-xhdpi")
    @Test fun sheet_grid_dark_cs_font13() = snapLater("catalogue_sheet_grid_dark_cs_font13", dark = true, fontScale = 1.3f) {
        MineralSheetContent(items, SessionsDisplay(), onRequest = {})
    }

    @Config(qualifiers = "sk-rSK-w840dp-h1100dp-xhdpi")
    @Test fun sheet_grid_expanded_sk() = snapLater("catalogue_sheet_grid_expanded_sk") {
        MineralSheetContent(items, SessionsDisplay(), onRequest = {})
    }
}
