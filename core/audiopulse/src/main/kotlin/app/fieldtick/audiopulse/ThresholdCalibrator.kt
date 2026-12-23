package app.fieldtick.audiopulse

import kotlin.math.max
import kotlin.math.sqrt

/**
 * "Calibrate threshold": listens to the background for a while (30 s by default) with a deliberately
 * low threshold, then proposes one.
 *
 * Every event above 4·σ is recorded with its peak. At background the detector still produces a few
 * real pulses, and they are much larger than the noise events, so the sorted peaks show a gap. The
 * proposed threshold is the geometric middle of the widest gap (≥ 2×), which leaves the most margin
 * on both sides. Without such a gap (no pulse heard, or noise as large as the pulses) it falls back
 * to just above the largest noise event, and the verdict says why.
 */
class ThresholdCalibrator(
    sampleRate: Int,
    base: AudioPulseConfig,
    val durationS: Double = 30.0,
) {
    enum class Verdict {
        /** Pulses stand well clear of the noise. */
        GOOD,
        /** Nothing but noise was heard; the threshold sits just above it. Check the cable / volume. */
        NO_PULSES,
        /** Events of all sizes and no gap: noise or interference as large as the pulses. */
        NOISY,
        /** The input clipped: reduce the level (attenuator, input gain). */
        CLIPPING,
        /** Digital silence: no signal at all (privacy toggle, wrong input, unplugged). */
        SILENT,
    }

    data class Result(
        val verdict: Verdict,
        /** Proposed absolute threshold (full-scale units of the conditioned signal). */
        val threshold: Float,
        val noiseSigma: Float,
        /** Proposed threshold in multiples of σ. */
        val thresholdSigma: Double,
        /** Events heard above the proposed threshold (≈ the background pulses). */
        val pulses: Int,
        val medianPulsePeak: Float?,
        /** Largest event below the proposed threshold. */
        val largestNoise: Float?,
        val clippedFraction: Double,
    ) {
        /** Median pulse peak over the threshold, dB; null without pulses. */
        val marginDb: Double? get() = medianPulsePeak?.let { 20 * kotlin.math.log10(it.toDouble() / threshold) }
    }

    private val peaks = ArrayList<Float>()
    private val totalFrames = (durationS * sampleRate).toLong()
    private var frames = 0L
    private val level = LevelMeter()
    private val silence = SilenceDetector(sampleRate)
    private val conditioning: SampleFilter = conditioningFor(sampleRate, base)
    private val detector = PulseDetector(
        sampleRate,
        base.copy(
            thresholdSigma = 4.0, fixedThreshold = null, minThreshold = 0f,
            polarity = if (base.effectivePolarity == Polarity.AUTO) Polarity.BOTH else base.effectivePolarity,
        ),
        object : PulseListener {
            override fun onPulse(onsetFrame: Double, peak: Float, widthFrames: Int) {
                if (peaks.size < 200_000) peaks += peak
            }
        },
    )

    val progress: Double get() = (frames.toDouble() / totalFrames).coerceAtMost(1.0)
    val done: Boolean get() = frames >= totalFrames

    fun process(samples: FloatArray, size: Int = samples.size) {
        silence.add(samples, size)
        for (i in 0 until size) {
            if (frames >= totalFrames) return
            level.add(samples[i])
            detector.process(conditioning.process(samples[i]))
            frames++
        }
    }

    fun result(): Result {
        val sigma = detector.noiseSigma.takeUnless { it.isNaN() } ?: 0f
        val lvl = level.take()
        if (silence.silent || sigma <= 0f) {
            return Result(Verdict.SILENT, Float.NaN, sigma, Double.NaN, 0, null, null, lvl.clippedFraction)
        }
        val sorted = peaks.sorted()
        val floorT = (6.0 * sigma).toFloat()
        // Widest multiplicative gap above 6σ with at least two events above it; the lower edge of the
        // first gap is the 6σ noise ceiling itself.
        var bestRatio = 1.0
        var lo = floorT
        var hi = floorT
        val above6 = sorted.filter { it > floorT }
        if (above6.size >= 2) {
            var prev = max(floorT, sorted.lastOrNull { it <= floorT } ?: floorT)
            for (i in 0 until above6.size - 1) {
                val r = above6[i].toDouble() / prev
                if (r > bestRatio) { bestRatio = r; lo = prev; hi = above6[i] }
                prev = above6[i]
            }
        }
        val verdict: Verdict
        val t: Float
        when {
            bestRatio >= 2.0 -> { t = sqrt(lo.toDouble() * hi).toFloat(); verdict = Verdict.GOOD }
            sorted.isEmpty() || sorted.last() < 2 * floorT -> {
                t = max(floorT, (sorted.lastOrNull() ?: 0f) * 1.5f)
                verdict = Verdict.NO_PULSES
            }
            else -> {
                t = max(floorT, sorted[(sorted.size * 0.9).toInt().coerceAtMost(sorted.size - 1)])
                verdict = Verdict.NOISY
            }
        }
        val above = sorted.filter { it >= t }
        val below = sorted.filter { it < t }
        return Result(
            verdict = if (lvl.clippedFraction > 1e-4) Verdict.CLIPPING else verdict,
            threshold = t,
            noiseSigma = sigma,
            thresholdSigma = t.toDouble() / sigma,
            pulses = above.size,
            medianPulsePeak = above.getOrNull(above.size / 2),
            largestNoise = below.lastOrNull(),
            clippedFraction = lvl.clippedFraction,
        )
    }
}

/** The input conditioning of a mode: a DC blocker, or a 4th-order high-pass for acoustic pickup. */
fun conditioningFor(sampleRate: Int, config: AudioPulseConfig): SampleFilter = when (config.mode) {
    InputMode.ACOUSTIC -> Cascade.highPass4(sampleRate, config.highPassHz.coerceAtMost(sampleRate * 0.4))
    else -> DcBlocker(sampleRate, config.highPassHz)
}
