package app.fieldtick.spectrum

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import java.util.TimeZone

/** Live vs saved-snapshot chrome: back icon, subtitle and the detector-only controls. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h2000dp-xhdpi")
class SpectrumModeTest {
    @get:Rule val rule = createComposeRule()

    private val live by lazy { stateFor(series("u", SyntheticSpectra.uraninite(), "Uraninite rock")) }

    @Test fun liveShowsDetectorControlsAndNoBackIcon() {
        rule.setContent { TestThemed(TestTheme.LIGHT) { SpectrumScreen(live, SpectrumActions.None) } }
        rule.onNodeWithText("Reset spectrum on detector").assertExists()
        rule.onNodeWithText("Save snapshot").assertExists()
        rule.onNodeWithText("RC-110 · live · every 10\u00A0s").assertExists()
        rule.onNodeWithContentDescription("Back").assertDoesNotExist()
    }

    @Test fun snapshotHidesDetectorControlsAndDescribesTheSnapshot() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Prague"))
        var backs = 0
        val snap = live.copy(live = false, mode = SpectrumMode.SNAPSHOT, snapshotWallMs = 1_766_413_200_000, snapshotName = "Monazite pebble")
        rule.setContent { TestThemed(TestTheme.LIGHT) { SpectrumScreen(snap, SpectrumActions.None, onBack = { backs++ }) } }
        // The title names the snapshot, not the generic "Spectrum".
        rule.onNodeWithText("Monazite pebble").assertIsDisplayed()
        rule.onNodeWithText("Reset spectrum on detector").assertDoesNotExist()
        rule.onNodeWithText("Save snapshot").assertDoesNotExist()
        rule.onNodeWithText("Source").assertDoesNotExist()
        rule.onNodeWithText("Export").assertExists()
        rule.onNodeWithText("saved 22 Dec 2025, 15:20 · RC-110").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        assertThat(backs).isEqualTo(1)
    }

    @Test fun snapshotWithoutTimeSaysSavedSnapshot() {
        val snap = live.copy(live = false, mode = SpectrumMode.SNAPSHOT)
        rule.setContent { TestThemed(TestTheme.LIGHT) { SpectrumScreen(snap, SpectrumActions.None) } }
        rule.onNodeWithText("saved snapshot · RC-110").assertExists()
    }

    @Test fun decimalSeparatorFollowsTheLocale() {
        val cs = Locale.forLanguageTag("cs")
        assertThat(Fmt.decimal("12.5 k", cs)).isEqualTo("12,5 k")
        assertThat(Fmt.decimal("1.2×", Locale.forLanguageTag("sk"))).isEqualTo("1,2×")
        assertThat(Fmt.decimal("12.5 k", Locale.ENGLISH)).isEqualTo("12.5 k")
        // Only a point between digits is a decimal point.
        assertThat(Fmt.decimal("v. 2.0.", cs)).isEqualTo("v. 2,0.")
        assertThat(Fmt.decimal("1${Fmt.THIN_NBSP}234", cs)).isEqualTo("1${Fmt.THIN_NBSP}234")
    }
}
