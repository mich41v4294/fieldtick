package app.fieldtick.wear.surfaces

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.wear.watchface.complications.data.ComplicationType
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import app.fieldtick.wear.logic.FrameSnapshot
import app.fieldtick.wear.logic.SurfaceModel
import app.fieldtick.wear.logic.SurfaceRules
import app.fieldtick.wear.logic.WatchFaceLayout
import app.fieldtick.wearbridge.LiveFrame
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the custom watch face through the production pipeline (slot configuration, complication
 * data, [WatchFaceDraw]) on a real (Robolectric native graphics) canvas and checks what landed on
 * the pixels: hands, ticks, the gauges' level colours and the status text.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w225dp-h225dp-round-xhdpi")
class WatchFaceRenderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val wall0 = 1_766_000_000_000L
    private val el0 = 50_000_000L
    private val frame = LiveFrame(
        timestampMs = wall0, doseRateMicroSvH = 0.124f, cps = 21.3f, cpsErrPct = 8f, backgroundRatio = 1.4f,
        link = LinkState.CONNECTED, alarm = AlarmLevel.NONE, deviceBatteryPct = 82, muted = false, sigma = 1.2f,
        trend = Trend.RISING, sessionDoseMicroSv = 0.42f, recording = true, deviceDoseMicroSv = 118f,
        sessionDoseAlarmMicroSv = 10f,
    )

    private fun model(f: LiveFrame = frame): SurfaceModel =
        SurfaceRules.model(FrameSnapshot(f, wall0, el0), wall0, el0, false)

    /** 15:00 — hour hand at 3 o'clock, minute hand at 12. */
    private val at15 = ZonedDateTime.of(2026, 12, 25, 15, 0, 0, 0, ZoneOffset.UTC)

    private fun px(bmp: Bitmap, xFractions: Float, yFractions: Float): Int =
        bmp.getPixel((xFractions * 450).toInt(), (yFractions * 450).toInt())

    private fun luminance(c: Int): Int =
        ((c shr 16 and 0xFF) * 2126 + (c shr 8 and 0xFF) * 7152 + (c and 0xFF) * 722) / 10_000

    @Test fun slotsAreFixedToOurProvidersWithTheDesignedBounds() {
        val slots = FieldTickWatchFace.createSlots(context)
        assertThat(slots.map { it.id }).containsExactly(
            WatchFaceLayout.ID_DOSE_RATE, WatchFaceLayout.ID_DOSE, WatchFaceLayout.ID_STATUS,
        ).inOrder()
        val expected = mapOf(
            WatchFaceLayout.ID_DOSE_RATE to WatchFaceLayout.DOSE_RATE,
            WatchFaceLayout.ID_DOSE to WatchFaceLayout.DOSE,
            WatchFaceLayout.ID_STATUS to WatchFaceLayout.STATUS,
        )
        val services = mapOf(
            WatchFaceLayout.ID_DOSE_RATE to DoseRateComplicationService::class.java,
            WatchFaceLayout.ID_DOSE to CumulativeDoseComplicationService::class.java,
            WatchFaceLayout.ID_STATUS to StatusComplicationService::class.java,
        )
        for (slot in slots) {
            assertThat(slot.fixedComplicationDataSource).isTrue()
            assertThat(slot.enabled).isTrue()
            assertThat(slot.defaultDataSourcePolicy.primaryDataSource)
                .isEqualTo(ComponentName(context, services.getValue(slot.id)))
            val rect = expected.getValue(slot.id)
            for ((_, bounds) in slot.complicationSlotBounds.perComplicationTypeBounds) {
                assertThat(bounds.left).isWithin(1e-4f).of(rect.left)
                assertThat(bounds.top).isWithin(1e-4f).of(rect.top)
                assertThat(bounds.right).isWithin(1e-4f).of(rect.right)
                assertThat(bounds.bottom).isWithin(1e-4f).of(rect.bottom)
            }
        }
        assertThat(slots[0].supportedTypes).containsExactly(
            ComplicationType.RANGED_VALUE, ComplicationType.SHORT_TEXT, ComplicationType.LONG_TEXT,
        )
        assertThat(slots[2].supportedTypes).containsExactly(ComplicationType.SHORT_TEXT, ComplicationType.LONG_TEXT)
    }

    @Test fun theDialDrawsTicksHandsAndGauges() {
        val bmp = WatchFaceHarness.render(context, model(), at15)
        // Corners of the square are outside the round screen: pure black.
        assertThat(px(bmp, 0.02f, 0.02f)).isEqualTo(0xFF000000.toInt())
        // A minute tick near 12 o'clock, just inside the tick ring.
        assertThat(luminance(px(bmp, 0.5f, 0.03f))).isGreaterThan(20)
        // 15:00: hour hand points right, minute hand points up — both white-ish.
        assertThat(luminance(px(bmp, 0.62f, 0.5f))).isGreaterThan(200)
        assertThat(luminance(px(bmp, 0.5f, 0.22f))).isGreaterThan(200)
        // The top gauge is drawn with its level-coloured ramp (saturated pixels at the calm end).
        assertThat(countSaturated(bmp, WatchFaceLayout.DOSE_RATE)).isGreaterThan(50)
        // The bottom gauge and the status slot have content too.
        assertThat(nonBlack(bmp, WatchFaceLayout.DOSE)).isGreaterThan(200)
        assertThat(nonBlack(bmp, WatchFaceLayout.STATUS)).isGreaterThan(100)
    }

    @Test fun anAlarmColoursTheGaugeAndSaysSoInTheStatusSlot() {
        val alarmed = model(frame.copy(doseRateMicroSvH = 14.2f, cps = 2_400f, backgroundRatio = 95f, sigma = 38f, alarm = AlarmLevel.WARNING))
        val bmp = WatchFaceHarness.render(context, alarmed, at15)
        // The rate gauge moves towards the red end of its ramp.
        assertThat(countReddish(bmp, WatchFaceLayout.DOSE_RATE)).isGreaterThan(50)
        // The status slot shows "Warning" (text pixels) rather than the calm green.
        assertThat(nonBlack(bmp, WatchFaceLayout.STATUS)).isGreaterThan(100)
        assertThat(countGreenish(bmp, WatchFaceLayout.STATUS)).isEqualTo(0)
    }

    @Test fun ambientModeIsDimmer() {
        val interactive = WatchFaceHarness.render(context, model(), at15, ambient = false)
        val ambient = WatchFaceHarness.render(context, model(), at15, ambient = true)
        // A tick pixel: dimmer in ambient; the background stays black in both.
        assertThat(luminance(ambient.getPixel(225, 14))).isLessThan(luminance(interactive.getPixel(225, 14)))
        assertThat(px(ambient, 0.02f, 0.02f)).isEqualTo(0xFF000000.toInt())
    }

    /** Saturated (clearly coloured) pixels of [rect]. */
    private fun countSaturated(bmp: Bitmap, rect: WatchFaceLayout.UnitRect): Int =
        countWhere(bmp, rect) { r, g, b -> maxOf(r, g, b) - minOf(r, g, b) > 60 }

    private fun countGreenish(bmp: Bitmap, rect: WatchFaceLayout.UnitRect): Int =
        countWhere(bmp, rect) { r, g, b -> g > r + 40 && g > b + 20 }

    private fun countReddish(bmp: Bitmap, rect: WatchFaceLayout.UnitRect): Int =
        countWhere(bmp, rect) { r, g, b -> r > g + 40 && maxOf(r, g, b) - minOf(r, g, b) > 60 }

    private fun countWhere(bmp: Bitmap, rect: WatchFaceLayout.UnitRect, match: (Int, Int, Int) -> Boolean): Int {
        var count = 0
        for (y in (rect.top * 450).toInt() until (rect.bottom * 450).toInt()) {
            for (x in (rect.left * 450).toInt() until (rect.right * 450).toInt()) {
                val c = bmp.getPixel(x, y)
                if (match(c shr 16 and 0xFF, c shr 8 and 0xFF, c and 0xFF)) count++
            }
        }
        return count
    }

    private fun nonBlack(bmp: Bitmap, rect: WatchFaceLayout.UnitRect): Int {
        var count = 0
        for (y in (rect.top * 450).toInt() until (rect.bottom * 450).toInt()) {
            for (x in (rect.left * 450).toInt() until (rect.right * 450).toInt()) {
                if (bmp.getPixel(x, y) != 0xFF000000.toInt()) count++
            }
        }
        return count
    }
}