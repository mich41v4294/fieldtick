package app.fieldtick.sessions.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import app.fieldtick.screenshotkit.ReadmeTheme
import app.fieldtick.screenshotkit.STATUS_BAR_DP
import app.fieldtick.screenshotkit.SimulatedSystemBars
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.fixtures.FakeMap
import app.fieldtick.sessions.model.SessionDetailUiState
import app.fieldtick.sessions.photo.LocalPhotoLoader
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Edge-to-edge on the session detail: once the collapsing top bar has scrolled into its (different)
 * scrolled colour, that colour continues behind the status bar. Insets are simulated, as Robolectric
 * has no system bars (the app-wide check is `StatusBarTest` in the app module).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h892dp-xhdpi")
class SessionDetailStatusBarTest {
    @get:Rule val rule = createComposeRule()

    private fun check(dark: Boolean) {
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        val state = SessionDetailUiState(
            header = FakeData.jachymovHeader, chart = FakeData.chart, finds = listOf(FakeData.findJachymov), events = FakeData.events,
        )
        rule.setContent {
            SimulatedSystemBars()
            ReadmeTheme(dark) {
                CompositionLocalProvider(LocalDisplayZone provides FakeData.zone, LocalPhotoLoader provides FakeData.FakePhotoLoader()) {
                    SessionDetailScreen(state, object : SessionDetailActions {}, mapSlot = { FakeMap(it) })
                }
            }
        }
        rule.waitForIdle()
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst()
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 560 * density) }
        rule.waitForIdle()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        val status = (STATUS_BAR_DP * density).toInt()
        val band = bmp.getPixel(bmp.width * 7 / 10, status / 2)
        val bar = bmp.getPixel(bmp.width * 7 / 10, status + 2)
        val same = listOf(16, 8, 0).all { s -> abs(((band shr s) and 0xFF) - ((bar shr s) and 0xFF)) <= 3 }
        assertWithMessage("status band #%s vs scrolled top bar #%s", Integer.toHexString(band), Integer.toHexString(bar)).that(same).isTrue()
    }

    @Test fun light() = check(dark = false)

    @Test fun dark() = check(dark = true)
}
