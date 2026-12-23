package app.fieldtick.signal

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.DetectorProfile
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Statistical acceptance tests for the hotspot detector, run through [DeviceSim] so samples are
 * autocorrelated and carry the device-style error %, like the real RadiaCode.
 */
class HotspotStatisticsTest {
    private val rc110 = DetectorProfile("RC-110", "RC-110-TEST", 77.0)
    private val rc103 = DetectorProfile("RC-103", "RC-103-TEST", 30.0)

    private data class FalseAlarmRun(val hours: Double, val triggers: Int, val sigmaMax: Double)

    private fun falseAlarms(
        profile: DetectorProfile,
        bgCps: Double,
        hours: Double,
        seed: Long,
        model: DeviceSim.Model,
        captured: Boolean,
    ): FalseAlarmRun {
        val sim = DeviceSim(seed, model, 1.0 / profile.cpsPerMicroSvH)
        val p = SignalProcessor(profile, SignalConfig(), AlarmConfig())
        val warmupTicks = 2 * 120 // 2 min to fill the device filter, capture and auto background
        if (captured) p.startBackgroundCapture(0)
        repeat(warmupTicks) { p.onSample(sim.next(bgCps)) }
        assertThat(p.currentBackground.isKnown).isTrue()
        var triggers = 0
        var maxSigma = 0.0
        val n = (hours * 3600 * 2).toInt()
        repeat(n) {
            val s = p.onSample(sim.next(bgCps))!!
            if (s.hotspotEvent?.type == HotspotEventType.ENTERED) triggers++
            s.sigma?.let { if (it > maxSigma) maxSigma = it }
        }
        return FalseAlarmRun(hours, triggers, maxSigma)
    }

    @Test
    fun falseAlarmRateAtBackgroundIsBelowOnePerHour() {
        val cases = listOf(
            Triple(rc110, 20.0, DeviceSim.Model.ADAPTIVE),
            Triple(rc103, 8.0, DeviceSim.Model.ADAPTIVE),
            Triple(rc110, 20.0, DeviceSim.Model.BOXCAR),
            Triple(rc103, 8.0, DeviceSim.Model.BOXCAR),
            Triple(rc103, 3.0, DeviceSim.Model.ADAPTIVE),
            Triple(rc110, 80.0, DeviceSim.Model.ADAPTIVE),
        )
        for ((profile, bg, model) in cases) {
            for (captured in listOf(true, false)) {
                val r = falseAlarms(profile, bg, hours = 20.0, seed = 42L + bg.toLong(), model = model, captured = captured)
                println("false alarms ${profile.model} bg=$bg $model captured=$captured: ${r.triggers} in ${r.hours} h (max σ ${"%.2f".format(r.sigmaMax)})")
                assertThat(r.triggers.toDouble() / r.hours).isLessThan(1.0)
            }
        }
    }

    private fun stepLatencyMs(
        profile: DetectorProfile,
        bgCps: Double,
        factor: Double,
        seed: Long,
        model: DeviceSim.Model,
    ): Long? {
        val sim = DeviceSim(seed, model, 1.0 / profile.cpsPerMicroSvH)
        val p = SignalProcessor(profile, SignalConfig(), AlarmConfig())
        p.startBackgroundCapture(0)
        repeat(2 * 120) { p.onSample(sim.next(bgCps)) }
        // Let any stray hotspot finish so we measure a clean entry.
        repeat(2 * 10) { p.onSample(sim.next(bgCps)) }
        if (p.snapshot!!.hotspot.active) return null
        var stepAt = -1L
        repeat(2 * 20) { i ->
            val s = p.onSample(sim.next(bgCps * factor))!!
            if (i == 0) stepAt = s.elapsedMs - sim.tickMs // step began at the start of this tick
            if (s.hotspotEvent?.type == HotspotEventType.ENTERED) return s.elapsedMs - stepAt
        }
        return Long.MAX_VALUE
    }

    @Test
    fun detectsThreeTimesStepWithinThreeSeconds() {
        val cases = listOf(
            Triple(rc110, 20.0, DeviceSim.Model.ADAPTIVE),
            Triple(rc103, 8.0, DeviceSim.Model.ADAPTIVE),
            Triple(rc110, 20.0, DeviceSim.Model.BOXCAR),
            Triple(rc103, 8.0, DeviceSim.Model.BOXCAR),
        )
        for ((profile, bg, model) in cases) {
            val lat = (1L..200L).mapNotNull { stepLatencyMs(profile, bg, 3.0, it * 7919, model) }.sorted()
            val median = lat[lat.size / 2]
            val p95 = lat[(lat.size * 95) / 100]
            println("3× step ${profile.model} bg=$bg $model: median ${median} ms, p95 ${p95} ms, max ${lat.last()} ms (n=${lat.size})")
            if (model == DeviceSim.Model.ADAPTIVE) {
                // Primary model (device filter restarts on real steps): the < ~3 s requirement.
                assertThat(median).isAtMost(3_000L)
                assertThat(p95).isAtMost(3_500L)
            } else {
                // Worst case: fixed 10 s filter that never restarts — latency is dominated by the device lag.
                assertThat(median).isAtMost(4_000L)
                assertThat(p95).isAtMost(5_000L)
            }
        }
    }
}
