package app.fieldtick.wear.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import app.fieldtick.wear.logic.FrameSnapshot
import app.fieldtick.wear.logic.SurfaceModel
import app.fieldtick.wear.logic.SurfaceRules
import app.fieldtick.wear.surfaces.WatchFaceHarness
import app.fieldtick.wearbridge.LiveFrame
import java.io.File
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * README screenshots of the custom watch face ([app.fieldtick.wear.surfaces.FieldTickWatchFaceService])
 * on a 225 dp round display, run by `./gradlew readmeScreenshots`. Rendered through the production
 * pipeline (complication data sources' factory + [app.fieldtick.wear.surfaces.WatchFaceDraw]) with
 * demo data, hands pinned to 15:00 so the images are stable.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w225dp-h225dp-round-xhdpi")
class WatchFaceReadmeShots {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val wall0 = 1_798_034_400_000L
    private val el0 = 50_000_000L

    /** A calm but clearly above-background reading: the gauges sit mid-scale, nothing is alarming. */
    private val frame = LiveFrame(
        timestampMs = wall0, doseRateMicroSvH = 2.84f, cps = 486f, cpsErrPct = 5f, backgroundRatio = 22.9f,
        link = LinkState.CONNECTED, alarm = AlarmLevel.NONE, deviceBatteryPct = 82, muted = false, sigma = 15.4f,
        trend = Trend.RISING, sessionDoseMicroSv = 3.21f, recording = true, deviceDoseMicroSv = 118f,
        sessionDoseAlarmMicroSv = 10f,
    )

    private fun model(f: LiveFrame = frame): SurfaceModel =
        SurfaceRules.model(FrameSnapshot(f, wall0, el0), wall0, el0, false)

    /** 15:00: hour hand at 3, minute hand at 12. */
    private val at15: ZonedDateTime = ZonedDateTime.of(2026, 12, 25, 15, 0, 0, 0, ZoneOffset.UTC)

    @Test fun face() {
        save(WatchFaceHarness.render(context, model(), at15), "watch_face")
    }

    @Test fun faceAlarm() {
        val alarmed = frame.copy(doseRateMicroSvH = 14.2f, cps = 2_400f, backgroundRatio = 95f, sigma = 38f, alarm = AlarmLevel.WARNING)
        save(WatchFaceHarness.render(context, model(alarmed), at15), "watch_face_alarm")
    }

    private fun save(bmp: Bitmap, name: String) {
        val dir = (System.getProperty("fieldtick.readme.out")?.let(::File) ?: File("build/readme-raw")).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}