package app.fieldtick.wear.logic

import app.fieldtick.audio.synth.IntensityMap
import app.fieldtick.audio.synth.SonificationSynth
import app.fieldtick.audio.synth.TickDivider
import app.fieldtick.model.LinkState
import app.fieldtick.model.SoundMode
import app.fieldtick.wearbridge.LiveFrame
import kotlin.random.Random

/** What drives the watch's tick synth: a rate and an anomaly intensity. */
data class TickInput(val cps: Double, val intensity: Double) {
    companion object {
        val SILENT = TickInput(0.0, 0.0)
    }
}

/**
 * Turns the phone's 1 Hz [LiveFrame]s into synth input. Pure.
 *
 * Frames carry a rate (cps), not per-interval counts, so the watch's ticks are a Poisson process at that rate
 * (the synth's rate mode), auto-divided like the phone's. The anomaly intensity comes from the frame's σ with the
 * phone's reference mapping ([IntensityMap.fromSigma]).
 *
 * A frame counts for [maxAgeMs] (3.5 s: the Data Layer delivers 1 Hz frames with jitter, and ticks must not stutter
 * on a late frame), after which the watch goes silent: a dead link must never sound like "still background".
 */
object WatchTickFeed {
    const val MAX_AGE_MS = 3_500L

    fun input(frame: LiveFrame?, ageMs: Long, maxAgeMs: Long = MAX_AGE_MS, hotspotSigma: Double = 4.0): TickInput {
        if (frame == null || frame.link != LinkState.CONNECTED || ageMs < 0 || ageMs > maxAgeMs) return TickInput.SILENT
        val cps = frame.cps.toDouble().takeIf { it.isFinite() && it > 0 } ?: 0.0
        return TickInput(cps, IntensityMap.fromSigma(frame.sigma.toDouble(), hotspotSigma))
    }
}

/**
 * The watch's tick renderer: a [SonificationSynth] in GEIGER mode (crisp ticks carry best on a small speaker),
 * re-fed from the latest frame every [feedEveryMs] of rendered audio. Its divider ceiling is lower than the
 * phone's ([WATCH_DIVIDER]: ≤ 20 tick/s) to save the speaker and the battery. Single-threaded: the render thread
 * owns it.
 */
class WatchSonifier(
    val sampleRate: Int,
    random: Random = Random.Default,
    val feedEveryMs: Long = 500,
    divider: TickDivider = WATCH_DIVIDER(),
) {
    val synth = SonificationSynth(sampleRate, random, divider).apply {
        setMode(SoundMode.GEIGER)
        setVolume(1f)
    }
    private val feedSamples = sampleRate * feedEveryMs / 1000
    private var sinceFeed = Long.MAX_VALUE / 2

    /**
     * Renders [frames] samples into [out]. [source] returns the latest frame and its age in ms; it is consulted
     * every [feedEveryMs] of audio, so ticks follow the newest data without one thread per frame.
     */
    fun render(out: FloatArray, frames: Int, source: () -> Pair<LiveFrame?, Long>) {
        if (sinceFeed >= feedSamples) {
            val (f, age) = source()
            val i = WatchTickFeed.input(f, age)
            synth.update(i.cps, null, i.intensity, feedEveryMs)
            sinceFeed = 0
        }
        synth.render(out, 0, frames)
        sinceFeed += frames
    }

    companion object {
        /** Watch divider: doubles above 20 tick/s, halves below 8. */
        @Suppress("FunctionName")
        fun WATCH_DIVIDER() = TickDivider(upTicksPerS = 20.0, downTicksPerS = 8.0)
    }
}
