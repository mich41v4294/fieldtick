package app.fieldtick.audiopulse

import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.max

/**
 * One reading interval of audio, as counted.
 *
 * @property counts pulses counted in the interval (exact integer, before dead-time correction).
 * @property pulseOffsetsNs onset of each counted pulse from the interval start, ns.
 * @property liveFrames frames that could count: the interval minus input gaps and echo blanking.
 * @property measuredCps counts per live second.
 * @property correctedCps dead-time-corrected rate; null when the input is saturated (dead fraction ≥
 *   [DeadTime.MAX_DEAD_FRACTION]) or there was almost no live time.
 * @property relativeError 1σ relative error of [correctedCps] (Poisson, amplified by the correction).
 */
class IntervalResult(
    val index: Long,
    val startFrame: Long,
    val frames: Int,
    val sampleRate: Int,
    val counts: Long,
    val pulseOffsetsNs: LongArray,
    val liveFrames: Long,
    val measuredCps: Double,
    val correctedCps: Double?,
    val relativeError: Double,
    val deadTimeS: Double,
    val rejects: Map<RejectReason, Int>,
    val level: LevelStats,
    val threshold: Float,
    val noiseSigma: Float,
    val polarity: Polarity,
    val polarityLocked: Boolean,
    /** The input delivers digital silence or almost nothing (privacy toggle, another app, unplugged). */
    val silent: Boolean,
    /** Counting at the limit: dead time saturated, or (acoustic) the microphone is clipping. */
    val saturated: Boolean,
    /**
     * Acoustic mode: fraction of the interval during which a click could not have been counted
     * (within the dead time of another sound: clicks, speech, knocks). Taken out of the live time.
     */
    val maskedFraction: Double,
    /** Our own ticks are being counted ([FeedbackGuard]). */
    val feedbackSuspected: Boolean,
    val feedbackLagMs: Double,
) {
    val intervalMs: Long get() = frames * 1000L / sampleRate
    val durationS: Double get() = frames.toDouble() / sampleRate
}

fun interface IntervalListener {
    fun onInterval(result: IntervalResult)
}

/**
 * The whole counting chain for one audio stream:
 * ```
 * raw ─┬─ level meter, silence detector
 *      └─ conditioning (DC blocker | 4th-order high-pass) ─┬─ PulseDetector ─ dead time ─ rate per interval
 *                                                          ├─ PulseHeightAnalyzer (spectrum mode)
 *                                                          └─ Scope (setup screen)
 * ```
 * Feed it blocks from a [PcmSource] on the capture thread ([process]); results come out once per
 * [AudioPulseConfig.intervalMs] of audio through [listener], on the same thread. Audio time, not
 * wall time, defines the intervals, so a late or bursty source doesn't distort rates.
 *
 * [onOwnTick], [scope], [spectrum] and [resetSpectrum] are safe to call from other threads.
 */
class AudioPulseProcessor(
    val sampleRate: Int,
    val config: AudioPulseConfig,
    private val listener: IntervalListener,
) {
    init { require(sampleRate in 8_000..384_000) { "sample rate $sampleRate outside 8–384 kHz" } }

    private val conditioning: SampleFilter = conditioningFor(sampleRate, config)

    private val rejects = IntArray(RejectReason.entries.size)
    private val totalRejects = LongArray(RejectReason.entries.size)
    private val pulseOffsets = LongArray(MAX_OFFSETS)
    private var offsetCount = 0
    private var counts = 0L
    private var totalCounts = 0L

    private val pha: PulseHeightAnalyzer? =
        if (config.mode == InputMode.PULSE_HEIGHT_SPECTRUM) PulseHeightAnalyzer(sampleRate, config.pha) { detector.polarity } else null

    private val scopeView = Scope(sampleRate)
    private val guard = FeedbackGuard(sampleRate)
    private val pendingTicks = ConcurrentLinkedQueue<Long>()

    private val detector: PulseDetector = PulseDetector(sampleRate, config, object : PulseListener {
        override fun onPulse(onsetFrame: Double, peak: Float, widthFrames: Int) {
            val onset = onsetFrame.toLong()
            guard.observe(onset)
            if (guard.isEcho(onset)) { reject(RejectReason.OWN_TICK); return }
            counts++
            totalCounts++
            if (offsetCount < MAX_OFFSETS) {
                val off = (onsetFrame - intervalStart).coerceAtLeast(0.0)
                pulseOffsets[offsetCount++] = (off * 1e9 / sampleRate).toLong()
            }
            pha?.onPulse(onsetFrame)
            scopeView.onPulse(onset)
        }

        override fun onReject(reason: RejectReason, frame: Long) = reject(reason)

        override fun onCrossing(frame: Long) { pha?.onCrossing(frame) }
    })

    private val level = LevelMeter()
    private val silence = SilenceDetector(sampleRate)
    private val intervalFrames = max(1L, config.intervalMs * sampleRate / 1000)
    private var frame = 0L // next frame index (detector timeline)
    private var intervalStart = 0L
    private var intervalLost = 0L
    private var intervalIndex = 0L
    private var busyAtStart = 0L

    init {
        pha?.onReject = { r, _ -> reject(r) }
    }

    private fun reject(r: RejectReason) {
        rejects[r.ordinal]++
        totalRejects[r.ordinal]++
    }

    /** Software dead time actually applied, s. */
    val deadTimeS: Double get() = detector.deadTimeS

    /** Counts since start. */
    val totalCount: Long get() = totalCounts

    fun totalRejects(reason: RejectReason): Long = totalRejects[reason.ordinal]

    val threshold: Float get() = detector.threshold
    val noiseSigma: Float get() = detector.noiseSigma
    val polarity: Polarity get() = detector.polarity
    val feedback: FeedbackGuard get() = guard

    fun process(block: PcmBlock) {
        if (block.lostFrames > 0) gap(block.lostFrames)
        process(block.samples, block.size)
    }

    fun process(samples: FloatArray, size: Int = samples.size) {
        drainTicks()
        silence.add(samples, size)
        for (i in 0 until size) {
            val x = samples[i]
            level.add(x)
            val y = conditioning.process(x)
            detector.process(y)
            pha?.process(y)
            scopeView.process(y)
            frame++
            if (frame - intervalStart >= intervalFrames) closeInterval()
        }
    }

    /** The source lost [lostFrames] frames: per-pulse state is dropped and the gap is not live time. */
    fun gap(lostFrames: Long) {
        var left = lostFrames
        detector.discontinuity(lostFrames)
        pha?.discontinuity(lostFrames)
        scopeView.discontinuity(lostFrames)
        conditioning.reset()
        while (left > 0) {
            val step = minOf(left, intervalStart + intervalFrames - frame)
            frame += step
            intervalLost += step
            left -= step
            if (frame - intervalStart >= intervalFrames) closeInterval()
        }
    }

    /** A tick FieldTick played, in this stream's frames (thread-safe). */
    fun onOwnTick(frame: Long) { pendingTicks.add(frame) }

    private fun drainTicks() {
        while (true) guard.onOwnTick(pendingTicks.poll() ?: return)
    }

    private fun closeInterval() {
        val end = frame
        guard.evaluate(end)
        // Live-time mode already removes ±τ around every event, echoes included.
        val blank = if (config.deadTimeModel == DeadTimeModel.LIVE_TIME) 0 else guard.blankedFrames(intervalStart, end)
        val busyNow = detector.busyFrames
        val busy = busyNow - busyAtStart
        busyAtStart = busyNow
        val live = (end - intervalStart - intervalLost - blank - busy).coerceAtLeast(0)
        val liveS = live.toDouble() / sampleRate
        val measured = if (liveS > 0) counts / liveS else 0.0
        val tau = detector.deadTimeS
        val lowLive = live < intervalFrames / 10
        val model = config.deadTimeModel
        val corrected = if (lowLive) null else DeadTime.correct(measured, tau, model)
        val lvl = level.take()
        val saturated = (!lowLive && corrected == null) ||
            (config.mode == InputMode.ACOUSTIC && lvl.clippedFraction > ACOUSTIC_CLIP_SATURATION)
        val result = IntervalResult(
            index = intervalIndex++,
            startFrame = intervalStart,
            frames = (end - intervalStart).toInt(),
            sampleRate = sampleRate,
            counts = counts,
            pulseOffsetsNs = pulseOffsets.copyOf(offsetCount),
            liveFrames = live,
            measuredCps = measured,
            correctedCps = corrected,
            relativeError = DeadTime.relativeError(counts, measured, tau, model),
            maskedFraction = busy.toDouble() / (end - intervalStart),
            deadTimeS = tau,
            rejects = RejectReason.entries.filter { rejects[it.ordinal] > 0 }.associateWith { rejects[it.ordinal] },
            level = lvl,
            threshold = detector.threshold,
            noiseSigma = detector.noiseSigma,
            polarity = detector.polarity,
            polarityLocked = detector.polarityLocked,
            silent = silence.silent,
            saturated = saturated,
            feedbackSuspected = guard.suspected,
            feedbackLagMs = guard.lagMs,
        )
        counts = 0
        offsetCount = 0
        rejects.fill(0)
        intervalLost = 0
        intervalStart = end
        listener.onInterval(result)
    }

    fun scope(): ScopeSnapshot = scopeView.snapshot(detector.threshold, detector.polarity)

    /** The pulse-height spectrum; null unless [InputMode.PULSE_HEIGHT_SPECTRUM]. */
    fun spectrum(): PhaSpectrum? = pha?.snapshot()

    fun resetSpectrum() { pha?.reset() }

    /** Learned pulse width at half maximum (spectrum mode), samples. */
    val pulseWidthSamples: Float get() = pha?.pulseWidthSamples ?: Float.NaN

    companion object {
        /** At most this many pulse times are kept per interval (≈ the detector's limit at 1 s). */
        const val MAX_OFFSETS = 20_000

        /** Acoustic: more clipped samples than this means the microphone is overloaded. */
        const val ACOUSTIC_CLIP_SATURATION = 0.001
    }
}
