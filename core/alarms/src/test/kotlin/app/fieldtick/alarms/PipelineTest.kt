package app.fieldtick.alarms

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DetectorProfile
import app.fieldtick.model.Sample
import app.fieldtick.signal.SignalProcessor
import app.fieldtick.signal.SignalSnapshot
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.exp
import kotlin.math.sqrt

/** End-to-end: simulated detector → SignalProcessor → AlarmEngine, wired the way the app should wire it. */
class PipelineTest {
    /** Minimal device model: 4 s boxcar over 500 ms Poisson ticks, error % consistent with the counts. */
    private class Device(seed: Long) {
        private val rnd = java.util.Random(seed)
        private val ticks = ArrayDeque<Int>()
        var t = 0L

        private fun poisson(l: Double): Int {
            if (l > 30) return maxOf(0, (l + sqrt(l) * rnd.nextGaussian()).toInt())
            val limit = exp(-l); var k = 0; var p = 1.0
            do { k++; p *= rnd.nextDouble() } while (p > limit)
            return k - 1
        }

        fun next(rate: Double): Sample {
            t += 500
            ticks.addLast(poisson(rate / 2)); if (ticks.size > 8) ticks.removeFirst()
            val n = ticks.sum().toDouble(); val w = ticks.size / 2.0
            val cps = n / w
            return Sample(t, t, cps, if (n > 0) 100 / sqrt(n) else 100.0, cps / 77.0, 10.0)
        }
    }

    private class Rig(seed: Long) {
        val device = Device(seed)
        val signal = SignalProcessor(DetectorProfile("RC-110", "SN", 77.0))
        val alarms = AlarmEngine(AlarmConfig())
        val events = ArrayList<AlarmEvent>()
        var last: SignalSnapshot? = null

        fun walk(rate: Double, seconds: Int) = repeat(seconds * 2) {
            val s = signal.onSample(device.next(rate))!!
            last = s
            val u = alarms.update(
                AlarmInputs(
                    elapsedMs = s.elapsedMs,
                    doseRateMicroSvH = s.doseRateMicroSvH,
                    ratio = s.ratio,
                    backgroundKnown = s.background.isKnown,
                    sigma = s.sigma,
                    hotspotActive = s.hotspot.active,
                    sessionDoseMicroSv = 0.0,
                    detectorBatteryPct = 80,
                    phoneBatteryPct = 80,
                    msSinceLastData = 0,
                ),
            )
            events += u.events
        }
    }

    @Test
    fun quietAtBackgroundForAnHour() {
        val rig = Rig(1)
        rig.signal.startBackgroundCapture(0)
        rig.walk(15.0, 3600)
        assertThat(rig.events.filter { it.announce && it.kind != AlarmKind.HOTSPOT }).isEmpty()
        assertThat(rig.events.count { it.kind == AlarmKind.HOTSPOT && it.type == AlarmEventType.RAISED }).isAtMost(1)
    }

    @Test
    fun sweepOverOreBodyGivesHotspotThenRelativeAlarms() {
        val rig = Rig(2)
        rig.signal.startBackgroundCapture(0)
        rig.walk(15.0, 70)
        rig.events.clear()
        rig.walk(15.0 * 5, 6) // ×5: hotspot + "interesting"
        assertThat(rig.events.map { it.kind to it.type }).contains(AlarmKind.HOTSPOT to AlarmEventType.RAISED)
        assertThat(rig.events.map { it.kind to it.level }).contains(AlarmKind.RELATIVE to AlarmLevel.NOTICE)
        rig.walk(15.0 * 20, 6) // ×20, 3.9 µSv/h: hot + dose-rate notice
        assertThat(rig.alarms.state.of(AlarmKind.RELATIVE)!!.level).isEqualTo(AlarmLevel.WARNING)
        assertThat(rig.alarms.state.of(AlarmKind.DOSE_RATE)!!.level).isEqualTo(AlarmLevel.NOTICE)
        rig.walk(15.0, 30) // walk away
        assertThat(rig.alarms.state.level).isEqualTo(AlarmLevel.NONE)
        val spoken = rig.events.mapNotNull { EnglishAlarmFormatter.spoken(it) }
        assertThat(spoken).contains("Back to background.")
        assertThat(spoken).contains("Dose rate back to normal.")
    }
}
