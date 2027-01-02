package app.fieldtick.wear.ui

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ScreenScaffold
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import app.fieldtick.wear.ActiveAlarm
import app.fieldtick.wear.AlarmScreen
import app.fieldtick.wear.GuardState
import app.fieldtick.wear.LiveStore
import app.fieldtick.wear.WatchPrefs
import app.fieldtick.wear.faces.BundledFace
import app.fieldtick.wear.faces.FaceState
import app.fieldtick.wearbridge.LiveFrame
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlin.math.sin
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders every watch screen on round 192 dp and 225 dp (Example Watch) displays to
 * `wear/build/watch-screenshots/<size>/`, for visual review. Fails only if rendering fails.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class WatchScreenshotTest(private val sizeName: String) {
    @get:Rule val compose = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val prefs by lazy { WatchPrefs.get(context) }

    private val frame = LiveFrame(
        timestampMs = 1_766_000_000_000, doseRateMicroSvH = 0.124f, cps = 21.3f, cpsErrPct = 8f, backgroundRatio = 1.4f,
        link = LinkState.CONNECTED, alarm = AlarmLevel.NONE, deviceBatteryPct = 82, muted = false, sigma = 1.2f,
        trend = Trend.RISING, sessionDoseMicroSv = 0.42f, recording = true, deviceDoseMicroSv = 118f, sessionDoseAlarmMicroSv = 10f,
    )

    @Before fun setUp() {
        LiveStore.resetForTest()
        prefs.setHeroCps(false)
    }

    @After fun tearDown() = LiveStore.resetForTest()

    /**
     * Feeds a minute of history ending now, then [last]. Every history frame carries its own reading timestamp: frames
     * that repeat one timestamp count as a stalled detector ([app.fieldtick.wear.logic.FreshnessRules.readingSince]) and
     * the screen would show the "Last …" fallback instead of the live hero value.
     */
    private fun feed(last: LiveFrame, ageMs: Long = 0) {
        val now = SystemClock.elapsedRealtime()
        for (i in 60 downTo 1) {
            val wobble = 1f + 0.15f * sin(i / 4f)
            LiveStore.update(last.copy(timestampMs = last.timestampMs - i * 1_000L, doseRateMicroSvH = last.doseRateMicroSvH * wobble * (1f - i / 200f), cps = last.cps * wobble), now - ageMs - i * 1_000L)
        }
        LiveStore.update(last, now - ageMs)
        LiveStore.phoneReachable.value = true
        LiveStore.phoneName.value = "Example Phone"
    }

    private fun shot(name: String, ambient: AmbientUi = AmbientUi(), scrollToEnd: Boolean = false, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme {
                CompositionLocalProvider(LocalAmbient provides ambient, LocalWatchTimeSource provides PinnedWatchTime) { content() }
            }
        }
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        if (scrollToEnd) {
            repeat(4) {
                compose.onRoot().performTouchInput { swipeUp() }
                compose.mainClock.advanceTimeBy(1_500)
            }
            compose.waitForIdle()
        }
        // Regression golden: recorded/verified only in CI (see CONTRIBUTING.md, "Screenshot baseline").
        compose.onRoot().captureRoboImage("watch_${sizeName}_$name.png")
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(System.getProperty("user.dir"), "build/watch-screenshots/$sizeName").apply { mkdirs() }
        val file = File(dir, "$name.png")
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertThat(file.length()).isGreaterThan(1_000L)
    }

    @Composable private fun live(ambient: Boolean = false) = AppScaffold(timeText = { WatchTimeText() }) {
        ScreenScaffold { _ -> LiveScreen(prefs) }
    }

    @Test fun liveNormal() { feed(frame); shot("01_live") { live() } }

    @Test fun liveCps() { prefs.setHeroCps(true); feed(frame); shot("02_live_cps") { live() } }

    @Test fun liveWarning() {
        feed(frame.copy(doseRateMicroSvH = 14.2f, cps = 2_400f, backgroundRatio = 95f, sigma = 38f, alarm = AlarmLevel.WARNING))
        shot("03_live_warning") { live() }
    }

    @Test fun liveRock() { feed(frame.copy(rockProgress = 0.6f)); shot("04_live_rock") { live() } }

    @Test fun liveWaiting() { shot("05_live_waiting") { live() } }

    @Test fun livePhoneSilent() { feed(frame, ageMs = 40_000); shot("06_live_silent") { live() } }

    @Test fun liveDetectorOffline() { feed(frame.copy(link = LinkState.RECONNECTING)); shot("07_live_offline") { live() } }

    @Test fun liveEnded() { feed(frame.copy(link = LinkState.DISCONNECTED)); shot("08_live_ended") { live() } }

    @Test fun liveAmbient() {
        feed(frame)
        shot("09_live_ambient", AmbientUi(ambient = true, tick = 1)) { live(ambient = true) }
    }

    @Test fun actions() {
        feed(frame)
        shot("10_actions") { AppScaffold(timeText = { WatchTimeText() }) { ActionsScreen(prefs) } }
    }

    @Test fun actionsEnd() {
        feed(frame)
        shot("10b_actions_end", scrollToEnd = true) { AppScaffold(timeText = { WatchTimeText() }) { ActionsScreen(prefs) } }
    }

    @Test fun status() {
        feed(frame)
        LiveStore.guardState.value = GuardState.RUNNING
        shot("11_status") { AppScaffold(timeText = { WatchTimeText() }) { StatusScreen() } }
    }

    /** Watch faces page (Wear OS 6): a synthetic preview stands in for the bundled PNGs. */
    @Test fun watchFaces() {
        val preview = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.rgb(24, 40, 32))
        }.asImageBitmap()
        fun face(id: String, name: String) = BundledFace(id, "app.fieldtick.watchfacepush.$id", 20_002, "a", "b", "t", mapOf("" to name))
        val ui = WatchFacesUi(
            supported = true,
            rows = listOf(
                FaceRowUi(face("analog", "FieldTick Analog"), FaceState.ACTIVE, preview),
                FaceRowUi(face("digital", "FieldTick Digital"), FaceState.NOT_INSTALLED, preview),
                FaceRowUi(face("classic", "FieldTick Classic"), FaceState.UPDATE_AVAILABLE, preview),
            ),
        )
        shot("14_watch_faces") { AppScaffold(timeText = { WatchTimeText() }) { WatchFacesContent(ui) {} } }
    }

    @Test fun watchFacesError() {
        val ui = WatchFacesUi(supported = true, rows = emptyList(), message = FacesMessage.ERR_SLOT_FULL)
        shot("15_watch_faces_error") { AppScaffold(timeText = { WatchTimeText() }) { WatchFacesContent(ui) {} } }
    }

    @Test fun alarmDanger() {
        feed(frame.copy(doseRateMicroSvH = 142f, cps = 24_000f, backgroundRatio = 950f, alarm = AlarmLevel.DANGER))
        shot("12_alarm_danger") { AlarmScreen(ActiveAlarm(AlarmLevel.DANGER, "142 µSv/h", 0L, local = false)) {} }
    }

    @Test fun alarmPhoneLost() {
        feed(frame, ageMs = 40_000)
        shot("13_alarm_phone_lost") {
            AlarmScreen(ActiveAlarm(AlarmLevel.CONNECTION_LOST, context.getString(app.fieldtick.wear.R.string.alarm_phone_silent), 0L, local = true)) {}
        }
    }
}

@Config(sdk = [35], qualifiers = "w192dp-h192dp-round-xhdpi")
class WatchScreenshotSmallTest : WatchScreenshotTest("192dp")

@Config(sdk = [35], qualifiers = "w225dp-h225dp-round-xhdpi")
class WatchScreenshotLargeTest : WatchScreenshotTest("225dp")

/** Slovak (long words) on the small round watch: check nothing is cut off. */
@Config(sdk = [35], qualifiers = "sk-w192dp-h192dp-round-xhdpi")
class WatchScreenshotSmallSkTest : WatchScreenshotTest("192dp-sk")

@Config(sdk = [35], qualifiers = "cs-w192dp-h192dp-round-xhdpi")
class WatchScreenshotSmallCsTest : WatchScreenshotTest("192dp-cs")
