package app.fieldtick.wear.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.wear.compose.material3.AppScaffold
import app.fieldtick.wearbridge.PinpointMessage
import app.fieldtick.wearbridge.PinpointTrend
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The pinpoint mode on round watches: images in `wear/build/watch-screenshots/<size>/pinpoint_*.png`. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class PinpointWatchScreenshotTest(private val sizeName: String) {
    @get:Rule val compose = createComposeRule()

    private val hot = PinpointMessage(1, active = true, percent = 72, holdPercent = 88, trend = PinpointTrend.HOTTER, holdDoseRateMicroSvH = 1.8f)

    private fun shot(name: String, m: PinpointMessage, onExit: () -> Unit = {}, check: () -> Unit = {}) {
        compose.mainClock.autoAdvance = false
        compose.setContent { FieldTickTheme { WithPinnedWatchTime { AppScaffold(timeText = { WatchTimeText() }) { PinpointScreen(m, onExit) } } } }
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        check()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(System.getProperty("user.dir"), "build/watch-screenshots/$sizeName").apply { mkdirs() }
        val file = File(dir, "pinpoint_$name.png")
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertThat(file.length()).isGreaterThan(1_000L)
    }

    @Test fun hotter() = shot("hotter", hot) { compose.onNodeWithText("72\u00A0%").assertIsDisplayed() }
    @Test fun colder() = shot("colder", hot.copy(percent = 35, trend = PinpointTrend.COLDER))
    @Test fun atPeak() = shot("at_peak", hot.copy(percent = 97, holdPercent = 100, atPeak = true, trend = PinpointTrend.STEADY))
    @Test fun waiting() = shot("waiting", hot.copy(waiting = true, percent = 0, holdPercent = 0))

    @Test fun exitButton() {
        var exited = false
        shot("exit", hot, onExit = { exited = true }) {
            compose.onNodeWithText(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getString(app.fieldtick.wear.R.string.pinpoint_exit)).assertIsDisplayed()
        }
        assertThat(exited).isFalse()
    }
}

@Config(sdk = [35], qualifiers = "w192dp-h192dp-round-xhdpi")
class PinpointWatchSmallTest : PinpointWatchScreenshotTest("192dp")

@Config(sdk = [35], qualifiers = "w225dp-h225dp-round-xhdpi")
class PinpointWatchLargeTest : PinpointWatchScreenshotTest("225dp")

@Config(sdk = [35], qualifiers = "cs-w192dp-h192dp-round-xhdpi")
class PinpointWatchSmallCsTest : PinpointWatchScreenshotTest("192dp-cs")

@Config(sdk = [35], qualifiers = "cs-w225dp-h225dp-round-xhdpi")
class PinpointWatchLargeCsTest : PinpointWatchScreenshotTest("225dp-cs")

@Config(sdk = [35], qualifiers = "sk-w192dp-h192dp-round-xhdpi")
class PinpointWatchSmallSkTest : PinpointWatchScreenshotTest("192dp-sk")

/** Largest watch font scale (the screen caps it at 1.3). */
@Config(sdk = [35], qualifiers = "cs-w192dp-h192dp-round-xhdpi", fontScale = 2.0f)
class PinpointWatchSmallCsBigFontTest : PinpointWatchScreenshotTest("192dp-cs-font2")
