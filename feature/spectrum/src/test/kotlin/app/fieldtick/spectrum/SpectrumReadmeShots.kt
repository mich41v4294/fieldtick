package app.fieldtick.spectrum

import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.screenshotkit.PhoneTab
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.screenshotkit.ReadmeShots
import app.fieldtick.screenshotkit.readmePhone
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** README screenshots of the Spectrum tab (run by `./gradlew readmeScreenshots`). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = ReadmeShots.PHONE)
class SpectrumReadmeShots {
    @get:Rule val compose = createComposeRule()

    /** A uraninite sample against a 1 h background, with U/Th/K markers and the isotope hint. */
    private fun uraninite(): SpectrumUiState {
        val bg = series("bg", SyntheticSpectra.background(), "Background · 1 h")
        val s = series("u", SyntheticSpectra.uraninite(), "Uraninite, Jáchymov dump")
        return stateFor(s, background = bg, view = SpectrumViewOptions(markers = setOf(Series.U238, Series.TH232, Series.K40)))
    }

    @Test fun uraniniteLight() = compose.readmePhone("phone_spectrum", PhoneTab.SPECTRUM) { SpectrumScreen(uraninite(), SpectrumActions.None) }

    @Test fun uraniniteDark() = compose.readmePhone("phone_spectrum_dark", PhoneTab.SPECTRUM, dark = true) {
        SpectrumScreen(uraninite(), SpectrumActions.None)
    }

    @Test fun isotopeHintDark() = compose.readmePhone("phone_spectrum_hint_dark", PhoneTab.SPECTRUM, dark = true, scrollDp = SCROLL) {
        SpectrumScreen(uraninite(), SpectrumActions.None)
    }

    private companion object {
        /** Scrolls the isotope hint card fully into view. */
        const val SCROLL = 300
    }
}
