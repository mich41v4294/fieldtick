package app.fieldtick.audiopulse

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** Receives the [PulseDetector]'s decisions. Primitive parameters only: called per pulse on the audio thread. */
interface PulseListener {
    /**
     * A counted pulse. [onsetFrame] is the (interpolated) threshold crossing, [peak] the largest
     * detection-signal value in the event, [widthFrames] its width above the release level.
     */
    fun onPulse(onsetFrame: Double, peak: Float, widthFrames: Int)

    /** A crossing that was not counted. */
    fun onReject(reason: RejectReason, frame: Long) {}

    /** Every threshold crossing, counted or not (the pulse-height analyser's pile-up guard). */
    fun onCrossing(frame: Long) {}
}

/**
 * Streaming threshold detector with an adaptive k·σ threshold, hysteresis, width gates, polarity
 * learning and a non-paralysable dead time. Feed it the conditioned signal ([AudioPulseProcessor]
 * does the filtering) one sample at a time with [process].
 *
 * Event = the detection signal rises above the threshold T and later falls below the release level
 * h·T. An event is counted when:
 * - it is not inside the dead time of the last counted pulse (dead time runs from the onset);
 * - its width is within the gates (wider ones are released to the noise estimator after the maximum
 *   width, so a sustained noise raises the threshold instead of freezing it);
 * - for signed inputs: it is not an opposite-sign lobe right after a pulse (undershoot of AC coupling,
 *   second edge of a differentiated logic pulse);
 * - in acoustic mode: its peak stands out from the preceding 5 ms ([AudioPulseConfig.impulsiveRatio]),
 *   it rings like a speaker ([AudioPulseConfig.minTonality]) and no other sound starts within the dead
 *   time before or after it; every event makes ±τ around it busy, and [busyFrames] takes that out of
 *   the live time ([DeadTimeModel.LIVE_TIME]).
 *
 * Not thread-safe: one instance per audio stream.
 */
class PulseDetector(
    private val sampleRate: Int,
    private val config: AudioPulseConfig,
    private val listener: PulseListener,
    /** Called for the noise estimator: (filtered sample, gated?). */
    private val floor: NoiseFloor = NoiseFloor(sampleRate),
) {
    private val us = sampleRate / 1e6
    private val minWidth = (config.minWidthUs * us).roundToInt()
    private val maxWidth = max(1, (config.maxWidthUs * us).roundToInt())
    /** An event ends only after this many samples below the release level (merges ringing lobes). */
    private val mergeFrames = max(1, ((if (config.mode == InputMode.ACOUSTIC) config.acousticMergeUs else MERGE_US) * us).roundToInt())
    private val ringGuard = max(2L, (4 * MERGE_US * us).roundToLong())
    private val deadFrames = max(config.deadTimeUs, config.calibration.deadTimeUs) * us

    /** Effective software dead time, s (≥ the detector's own, per its calibration). */
    val deadTimeS: Double = deadFrames / sampleRate

    /** Gap after an event within which an opposite-sign lobe is treated as its undershoot. */
    private val undershootGuard = max(2.0 * sampleRate / 1000, deadFrames).roundToLong()

    private val acoustic = config.mode == InputMode.ACOUSTIC
    private val envDecay = if (acoustic) exp(-1.0 / (config.envelopeReleaseUs * us)).toFloat() else 0f
    private var env = 0f
    // Slow first-order baseline restorer, held through pulses and their dead time. It removes the
    // AC-coupling baseline shift at high rates (coupling corners are 5–50 Hz) but deliberately does
    // not follow hum: a tracker fast enough for 50 Hz and its harmonics leaves a residual that looks
    // like pulses, while untracked hum makes events too long to count (and the calibrator raises the
    // threshold above it).
    private var baseline = 0.0
    private val baselineA = 1 - exp(-1.0 / (BASELINE_TAU_US * us))

    // Pre-onset energy (acoustic impulsiveness): y² history with a 0.3 ms gap before the onset.
    private val preLen = max(8, (5.0 * sampleRate / 1000).roundToInt())
    private val preGap = max(2, (0.3 * sampleRate / 1000).roundToInt())
    private val hist = FloatArray(preLen + preGap)
    private var histPos = 0
    private var histFill = 0
    private var preSum = 0.0
    private var sinceExact = 0

    private enum class State { WAIT_QUIET, IDLE, EVENT, DEAD_EVENT, LONG }

    private var state = State.WAIT_QUIET
    private var frame = -1L
    private var prevS = 0f
    private var onset = 0.0
    private var onsetFrame = 0L
    private var onsetSign = 1
    private var peak = 0f
    private var width = 0
    private var lastAbove = 0L
    private var preRmsAtOnset = 0.0

    // Acoustic isolation: a click is counted only if no other sound starts within the dead time
    // before or after it (speech pitch pulses come in trains 3–10 ms apart; merged beeps).
    private var lastBusy = Long.MIN_VALUE / 2
    private var isolatedBefore = true
    private var dipped = false
    private var busyEnd = Long.MIN_VALUE / 2
    private var coveredTo = 0L
    private var busyTotal = 0L
    private var multiple = false
    private var pendingActive = false
    private var pendingOnset = 0.0
    private var pendingPeak = 0f
    private var pendingWidth = 0
    private var pendingUntil = 0L
    private val tonalBuf = FloatArray(max(16, (2.0 * sampleRate / 1000).roundToInt()))
    private var tonalFill = 0
    private val minLag = max(1, sampleRate / 8_000)
    private val maxLag = max(minLag + 1, sampleRate / 1_500)
    private var lastCounted = Double.NEGATIVE_INFINITY
    private var lastEventEnd = Long.MIN_VALUE / 2
    private var lastEventSign = 0
    private var lastOppositeFrame = Long.MIN_VALUE / 2
    private var lastOppositePeak = 0f
    private var oppositeAtOnset = false
    private var oppositePeakAtOnset = 0f

    // Polarity learning.
    private var locked: Polarity? = when (config.effectivePolarity) {
        Polarity.AUTO -> null
        else -> config.effectivePolarity
    }
    private var weightPos = 0.0
    private var weightNeg = 0.0
    private var votes = 0
    private var oppositeArmed = true
    private var oppositeCount = 0
    private var acceptedSinceCheck = 0

    /** The polarity in use: [Polarity.BOTH] while still learning in AUTO. */
    val polarity: Polarity get() = locked ?: Polarity.BOTH

    /** True once AUTO has decided (always true for fixed polarities). */
    val polarityLocked: Boolean get() = locked != null

    /** Current threshold (full-scale units of the conditioned signal); NaN until the noise floor is known. */
    val threshold: Float
        get() {
            config.fixedThreshold?.let { return it }
            val s = floor.sigma
            if (s.isNaN()) return Float.NaN
            return max(config.minThreshold, (config.thresholdSigma * s).toFloat())
        }

    val noiseSigma: Float get() = floor.sigma

    /** Frames since the last counted onset are below this: gated. */
    private fun inDeadTime(f: Long) = f - lastCounted < deadFrames

    /** Processes one conditioned sample. */
    fun process(yIn: Float) {
        frame++
        if (acoustic && frame < busyEnd && frame >= coveredTo) { busyTotal++; coveredTo = frame + 1 }
        if (pendingActive && frame >= pendingUntil) {
            pendingActive = false
            acceptedSinceCheck++
            listener.onPulse(pendingOnset, pendingPeak, pendingWidth)
        }
        // Baseline restorer (signed modes): pulses are measured from a baseline that follows slow
        // wander between pulses (AC-coupling shift at high rates sinks the baseline by rate × area).
        val y = if (acoustic) yIn else (yIn - baseline).toFloat()
        val a = abs(y)
        if (acoustic) {
            pushHistory(y * y)
            env = if (a > env) a else env * envDecay
        }
        val t = threshold
        val armed = !t.isNaN() && (config.fixedThreshold != null || floor.ready)
        val signal = detectionSignal(y, a)
        val gated = when (state) {
            State.EVENT, State.DEAD_EVENT -> true
            else -> inDeadTime(frame)
        }
        floor.add(y, gated)
        if (!acoustic && !gated) baseline += baselineA * y
        if (!armed) { prevS = signal; return }
        val release = t * config.hysteresis

        if (locked == Polarity.POSITIVE || locked == Polarity.NEGATIVE) watchOpposite(-signal, t, release)

        when (state) {
            State.WAIT_QUIET -> if (signal < release) state = State.IDLE
            State.IDLE -> if (signal > t) startEvent(signal, t, y)
            State.EVENT, State.DEAD_EVENT -> {
                if (acoustic) {
                    if (tonalFill < tonalBuf.size) tonalBuf[tonalFill++] = y
                    // A click starting inside this event merges into it (and makes it "multiple").
                    busyEnd = max(busyEnd, frame + 1)
                }
                if (signal > peak) { peak = signal; onsetSign = if (y >= 0) 1 else -1 }
                // Acoustic: a second click merged into this event (fell below 30 % of the peak, then
                // rose above 60 % again). Echoes are weaker than that, a second click is not.
                if (acoustic) {
                    if (signal < 0.3f * peak) dipped = true
                    else if (dipped && signal > 0.6f * peak) multiple = true
                }
                // Unsigned (still learning) events continue only on the sign of their peak, so the
                // AC-coupling undershoot after a pulse is not merged into it.
                val above = if (bothSigned()) onsetSign * y >= release else signal >= release
                if (above) lastAbove = frame
                width = (lastAbove - onsetFrame + 1).toInt()
                if (frame - lastAbove >= mergeFrames) endEvent()
                else if (frame - onsetFrame > maxWidth) {
                    if (state == State.EVENT) listener.onReject(RejectReason.TOO_LONG, onsetFrame)
                    state = State.LONG
                }
            }
            State.LONG -> {
                if (acoustic) busyEnd = max(busyEnd, frame + deadFrames.toLong())
                if (signal < release) { state = State.IDLE; lastEventEnd = frame; lastBusy = frame }
            }
        }
        prevS = signal
    }

    private fun detectionSignal(y: Float, a: Float): Float = when {
        acoustic -> env
        locked == Polarity.POSITIVE -> y
        locked == Polarity.NEGATIVE -> -y
        else -> a
    }

    private fun startEvent(s: Float, t: Float, y: Float) {
        // Linear interpolation of the crossing between the previous and this sample.
        val frac = if (s > prevS) ((t - prevS) / (s - prevS)).coerceIn(0f, 1f) else 1f
        onset = frame - 1 + frac.toDouble()
        onsetFrame = frame
        onsetSign = if (y >= 0) 1 else -1 // refined to the sign at the peak as the event grows
        peak = s
        width = 1
        lastAbove = frame
        listener.onCrossing(frame)
        if (acoustic) {
            markBusy(frame - deadFrames.toLong())
            isolatedBefore = frame - lastBusy >= deadFrames
            lastBusy = frame
            if (pendingActive && frame < pendingUntil) {
                pendingActive = false
                listener.onReject(RejectReason.TOO_CLOSE, pendingOnset.toLong())
            }
        }
        oppositeAtOnset = frame - lastOppositeFrame <= ringGuard
        oppositePeakAtOnset = lastOppositePeak
        if (acoustic) { preRmsAtOnset = sqrt(preSum.coerceAtLeast(0.0) / preLen); tonalFill = 0; dipped = false; multiple = false }
        if (inDeadTime(frame)) {
            listener.onReject(RejectReason.DEAD_TIME, frame)
            state = State.DEAD_EVENT
        } else {
            state = State.EVENT
        }
    }

    private fun endEvent() {
        val wasCandidate = state == State.EVENT
        state = State.IDLE
        val signed = !acoustic && locked != Polarity.POSITIVE && locked != Polarity.NEGATIVE
        val afterPrevious = onsetFrame - lastEventEnd
        // Signed (learning): an opposite-sign event right after a pulse is its undershoot / second edge.
        // Locked: a small same-sign event right after a big opposite excursion is that edge's ringing.
        val undershoot = if (signed) lastEventSign != 0 && onsetSign != lastEventSign && afterPrevious <= undershootGuard
        else !acoustic && oppositeAtOnset && peak < RING_RATIO * oppositePeakAtOnset
        if (wasCandidate) {
            when {
                width < minWidth -> listener.onReject(RejectReason.TOO_SHORT, onsetFrame)
                undershoot -> listener.onReject(RejectReason.UNDERSHOOT, onsetFrame)
                acoustic && peak < config.impulsiveRatio * preRmsAtOnset -> listener.onReject(RejectReason.NOT_IMPULSIVE, onsetFrame)
                acoustic && config.minTonality > 0 && tonality() < config.minTonality -> listener.onReject(RejectReason.NOT_A_CLICK, onsetFrame)
                acoustic && (!isolatedBefore || multiple) -> listener.onReject(RejectReason.TOO_CLOSE, onsetFrame)
                acoustic -> {
                    // Counted only if nothing else starts within the dead time after it either.
                    lastCounted = onset
                    pendingActive = true
                    pendingOnset = onset
                    pendingPeak = peak
                    pendingWidth = width
                    pendingUntil = onsetFrame + deadFrames.toLong()
                }
                else -> {
                    lastCounted = onset
                    acceptedSinceCheck++
                    listener.onPulse(onset, peak, width)
                    if (locked == null && config.effectivePolarity == Polarity.AUTO) vote(afterPrevious)
                }
            }
        }
        if (!undershoot) lastEventSign = onsetSign
        lastEventEnd = frame
    }

    private fun vote(afterPrevious: Long) {
        // Peak-weighted: undershoots and ringing are small. Events right after another one (second
        // edge of a differentiated pulse, or simply a high rate) count a quarter, so the leading
        // edge of an isolated pulse decides when there is any doubt.
        val w = peak.toDouble() * if (afterPrevious <= undershootGuard) 0.25 else 1.0
        if (onsetSign > 0) weightPos += w else weightNeg += w
        votes++
        if (votes >= POLARITY_VOTES) {
            val pos = weightPos / (weightPos + weightNeg)
            locked = when {
                pos >= 0.8 -> Polarity.POSITIVE
                pos <= 0.2 -> Polarity.NEGATIVE
                else -> null
            }
            if (locked == null && votes >= 4 * POLARITY_VOTES) { weightPos = 0.0; weightNeg = 0.0; votes = 0 }
            oppositeCount = 0; acceptedSinceCheck = 0
        }
    }

    /** While locked, counts opposite-polarity crossings away from pulses; flips the lock if they dominate. */
    /** Largest normalised autocorrelation of the event's first samples over lags of 1.5–8 kHz. */
    private fun tonality(): Double {
        val n = tonalFill
        if (n < 2 * maxLag) return 1.0 // too short to judge: don't reject
        var e0 = 0.0
        for (i in 0 until n) e0 += tonalBuf[i].toDouble() * tonalBuf[i]
        if (e0 <= 0) return 0.0
        var best = 0.0
        for (lag in minLag..maxLag) {
            var c = 0.0
            var e1 = 0.0
            var e2 = 0.0
            for (i in 0 until n - lag) {
                val a = tonalBuf[i].toDouble(); val b = tonalBuf[i + lag].toDouble()
                c += a * b; e1 += a * a; e2 += b * b
            }
            val r = c / sqrt(e1 * e2 + 1e-30)
            if (r > best) best = r
        }
        return best
    }

    /** Starts a busy window at [from] (may lie in the past: those frames are added now). */
    private fun markBusy(from: Long) {
        val start = max(from, coveredTo)
        if (start < frame) { busyTotal += frame - start; coveredTo = frame }
        busyEnd = max(busyEnd, frame + deadFrames.toLong())
    }

    /**
     * Acoustic mode: frames so far during which a click could not have been counted (within τ of
     * another sound). Monotonic; the processor takes differences per interval.
     */
    val busyFrames: Long get() = busyTotal

    private fun bothSigned() = !acoustic && locked != Polarity.POSITIVE && locked != Polarity.NEGATIVE

    private fun watchOpposite(o: Float, t: Float, release: Float) {
        if (o > t) {
            lastOppositeFrame = frame
            if (o > lastOppositePeak || frame - lastOppositeFrame > ringGuard) lastOppositePeak = o
        }
        if (config.effectivePolarity != Polarity.AUTO) return
        if (o > t && oppositeArmed) {
            oppositeArmed = false
            if (frame - lastEventEnd > undershootGuard && state == State.IDLE) oppositeCount++
        } else if (o < release) {
            oppositeArmed = true
        }
        if (oppositeCount + acceptedSinceCheck >= 4 * POLARITY_VOTES) {
            if (oppositeCount > 2 * acceptedSinceCheck) {
                locked = if (locked == Polarity.POSITIVE) Polarity.NEGATIVE else Polarity.POSITIVE
                state = State.WAIT_QUIET
            }
            oppositeCount = 0; acceptedSinceCheck = 0
        }
    }

    private fun pushHistory(v: Float) {
        val n = hist.size
        if (histFill == n) preSum -= hist[histPos] else histFill++
        hist[histPos] = v
        val entering = histPos - preGap
        if (histFill > preGap) preSum += hist[if (entering < 0) entering + n else entering]
        histPos = (histPos + 1) % n
        if (++sinceExact >= 8 * n) { sinceExact = 0; recomputePre() }
    }

    private fun recomputePre() {
        val n = hist.size
        var s = 0.0
        for (age in preGap until minOf(histFill, n)) {
            var i = histPos - 1 - age
            if (i < 0) i += n
            s += hist[i]
        }
        preSum = s
    }

    /**
     * A gap in the input (overrun): everything in flight is dropped and the detector waits for quiet
     * before counting again. The gap itself is dead time for the rate.
     */
    fun discontinuity(lostFrames: Long) {
        frame += lostFrames
        state = State.WAIT_QUIET
        env = 0f
        pendingActive = false
        baseline = 0.0
        histFill = 0; preSum = 0.0; histPos = 0
    }

    companion object {
        /** Pulses AUTO looks at before deciding the polarity. */
        const val POLARITY_VOTES = 12

        /**
         * Below-release time that still belongs to the same event, µs. Codec decimation filters ring
         * (≈ 9 % Gibbs overshoot, both before and after an edge), so a sharp pulse arrives with small
         * opposite-sign lobes around it; merging keeps those in one event whose sign is the peak's.
         */
        const val MERGE_US = 60.0

        /** Ringing after an opposite edge is smaller than this fraction of that edge. */
        const val RING_RATIO = 0.35f

        /** Time constant of the baseline restorer, µs (updated only between pulses). */
        const val BASELINE_TAU_US = 5_000.0
    }
}
