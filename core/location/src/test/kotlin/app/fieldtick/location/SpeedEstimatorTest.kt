package app.fieldtick.location

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SpeedEstimatorTest {
    @Test fun `reported doppler speed is kept`() {
        val e = SpeedEstimator()
        e.apply(fixAt(0.0, northM = 0.0, speed = 10f))
        val f = e.apply(fixAt(1.0, northM = 14.0, speed = 10f))
        assertThat(f.speedMps).isEqualTo(10f)
    }

    @Test fun `speed is derived from successive fixes when none is reported`() {
        val e = SpeedEstimator()
        var last = e.apply(fixAt(0.0, northM = 0.0))
        for (t in 1..8) last = e.apply(fixAt(t.toDouble(), northM = 14.0 * t))
        assertThat(last.speedMps!!.toDouble()).isWithin(0.5).of(14.0)
    }

    @Test fun `a constant zero speed while moving is replaced by the derived speed`() {
        val e = SpeedEstimator()
        var last = e.apply(fixAt(0.0, northM = 0.0, speed = 0f))
        for (t in 1..6) last = e.apply(fixAt(t.toDouble(), northM = 14.0 * t, speed = 0f))
        assertThat(last.speedMps!!).isGreaterThan(10f)
    }

    @Test fun `standing still with jitter stays at zero`() {
        val e = SpeedEstimator()
        var last = e.apply(fixAt(0.0, acc = 8f))
        for (t in 1..6) last = e.apply(fixAt(t.toDouble(), northM = if (t % 2 == 0) 1.5 else -1.5, acc = 8f))
        assertThat(last.speedMps).isEqualTo(0f)
    }

    @Test fun `fixes closer than the minimum interval do not produce noisy speed`() {
        val e = SpeedEstimator()
        e.apply(fixAt(0.0))
        val f = e.apply(fixAt(0.2, northM = 3.0))
        assertThat(f.speedMps).isNull()
    }

    @Test fun `poor accuracy fixes are not used and a gap resets`() {
        val e = SpeedEstimator()
        e.apply(fixAt(0.0))
        assertThat(e.apply(fixAt(2.0, northM = 500.0, acc = 120f)).speedMps).isNull()
        val after = e.apply(fixAt(60.0, northM = 900.0))
        assertThat(after.speedMps).isNull()
        assertThat(e.apply(fixAt(61.0, northM = 914.0)).speedMps).isNotNull()
    }
}
