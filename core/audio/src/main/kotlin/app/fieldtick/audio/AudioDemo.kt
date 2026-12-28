package app.fieldtick.audio

import android.os.SystemClock
import app.fieldtick.audio.synth.Earcon
import app.fieldtick.audio.synth.IntensityMap
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.SoundMode
import app.fieldtick.model.Trend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Debug-screen helper to audition every sound mode, earcon and phrase without a detector.
 *
 * The scenarios feed synthetic 2 Hz readings: background ≈ 20 cps, a walk over a hot spot
 * (a Gaussian bump up to [peakFactor] × background), then back to background, with Poisson
 * counts so ticks behave exactly as with a real detector.
 *
 * The [AudioOutputs] session is started if it isn't running. The scenario temporarily
 * switches the engine to the requested mode and restores [restoreMode] at the end; call
 * `outputs.applyConfig(...)` afterwards if settings changed meanwhile.
 *
 * A running scenario can be suspended with [pause] and continued with [resume]: the loop waits
 * between steps, so at most one interval of already-scheduled ticks still sounds. Speech and
 * single earcons can't be paused (the Android TTS engine and a sounding earcon have no pause).
 *
 * Not thread-safe; use from the UI thread. Cancel the returned [Job] to stop.
 */
class AudioDemo(
    private val outputs: AudioOutputs,
    private val scope: CoroutineScope,
    private val restoreMode: SoundMode = SoundMode.MIXED,
    private val backgroundCps: Double = 20.0,
    private val peakFactor: Double = 8.0,
    private val cpsPerMicroSvH: Double = 77.0,
) {
    private var job: Job? = null
    private val random = Random(SystemClock.elapsedRealtime())
    private val gate = PauseGate()

    /** Suspends the running scenario between steps; the next [resume] continues where it left off. */
    fun pause() {
        gate.pause()
    }

    /** Continues a scenario suspended by [pause]. */
    fun resume() {
        gate.resume()
    }

    /** True while [pause] holds the running scenario between steps. */
    val isPaused: Boolean get() = gate.isPaused

    /** Plays a ~[durationS] s walk over a hot spot in [mode]. Cancels a running demo first. */
    fun playScenario(mode: SoundMode, durationS: Int = 14, announce: Boolean = false): Job {
        job?.cancel()
        gate.resume()
        outputs.start()
        outputs.engine.setMode(mode)
        return scope.launch {
            try {
                val steps = durationS * 2
                for (i in 0 until steps) {
                    if (!isActive) break
                    gate.await()
                    if (!isActive) break
                    val x = (i - steps / 2.0) / (steps / 6.0)
                    val cps = backgroundCps * (1 + (peakFactor - 1) * exp(-x * x))
                    val counts = poisson(cps * 0.5)
                    // z-score of the 0.5 s count against the background expectation.
                    val sigma = (cps - backgroundCps) * 0.5 / sqrt(max(backgroundCps * 0.5, 1.0))
                    val prev = backgroundCps * (1 + (peakFactor - 1) * exp(-(x - 0.35) * (x - 0.35)))
                    outputs.onReading(
                        AudioReading(
                            elapsedMs = SystemClock.elapsedRealtime(),
                            cps = cps,
                            countsInInterval = counts,
                            intervalMs = 500,
                            intensity = IntensityMap.fromSigma(sigma),
                            doseRateMicroSvH = cps / cpsPerMicroSvH,
                            backgroundRatio = cps / backgroundCps,
                            trend = when {
                                cps > prev * 1.05 -> Trend.RISING
                                cps < prev * 0.95 -> Trend.FALLING
                                else -> Trend.STEADY
                            },
                        ),
                    )
                    if (announce && i == steps / 2) outputs.announceNow()
                    delay(500)
                }
            } finally {
                outputs.engine.setMode(restoreMode)
            }
        }.also { job = it }
    }

    /** Plays one earcon. */
    fun playEarcon(e: Earcon, alsoOnSpeaker: Boolean = false) = outputs.engine.playEarcon(e, alsoOnSpeaker)

    /** Plays all earcons in sequence with a pause, so they can be compared. */
    fun playAllEarcons(gapMs: Long = 900): Job {
        job?.cancel()
        gate.resume()
        outputs.start()
        return scope.launch {
            for (e in Earcon.entries) {
                gate.await()
                if (!isActive) break
                outputs.engine.playEarcon(e)
                delay(outputs.engine.earconDurationMs(e) + gapMs)
            }
        }.also { job = it }
    }

    /** Speaks a sample reading in the current language. */
    fun speakSampleReading() {
        outputs.start()
        outputs.onReading(
            AudioReading(
                elapsedMs = SystemClock.elapsedRealtime(), cps = 40.0, intensity = 0.0,
                doseRateMicroSvH = 0.25, backgroundRatio = 3.0, trend = Trend.RISING, sessionDoseMicroSv = 1.2,
            ),
        )
        outputs.announceNow()
    }

    /** Plays a representative alert of each kind (earcon + phrase), spaced out. */
    fun playAllAlerts(gapMs: Long = 4_500): Job {
        job?.cancel()
        gate.resume()
        outputs.start()
        val alerts = listOf(
            AudioAlert(AlertKind.DOSE_RATE, AlarmLevel.NOTICE, doseRateMicroSvH = 1.2),
            AudioAlert(AlertKind.DOSE_RATE, AlarmLevel.WARNING, doseRateMicroSvH = 12.0),
            AudioAlert(AlertKind.DOSE_RATE, AlarmLevel.DANGER, doseRateMicroSvH = 130.0),
            AudioAlert(AlertKind.RELATIVE, AlarmLevel.NOTICE, backgroundRatio = 3.4),
            AudioAlert(AlertKind.RELATIVE, AlarmLevel.WARNING, backgroundRatio = 11.0),
            AudioAlert(AlertKind.HOTSPOT, AlarmLevel.NOTICE, sigma = 5.0),
            AudioAlert(AlertKind.NO_DATA, AlarmLevel.WARNING),
            AudioAlert(AlertKind.CONNECTION_LOST, AlarmLevel.CONNECTION_LOST),
            AudioAlert(AlertKind.CONNECTION_RESTORED, AlarmLevel.NONE),
            AudioAlert(AlertKind.DETECTOR_BATTERY, AlarmLevel.WARNING, percent = 20),
            AudioAlert(AlertKind.SESSION_DOSE, AlarmLevel.NOTICE, doseMicroSv = 10.0),
            AudioAlert(AlertKind.BACK_TO_NORMAL, AlarmLevel.NONE, doseRateMicroSvH = 0.15),
        )
        return scope.launch {
            for (a in alerts) {
                gate.await()
                if (!isActive) break
                outputs.onAlert(a, force = true)
                delay(gapMs)
            }
        }.also { job = it }
    }

    /** Stops whatever demo is running. */
    fun cancel() {
        job?.cancel()
        job = null
    }

    private fun poisson(mean: Double): Long {
        if (mean <= 0) return 0
        if (mean > 50) return max(0.0, mean + sqrt(mean) * gaussian()).toLong()
        val l = exp(-mean)
        var k = 0L
        var p = 1.0
        do {
            k++
            p *= random.nextDouble()
        } while (p > l)
        return k - 1
    }

    private fun gaussian(): Double {
        // Box–Muller
        val u1 = 1.0 - random.nextDouble()
        val u2 = random.nextDouble()
        return sqrt(-2.0 * kotlin.math.ln(u1)) * kotlin.math.cos(2 * Math.PI * u2)
    }
}
