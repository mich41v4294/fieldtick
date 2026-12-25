package app.fieldtick.wear.logic

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.ZonedDateTime
import org.junit.Test

/** Pure geometry of the custom watch face: slot placement and hand angles. */
class WatchFaceLayoutTest {

    @Test fun slotRectsSitInsideTheRoundScreen() {
        for ((name, rect) in mapOf(
            "dose rate" to WatchFaceLayout.DOSE_RATE,
            "dose" to WatchFaceLayout.DOSE,
            "status" to WatchFaceLayout.STATUS,
        )) {
            assertWithMessage(name).that(rect.insideScreenCircle()).isTrue()
            assertWithMessage(name).that(rect.left).isGreaterThan(0f)
            assertWithMessage(name).that(rect.top).isGreaterThan(0f)
            assertWithMessage(name).that(rect.right).isLessThan(1f)
            assertWithMessage(name).that(rect.bottom).isLessThan(1f)
        }
    }

    @Test fun slotsDoNotOverlapAndLeaveTheCentreFree() {
        val rects = listOf(WatchFaceLayout.DOSE_RATE, WatchFaceLayout.DOSE, WatchFaceLayout.STATUS)
        for (a in rects) for (b in rects) if (a !== b) {
            assertWithMessage("$a vs $b").that(a.overlaps(b)).isFalse()
        }
        // The hands' hub and most of their sweep stay clear of the slots' centres.
        for (rect in rects) {
            val cx = (rect.left + rect.right) / 2
            val cy = (rect.top + rect.bottom) / 2
            val dx = cx - 0.5f
            val dy = cy - 0.5f
            assertThat(dx * dx + dy * dy).isGreaterThan(0.04f)
        }
    }

    @Test fun handsPointWhereClocksSay() {
        fun at(hour: Int, minute: Int, second: Int = 0) =
            ZonedDateTime.of(2026, 12, 25, hour, minute, second, 0, java.time.ZoneOffset.UTC)

        assertThat(WatchFaceLayout.hourHandDegrees(at(12, 0))).isEqualTo(0f)
        assertThat(WatchFaceLayout.minuteHandDegrees(at(12, 0))).isEqualTo(0f)
        assertThat(WatchFaceLayout.hourHandDegrees(at(3, 30))).isEqualTo(105f)
        assertThat(WatchFaceLayout.minuteHandDegrees(at(3, 30))).isEqualTo(180f)
        assertThat(WatchFaceLayout.hourHandDegrees(at(15, 0))).isEqualTo(90f)
        assertThat(WatchFaceLayout.minuteHandDegrees(at(14, 45))).isEqualTo(270f)
        // The hour hand creeps forward within the hour.
        assertThat(WatchFaceLayout.hourHandDegrees(at(1, 30))).isEqualTo(45f)
    }

    @Test fun directionsUseScreenCoordinates() {
        // 0° is 12 o'clock (up, y decreases), 90° is 3 o'clock (right).
        val up = WatchFaceLayout.direction(0f)
        assertThat(up.first).isWithin(1e-4f).of(0f)
        assertThat(up.second).isWithin(1e-4f).of(-1f)
        val right = WatchFaceLayout.direction(90f)
        assertThat(right.first).isWithin(1e-4f).of(1f)
        assertThat(right.second).isWithin(1e-4f).of(0f)
        val down = WatchFaceLayout.direction(180f)
        assertThat(down.first).isWithin(1e-4f).of(0f)
        assertThat(down.second).isWithin(1e-4f).of(1f)
    }

    @Test fun handsReachBeyondTheTicksWithoutLeavingTheScreen() {
        assertThat(WatchFaceLayout.MINUTE_HAND).isLessThan(WatchFaceLayout.TICK_OUTER)
        assertThat(WatchFaceLayout.HOUR_HAND).isLessThan(WatchFaceLayout.MINUTE_HAND)
    }
}