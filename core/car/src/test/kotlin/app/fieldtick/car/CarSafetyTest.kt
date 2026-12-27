package app.fieldtick.car

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CarSafetyTest {
    private fun kmh(v: Double) = v / 3.6

    @Test fun locksAtTenKmhAndUnlocksOnlyAfterThreeSecondsBelowSeven() {
        val l = MotionLock()
        assertThat(l.onSpeed(0, kmh(5.0))).isFalse()
        assertThat(l.onSpeed(1_000, kmh(10.0))).isTrue()
        assertThat(l.onSpeed(2_000, kmh(8.0))).isTrue()   // between the thresholds: still locked
        assertThat(l.onSpeed(3_000, kmh(5.0))).isTrue()
        assertThat(l.onSpeed(5_999, kmh(5.0))).isTrue()
        assertThat(l.onSpeed(6_000, kmh(5.0))).isFalse()
    }

    @Test fun aBriefSlowdownRestartsTheHold() {
        val l = MotionLock()
        l.onSpeed(0, kmh(30.0))
        l.onSpeed(1_000, kmh(2.0))
        l.onSpeed(3_000, kmh(9.0)) // speeds up again: hold restarts
        assertThat(l.onSpeed(5_000, kmh(2.0))).isTrue()
        assertThat(l.onSpeed(8_000, kmh(2.0))).isFalse()
    }

    @Test fun anUnknownSpeedNeverUnlocks() {
        val l = MotionLock()
        l.onSpeed(0, kmh(50.0))
        assertThat(l.onSpeed(60_000, null)).isTrue()
        assertThat(l.isMoving).isTrue()
    }

    @Test fun passengerModeLiftsTheLock() {
        val l = MotionLock()
        l.onSpeed(0, kmh(50.0))
        assertThat(l.locked(passenger = false)).isTrue()
        assertThat(l.locked(passenger = true)).isFalse()
    }

    // ---- suggestion ----

    @Test fun suggestsAfterAMinuteAbove25KmhWhenADetectorIsConnected() {
        val d = CarContextDetector()
        d.onSpeed(0, kmh(30.0))
        assertThat(d.shouldSuggest(59_999, detectorConnected = true, carModeOpen = false)).isFalse()
        assertThat(d.shouldSuggest(60_000, detectorConnected = true, carModeOpen = false)).isTrue()
        assertThat(d.shouldSuggest(60_000, detectorConnected = false, carModeOpen = false)).isFalse()
        assertThat(d.shouldSuggest(60_000, detectorConnected = true, carModeOpen = true)).isFalse()
    }

    @Test fun aSlowSampleResetsTheSpeedHoldButAnUnknownOneDoesNot() {
        val d = CarContextDetector()
        d.onSpeed(0, kmh(30.0))
        d.onSpeed(30_000, null)
        d.onSpeed(50_000, kmh(30.0))
        assertThat(d.shouldSuggest(60_000, true, false)).isTrue()
        d.onSpeed(61_000, kmh(10.0))
        d.onSpeed(62_000, kmh(30.0))
        assertThat(d.shouldSuggest(70_000, true, false)).isFalse()
    }

    @Test fun aCarConnectionSuggestsAtOnce() {
        val d = CarContextDetector()
        d.onCarConnection(true)
        assertThat(d.shouldSuggest(0, true, false)).isTrue()
        d.onCarConnection(false)
        assertThat(d.shouldSuggest(0, true, false)).isFalse()
    }

    @Test fun notNowSnoozesForHalfAnHourAndThreeTimesADayIsEnough() {
        val d = CarContextDetector()
        d.onCarConnection(true)
        d.dismiss(0)
        assertThat(d.shouldSuggest(29 * 60_000L, true, false)).isFalse()
        assertThat(d.shouldSuggest(30 * 60_000L, true, false)).isTrue()
        d.dismiss(30 * 60_000L)
        d.dismiss(60 * 60_000L)
        assertThat(d.shouldSuggest(100 * 60_000L, true, false)).isFalse() // three in 24 h
        assertThat(d.shouldSuggest(25 * 3_600_000L, true, false)).isTrue() // the day passed
    }

    @Test fun neverIsRememberedAcrossARestart() {
        val d = CarContextDetector()
        d.never()
        val again = CarContextDetector(memory = d.memory())
        again.onCarConnection(true)
        assertThat(again.shouldSuggest(0, true, false)).isFalse()
    }
}
