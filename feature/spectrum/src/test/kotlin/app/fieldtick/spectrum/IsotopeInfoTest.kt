package app.fieldtick.spectrum

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.signal.spectrum.EnergyResolution
import app.fieldtick.signal.spectrum.NuclideCatalog
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.spectrum.plot.PlotContent
import app.fieldtick.spectrum.plot.PlotModel
import app.fieldtick.spectrum.plot.SpectrumPlot
import app.fieldtick.spectrum.plot.SpectrumPlotState
import app.fieldtick.spectrum.plot.markerLinesFor
import app.fieldtick.spectrum.plot.nuclideNear
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The offline nuclide info sheet: what a tap on the plot resolves to, the strings in all three languages, the sheet itself. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h1500dp-xhdpi")
class IsotopeInfoTest {
    @get:Rule val rule = createComposeRule()

    private fun content(showPeaks: Boolean = true, series: Set<Series> = setOf(Series.U238, Series.TH232)): PlotContent {
        val res = EnergyResolution()
        val data = SyntheticSpectra.uraninite()
        val analysis = SpectrumAnalysis.analyze(series("u", data, "Uraninite"), null, subtractForPeaks = false)
        return PlotContent(
            model = PlotModel.build(data, null, null, YUnit.COUNTS, subtract = false, smooth = false, res),
            log = true,
            markers = markerLinesFor(series, res),
            peaks = analysis.peaks,
            showPeaks = showPeaks,
            rois = null,
            showRois = false,
            showBackground = false,
            showCompare = false,
            resolution = res,
            hint = analysis.hint,
        )
    }

    @Test fun nearestMarkerOrPeakWinsAndFarTapsMiss() {
        val c = content()
        assertThat(nuclideNear(c, 609.5, 3.0)).isEqualTo("Bi-214")
        assertThat(nuclideNear(c, 2614.0, 4.0)).isEqualTo("Tl-208")
        assertThat(nuclideNear(c, 1000.0, 3.0)).isNull()
        assertThat(nuclideNear(c, 609.5, 0.0)).isNull()
    }

    @Test fun markersOnlyWhenPeaksAreHidden() {
        val none = content(showPeaks = false, series = emptySet())
        assertThat(nuclideNear(none, 609.5, 5.0)).isNull()
    }

    @Test fun tappingAMarkerOnThePlotReportsItsNuclide() {
        val state = SpectrumPlotState()
        var tapped: String? = null
        val c = content()
        rule.setContent {
            TestThemed(TestTheme.LIGHT) {
                Column {
                    SpectrumPlot(
                        c, state, SpectrumColors.from(MaterialTheme.colorScheme, false),
                        Modifier.fillMaxWidth().height(320.dp).testTag("plot"),
                        onNuclideTap = { tapped = it },
                    )
                }
            }
        }
        rule.waitForIdle()
        state.showRange(580.0, 640.0) // centre = 610 keV, 609.3 keV Bi-214 right under the finger
        rule.waitForIdle()
        rule.onNodeWithTag("plot").captureToImage()
        rule.onNodeWithTag("plot").performTouchInput { click(center) }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(500)
        assertThat(tapped).isEqualTo("Bi-214")
        // The crosshair is still placed.
        assertThat(state.cursorKeV).isNotNull()
    }

    @Test fun everyNuclideHasTextInAllThreeLanguages() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        for (tag in listOf("en", "cs", "sk")) {
            val cfg = android.content.res.Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
            val ctx = base.createConfigurationContext(cfg)
            for (f in NuclideCatalog.all) {
                val texts = buildList {
                    add(elementRes(f.symbol)); add(chainRes(f.chain)); add(chainDescRes(f.chain))
                    NuclideCatalog.step(f).modes.forEach { add(modeRes(it)) }
                    f.sources.forEach { add(sourceRes(it)) }
                    f.equilibrium?.let { add(equilibriumRes(it)) }
                }.map { ctx.getString(it) }
                for (t in texts) assertThat(t).isNotEmpty()
                // Number-and-unit pairs use a no-break space (AGENTS.md): no "<digit> keV" or "<digit> %" with a plain space.
                for (t in texts) assertThat(Regex("\\d [%]|\\d keV|\\d min\\b").containsMatchIn(t)).isFalse()
            }
            // Translated, not copied: the Czech and Slovak chain names differ from English.
            if (tag != "en") assertThat(ctx.getString(R.string.sp_iso_chain_u238)).isNotEqualTo(base.getString(R.string.sp_iso_chain_u238))
        }
    }

    @Test fun sheetShowsHalfLifeChainSourcesAndDisclaimer() {
        val f = NuclideCatalog.facts("Pb-214")!!
        rule.setContent { TestThemed(TestTheme.LIGHT) { IsotopeInfoSheet(f, onDismiss = {}) } }
        rule.waitForIdle()
        rule.onAllNodesWithText("Pb-214").onFirst().assertIsDisplayed()
        rule.onNodeWithText("Half-life").assertIsDisplayed()
        rule.onNodeWithText("26.9\u00A0min").assertIsDisplayed()
        rule.onNodeWithText("352\u00A0keV").assertExists()
        rule.onNodeWithText("35.6\u00A0%").assertExists()
        rule.onNodeWithText("Uranium-238 series").assertExists()
        rule.onNodeWithText("Ends in stable Pb-206.").assertExists()
    }

    @Test fun analysisLineRowOpensTheSheet() {
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninite rock")
        val bg = series("bg", SyntheticSpectra.background(), "Background")
        val st = stateFor(s, background = bg)
        rule.setContent { TestThemed(TestTheme.LIGHT) { SpectrumScreen(st, SpectrumActions.None) } }
        rule.waitForIdle()
        rule.onAllNodesWithText("Bi-214 · ", substring = true).onFirst().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Half-life").assertIsDisplayed()
    }
}
