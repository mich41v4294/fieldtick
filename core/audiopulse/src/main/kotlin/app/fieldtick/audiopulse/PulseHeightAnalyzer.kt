package app.fieldtick.audiopulse

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** A pulse-height spectrum as accumulated so far. */
class PhaSpectrum(
    val counts: LongArray,
    /** Audio time covered since the last reset, s. */
    val realTimeS: Double,
    /** Pulses binned. */
    val accepted: Long,
    val pileUps: Long,
    val clipped: Long,
    /** Pulses above the last channel. */
    val overflow: Long,
    val calibration: EnergyCalibration?,
    val estimator: HeightEstimator,
) {
    val channels: Int get() = counts.size
}

/**
 * Pulse-height analyser for scintillator pulses on a sound-card input.
 *
 * It keeps a ring buffer of the conditioned signal and is told by the [PulseDetector] about every
 * counted pulse ([onPulse]) and every threshold crossing ([onCrossing]). One analysis window after a
 * pulse's onset it measures it:
 * 1. **Baseline restoration**: the mean of [PhaSettings.baselineUs] of signal just before the onset is
 *    subtracted. This removes the baseline shift that AC coupling causes at high rates (the coupled
 *    signal's mean is zero, so the baseline sinks by rate × pulse area).
 * 2. **Pile-up rejection**: the pulse is dropped if any other crossing falls inside its window, or
 *    inside the window + baseline span before it (a previous tail would bias the baseline), or if its
 *    width at half maximum differs from the running median width by more than
 *    [PhaSettings.shapeTolerance] (two pulses closer than the detector can separate).
 * 3. **Height**: [HeightEstimator.PEAK] (parabolic interpolation) or [HeightEstimator.AREA]
 *    (baseline-corrected sum, normalised to peak units with the median area/peak ratio of the first
 *    [LEARN] pulses, so both estimators share the channel scale).
 *
 * Reads ([snapshot], [reset]) may come from another thread; they take a short lock.
 */
class PulseHeightAnalyzer(
    sampleRate: Int,
    private val settings: PhaSettings,
    /** The polarity the detector currently uses ([Polarity.BOTH] = decide per pulse). */
    private val polarity: () -> Polarity,
) {
    private val baselineFrames = max(4, (settings.baselineUs * sampleRate / 1e6).roundToInt())
    private val windowFrames = max(4, (settings.windowUs * sampleRate / 1e6).roundToInt())
    private val preTrig = 2
    private val ringSize = Integer.highestOneBit((baselineFrames + windowFrames + preTrig + 64) * 2) * 2
    private val ring = FloatArray(ringSize)
    private val mask = ringSize - 1
    private var frame = -1L

    // Pending pulses (onset frame, pile-up flag) in onset order.
    private val pendOnset = LongArray(64)
    private val pendPile = BooleanArray(64)
    private var pendHead = 0
    private var pendCount = 0
    private var lastCrossing = Long.MIN_VALUE / 2
    private var prevCrossing = Long.MIN_VALUE / 2

    // Shape learning.
    private val learnWidth = FloatArray(LEARN)
    private val learnRatio = FloatArray(LEARN)
    private val learnPeak = FloatArray(LEARN)
    private var learned = 0
    private var medianWidth = Float.NaN
    private var areaPerPeak = Float.NaN

    private val lock = Any()
    private var counts = LongArray(settings.channels)
    private var accepted = 0L
    private var pileUps = 0L
    private var clipped = 0L
    private var overflow = 0L
    private var framesSinceReset = 0L
    private val sampleRateD = sampleRate.toDouble()

    /** Called by the processor for rejected pulses (pile-up, clipping). */
    var onReject: (RejectReason, Long) -> Unit = { _, _ -> }

    fun process(y: Float) {
        frame++
        ring[(frame and mask.toLong()).toInt()] = y
        framesSinceReset++
        while (pendCount > 0 && frame >= pendOnset[pendHead] + windowFrames) finalizeHead()
    }

    fun onCrossing(f: Long) {
        prevCrossing = lastCrossing
        lastCrossing = f
        for (k in 0 until pendCount) {
            val i = (pendHead + k) % pendOnset.size
            if (f > pendOnset[i] + 1 && f < pendOnset[i] + windowFrames) pendPile[i] = true
        }
    }

    fun onPulse(onsetFrame: Double) {
        val onset = onsetFrame.toLong() + 1
        if (pendCount == pendOnset.size) { finalizeHead() }
        val i = (pendHead + pendCount) % pendOnset.size
        pendOnset[i] = onset
        // A crossing shortly before this one: its tail sits in our baseline or window.
        pendPile[i] = onset - prevCrossing < windowFrames + baselineFrames + preTrig
        pendCount++
    }

    private fun at(f: Long): Float = ring[(f and mask.toLong()).toInt()]

    private fun finalizeHead() {
        val onset = pendOnset[pendHead]
        val pile = pendPile[pendHead]
        pendHead = (pendHead + 1) % pendOnset.size
        pendCount--
        if (frame - onset > ringSize - baselineFrames - preTrig - 2) return // fell out of the buffer
        if (pile) { reject(RejectReason.PILE_UP, onset); return }

        val start = onset - preTrig
        val end = onset + windowFrames // exclusive
        var base = 0.0
        for (f in start - baselineFrames until start) base += at(f)
        base /= baselineFrames

        // Sign: fixed polarity, or the sign of the largest excursion.
        var sign = when (polarity()) {
            Polarity.POSITIVE -> 1f
            Polarity.NEGATIVE -> -1f
            else -> 0f
        }
        var clip = false
        if (sign == 0f) {
            var best = 0.0
            for (f in start until end) {
                val d = at(f) - base
                if (abs(d) > abs(best)) best = d
            }
            sign = if (best >= 0) 1f else -1f
        }
        var peakF = start
        var peakV = Double.NEGATIVE_INFINITY
        var area = 0.0
        for (f in start until end) {
            val raw = at(f)
            if (abs(raw) >= CLIP_LEVEL) clip = true
            val v = sign * (raw - base)
            area += v
            if (v > peakV) { peakV = v; peakF = f }
        }
        if (clip) { reject(RejectReason.CLIPPED, onset); return }
        val ym = if (peakF > start) sign * (at(peakF - 1) - base) else peakV
        val yp = if (peakF < end - 1) sign * (at(peakF + 1) - base) else peakV
        val den = ym - 2 * peakV + yp
        val peak = if (den < 0) peakV - 0.125 * (ym - yp) * (ym - yp) / den else peakV
        if (peak <= 0) return

        // Width at half maximum, with linear interpolation at both edges.
        val half = peak / 2
        var w = 0.0
        run {
            var f = peakF
            while (f > start && sign * (at(f - 1) - base) > half) f--
            val left = if (f > start) {
                val a = sign * (at(f - 1) - base); val b = sign * (at(f) - base)
                f - (b - half) / (b - a)
            } else f.toDouble()
            f = peakF
            while (f < end - 1 && sign * (at(f + 1) - base) > half) f++
            val right = if (f < end - 1) {
                val a = sign * (at(f) - base); val b = sign * (at(f + 1) - base)
                f + (a - half) / (a - b)
            } else f.toDouble()
            w = right - left
        }

        if (learned < LEARN) {
            learnWidth[learned] = w.toFloat()
            learnRatio[learned] = (area / peak).toFloat()
            learnPeak[learned] = peak.toFloat()
            learned++
            if (learned == LEARN) {
                medianWidth = learnWidth.sortedArray()[LEARN / 2]
                areaPerPeak = learnRatio.sortedArray()[LEARN / 2]
                for (k in 0 until LEARN) {
                    val v = if (settings.estimator == HeightEstimator.AREA) learnPeak[k] * learnRatio[k] / areaPerPeak else learnPeak[k]
                    bin(v.toDouble())
                }
            }
            return
        }
        if (medianWidth >= MIN_SHAPE_SAMPLES && abs(w - medianWidth) > settings.shapeTolerance * medianWidth) {
            reject(RejectReason.PILE_UP, onset); return
        }
        bin(if (settings.estimator == HeightEstimator.AREA) area / areaPerPeak else peak)
    }

    private fun bin(value: Double) {
        val ch = (value / settings.fullScale * settings.channels).toInt()
        synchronized(lock) {
            if (ch >= settings.channels) overflow++
            else if (ch >= 0) { counts[ch]++; accepted++ }
        }
    }

    private fun reject(reason: RejectReason, onset: Long) {
        synchronized(lock) { if (reason == RejectReason.CLIPPED) clipped++ else pileUps++ }
        onReject(reason, onset)
    }

    /** A gap in the input: pending pulses are lost. */
    fun discontinuity(lostFrames: Long) {
        frame += lostFrames
        pendCount = 0
        lastCrossing = Long.MIN_VALUE / 2
        prevCrossing = Long.MIN_VALUE / 2
        java.util.Arrays.fill(ring, 0f)
    }

    fun snapshot(): PhaSpectrum = synchronized(lock) {
        PhaSpectrum(counts.copyOf(), framesSinceReset / sampleRateD, accepted, pileUps, clipped, overflow, settings.calibration, settings.estimator)
    }

    /** Clears the histogram (keeps the learned pulse shape). */
    fun reset() = synchronized(lock) {
        counts = LongArray(settings.channels)
        accepted = 0; pileUps = 0; clipped = 0; overflow = 0; framesSinceReset = 0
    }

    /** Learned median width at half maximum, samples (NaN while learning). */
    val pulseWidthSamples: Float get() = medianWidth

    companion object {
        /** Pulses used to learn the shape (median width, area/peak ratio) before binning. */
        const val LEARN = 64
        const val CLIP_LEVEL = 0.999f
        /** Below this width (samples) the shape test is meaningless and skipped. */
        const val MIN_SHAPE_SAMPLES = 4f
    }
}
