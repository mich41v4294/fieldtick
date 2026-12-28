package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmLevel
import app.fieldtick.wearbridge.HapticPatterns
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LogScaleTest {
    private val s = LogScale.DOSE_RATE

    @Test fun endpointsAndClamping() {
        assertThat(s.fraction(0.05)).isEqualTo(0f)
        assertThat(s.fraction(100.0)).isEqualTo(1f)
        assertThat(s.fraction(0.0)).isEqualTo(0f)
        assertThat(s.fraction(-3.0)).isEqualTo(0f)
        assertThat(s.fraction(1e6)).isEqualTo(1f)
        assertThat(s.fraction(Double.NaN)).isEqualTo(0f)
        assertThat(s.fraction(Float.NaN)).isEqualTo(0f)
    }

    @Test fun logarithmicAndMonotonic() {
        // Each decade takes the same share of the arc.
        val d1 = s.fraction(1.0) - s.fraction(0.1)
        val d2 = s.fraction(10.0) - s.fraction(1.0)
        assertThat(d1).isWithin(1e-5f).of(d2)
        var prev = -1f
        for (v in listOf(0.06, 0.1, 0.2, 0.5, 1.0, 3.0, 10.0, 50.0, 99.0)) {
            val f = s.fraction(v)
            assertThat(f).isGreaterThan(prev)
            prev = f
        }
    }

    @Test fun knownValue() {
        // log10(1/0.05) / log10(100/0.05) = 1.30103 / 3.30103
        assertThat(s.fraction(1.0)).isWithin(1e-4f).of(0.39413f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBadRange() {
        LogScale(1.0, 1.0)
    }
}

class HapticGeigerRateTest {
    @Test fun quietAtBackground() {
        assertThat(HapticGeigerRate.pulsesPerSecond(0f, 1f)).isEqualTo(0f)
        assertThat(HapticGeigerRate.pulsesPerSecond(1.9f, Float.NaN)).isEqualTo(0f)
        assertThat(HapticGeigerRate.pulsesPerSecond(-3f, 5f)).isEqualTo(0f) // σ wins over ratio
    }

    @Test fun startsAtThresholdAndIsCapped() {
        assertThat(HapticGeigerRate.pulsesPerSecond(2f, Float.NaN)).isEqualTo(HapticGeigerRate.MIN_HZ)
        assertThat(HapticGeigerRate.pulsesPerSecond(12f, Float.NaN)).isEqualTo(HapticGeigerRate.MAX_HZ)
        assertThat(HapticGeigerRate.pulsesPerSecond(500f, Float.NaN)).isEqualTo(HapticGeigerRate.MAX_HZ)
    }

    @Test fun monotonicInSigma() {
        var prev = 0f
        for (s in 2..12) {
            val hz = HapticGeigerRate.pulsesPerSecond(s.toFloat(), Float.NaN)
            assertThat(hz).isAtLeast(prev)
            prev = hz
        }
    }

    @Test fun ratioFallbackWhenSigmaUnknown() {
        assertThat(HapticGeigerRate.pulsesPerSecond(Float.NaN, 1.2f)).isEqualTo(0f)
        assertThat(HapticGeigerRate.pulsesPerSecond(Float.NaN, 1.5f)).isEqualTo(HapticGeigerRate.MIN_HZ)
        assertThat(HapticGeigerRate.pulsesPerSecond(Float.NaN, 30f)).isEqualTo(HapticGeigerRate.MAX_HZ)
        assertThat(HapticGeigerRate.pulsesPerSecond(Float.NaN, Float.NaN)).isEqualTo(0f)
        assertThat(HapticGeigerRate.pulsesPerSecond(Float.POSITIVE_INFINITY, Float.NaN)).isEqualTo(0f)
    }

    @Test fun intervals() {
        assertThat(HapticGeigerRate.intervalMs(0f)).isEqualTo(Long.MAX_VALUE)
        assertThat(HapticGeigerRate.intervalMs(Float.NaN)).isEqualTo(Long.MAX_VALUE)
        assertThat(HapticGeigerRate.intervalMs(1f)).isEqualTo(1000L)
        assertThat(HapticGeigerRate.intervalMs(4f)).isEqualTo(250L)
        // Above the cap the interval doesn't shrink further.
        assertThat(HapticGeigerRate.intervalMs(100f)).isEqualTo(250L)
        assertThat(HapticGeigerRate.intervalMs(4f)).isAtLeast(HapticGeigerRate.PULSE_MS * 2)
    }
}

class AlarmPolicyTest {
    @Test fun serious() {
        assertThat(AlarmPolicy.isSerious(AlarmLevel.NONE)).isFalse()
        assertThat(AlarmPolicy.isSerious(AlarmLevel.NOTICE)).isFalse()
        assertThat(AlarmPolicy.isSerious(AlarmLevel.WARNING)).isTrue()
        assertThat(AlarmPolicy.isSerious(AlarmLevel.DANGER)).isTrue()
        assertThat(AlarmPolicy.isSerious(AlarmLevel.CONNECTION_LOST)).isTrue()
    }

    @Test fun repeatRule() {
        assertThat(AlarmPolicy.shouldRepeat(AlarmLevel.DANGER, false, 0, 29_999)).isFalse()
        assertThat(AlarmPolicy.shouldRepeat(AlarmLevel.DANGER, false, 0, 30_000)).isTrue()
        assertThat(AlarmPolicy.shouldRepeat(AlarmLevel.DANGER, true, 0, 90_000)).isFalse()
        assertThat(AlarmPolicy.shouldRepeat(AlarmLevel.NOTICE, false, 0, 90_000)).isFalse()
    }

    @Test fun patternDuration() {
        assertThat(AlarmPolicy.patternDurationMs(HapticPatterns.forLevel(AlarmLevel.WARNING))).isEqualTo(950L)
        assertThat(AlarmPolicy.patternDurationMs(longArrayOf())).isEqualTo(0L)
    }

    @Test fun statusThrottle() {
        val t = StatusThrottle(5_000)
        assertThat(t.offer("a", 0)).isTrue()
        assertThat(t.offer("a", 10_000)).isFalse() // unchanged
        assertThat(t.offer("b", 2_000)).isFalse() // too soon
        assertThat(t.offer("b", 5_000)).isTrue()
        assertThat(t.offer("c", 9_999)).isFalse()
        assertThat(t.offer("c", 10_000)).isTrue()
        t.reset()
        assertThat(t.offer("c", 10_001)).isTrue()
    }

    @Test fun statusThrottleKindsAndLongerIntervalWhileUnseen() {
        val t = StatusThrottle(5_000)
        assertThat(t.offer("0.21", 0, kind = "value")).isTrue()
        // Screen off: value updates wait a minute ...
        assertThat(t.offer("0.22", 30_000, kind = "value") { 60_000 }).isFalse()
        assertThat(t.offer("0.22", 60_000, kind = "value") { 60_000 }).isTrue()
        // ... but a state change is never held back.
        assertThat(t.offer("Phone silent 16 s", 60_500, kind = "silent") { 60_000 }).isTrue()
        assertThat(t.offer("Phone silent 17 s", 61_500, kind = "silent")).isFalse()
        assertThat(t.offer("0.30", 62_000, kind = "value") { 60_000 }).isTrue()
    }
}
