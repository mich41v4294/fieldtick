package app.fieldtick.spectrum

import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.SourceHint
import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.designsystem.ScreenshotMatrix
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The spectrum screen and the saved-spectra list on the shared [FtScreenScaffold]: 360 dp, en/cs, font 1.0/1.5/2.0, light/dark (`build/outputs/roborazzi/matrix/`). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ScreenshotMatrix.QUALIFIERS)
class SpectrumScreenMatrixTest {
    @get:Rule val rule = createComposeRule()

    private val snapshots = listOf(
        SnapshotItem("1", "Jáchymov dump: pitchblende vein", 1_766_496_300_000, 600.0, 913_456.0, SourceHint.URANIUM, HintConfidence.MEDIUM, isCompared = true),
        SnapshotItem("3", "Background · forest road", 1_766_406_000_000, 3600.0, 71_830.0, SourceHint.URANIUM_THORIUM, HintConfidence.HIGH, isBackground = true),
    )

    @Test fun spectrum() {
        val st = stateFor(series("u", SyntheticSpectra.uraninite(), "Uraninite rock"))
        ScreenshotMatrix.capture(rule, "spectrum") { SpectrumScreen(st, SpectrumActions.None, onBack = {}) }
    }

    @Test fun saved_list() = ScreenshotMatrix.capture(rule, "spectrum_list") { SpectrumListScreen(SpectrumListUiState(snapshots), SpectrumListActions.None) }
}
