package app.fieldtick.audio.synth

import app.fieldtick.model.SoundMode
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random

/**
 * The complete, platform-independent sound generator: Geiger ticks, variometer, anomaly
 * chirps and earcons, mixed with volume control and a soft limiter into mono float PCM.
 *
 * ## Threading
 * - **Control methods** ([setMode], [setVolume], [setMuted], [setDucked], [update],
 *   [playEarcon], [reset]) may be called from **any thread**. They only enqueue an immutable
 *   command on a lock-free queue.
 * - **[render]** must be called from **one** thread at a time (the audio render thread). It
 *   drains the command queue at the start of each block, so parameter changes take effect with
 *   block granularity (a few ms). All glides happen per sample inside the block.
 * - The read-only diagnostics ([divider], [ticksEmitted], [samplePosition], [earconPlaying],
 *   [chirpsStarted]) are `@Volatile` snapshots, updated after each [render] call.
 *
 * ## Modes
 * | [SoundMode] | Layers |
 * |---|---|
 * | OFF | nothing continuous; earcons still play |
 * | GEIGER | crisp ticks, auto-divided above ~32 tick/s |
 * | VARIO | variometer beeps from `intensity` |
 * | ANOMALY_ONLY | rising chirp when `intensity` ≥ [ANOMALY_INTENSITY] |
 * | MIXED | soft ticks + a quieter vario accent above a higher dead band |
 *
 * Every layer has its own per-sample gain glide, so switching modes, muting, ducking or
 * changing volume never produces a click.
 *
 * ## Intensity contract
 * `intensity` is 0..1, computed upstream from the significance (σ) above background. Use
 * [IntensityMap.fromSigma] for the reference mapping: 0 at ≤ 1 σ, [ANOMALY_INTENSITY] at the
 * hotspot threshold, 1 at 4 × the hotspot threshold.
 *
 * ## Staleness
 * If [update] isn't called for 2 s, Poisson ticks stop and all tones fade out: a dead link
 * must never sound like "still background".
 *
 * ## Muting
 * Muting silences ticks and tones only. **Earcons (alarms) always play**, since an alarm must
 * never be muted by accident.
 *
 * @param sampleRate output sample rate (normally the device's native rate, e.g. 48000).
 * @param random randomness for tick placement; inject a seeded one in tests.
 * @param tickDivider the tick divider (the watch uses a lower ceiling than the phone).
 */
class SonificationSynth(
    val sampleRate: Int,
    random: Random = Random.Default,
    tickDivider: TickDivider = TickDivider(),
) {
    private sealed interface Cmd
    private data class SetModeCmd(val mode: SoundMode) : Cmd
    private data class SetVolumeCmd(val volume: Float) : Cmd
    private data class SetMutedCmd(val muted: Boolean) : Cmd
    private data class SetDuckedCmd(val ducked: Boolean) : Cmd
    private data class UpdateCmd(
        val rateCps: Double,
        val counts: Long?,
        val intensity: Double,
        val intervalMs: Long,
    ) : Cmd
    private data class EarconCmd(val earcon: Earcon) : Cmd
    private data object ResetCmd : Cmd
    private data object ClearOutputCmd : Cmd

    private val commands = ConcurrentLinkedQueue<Cmd>()

    // ---- render-thread state --------------------------------------------------------------
    private var mode = SoundMode.MIXED
    private var muted = false
    private var speechDucked = false
    private var position = 0L
    private var lastUpdatePos = Long.MIN_VALUE / 2
    private val staleSamples = sampleRate * 2L

    private val ticks = TickGenerator(sampleRate, random, tickDivider)
    private val hardClick = ClickShape(sampleRate, peakHz = 2_600.0)
    private val softClick = ClickShape(sampleRate, peakHz = 1_700.0)
    private val clickStart = LongArray(MAX_ACTIVE_CLICKS)
    private val clickSoft = BooleanArray(MAX_ACTIVE_CLICKS)
    private var clickCount = 0
    private val newTicks = LongArray(256)

    private val vario = VarioVoice(sampleRate)
    private val accent = VarioVoice(sampleRate, onThreshold = 0.12, offThreshold = 0.08, baseHz = 520.0)
    private val chirp = ChirpVoice(sampleRate, threshold = ANOMALY_INTENSITY)

    private val earconPcm: Map<Earcon, FloatArray> =
        Earcon.entries.associateWith { EarconLibrary.render(it, sampleRate) }
    private var earcon: Earcon? = null
    private var earconPos = 0
    private var earconFade = -1 // samples left in a preemption fade-out; -1 = not fading
    private val earconFadeLen = (0.010 * sampleRate).toInt()
    private val pendingEarcons = ArrayList<Earcon>(MAX_PENDING_EARCONS + 1)

    private val gTick = Smoother(sampleRate, 15.0)
    private val gVario = Smoother(sampleRate, 15.0)
    private val gAccent = Smoother(sampleRate, 15.0)
    private val gChirp = Smoother(sampleRate, 15.0)
    private val gDuck = Smoother(sampleRate, 30.0, 1.0)
    private val gVolume = Smoother(sampleRate, 20.0, DEFAULT_VOLUME)
    private val gEarconVolume = Smoother(sampleRate, 20.0, earconVolumeFor(DEFAULT_VOLUME))

    private val bTick = FloatArray(BLOCK)
    private val bVario = FloatArray(BLOCK)
    private val bAccent = FloatArray(BLOCK)
    private val bChirp = FloatArray(BLOCK)

    // ---- diagnostics -----------------------------------------------------------------------
    /** Current tick divider (1 tick per N counts). */
    @Volatile var divider: Int = 1
        private set
    /** Ticks emitted since construction. */
    @Volatile var ticksEmitted: Long = 0
        private set
    /** Samples rendered since construction. */
    @Volatile var samplePosition: Long = 0
        private set
    /** True while an earcon is sounding. */
    @Volatile var earconPlaying: Boolean = false
        private set
    /** The earcon sounding now, if any. */
    @Volatile var currentEarcon: Earcon? = null
        private set
    /** Earcons waiting to play, most important first (snapshot). */
    @Volatile var pendingEarconSnapshot: List<Earcon> = emptyList()
        private set
    /** Number of anomaly chirps started. */
    @Volatile var chirpsStarted: Int = 0
        private set

    init {
        require(sampleRate in 8_000..384_000) { "sampleRate $sampleRate out of range" }
        applyModeGains()
        gTick.snap(gTick.target); gVario.snap(gVario.target)
        gAccent.snap(gAccent.target); gChirp.snap(gChirp.target)
    }

    // ---- control API (any thread) ----------------------------------------------------------

    /** Selects the continuous sound layer(s). */
    fun setMode(mode: SoundMode) { commands.add(SetModeCmd(mode)) }

    /** Master volume 0..1 for ticks and tones (earcons use at least [MIN_EARCON_VOLUME]). */
    fun setVolume(volume: Float) {
        commands.add(SetVolumeCmd(if (volume.isNaN()) DEFAULT_VOLUME.toFloat() else volume.coerceIn(0f, 1f)))
    }

    /** Mutes ticks and tones. Earcons still play. */
    fun setMuted(muted: Boolean) { commands.add(SetMutedCmd(muted)) }

    /** Ducks ticks and tones (to about -9 dB) while speech is playing. */
    fun setDucked(ducked: Boolean) { commands.add(SetDuckedCmd(ducked)) }

    /**
     * Feeds a new reading. Call at the detector's polling rate (about 2 Hz).
     *
     * @param rateCps current count rate (used for the Poisson fallback and the divider).
     * @param countsInInterval counts observed during the last [intervalMs], if known. When
     *   given, exactly that many (divided) ticks are played over the next [intervalMs] (one
     *   interval of latency). When null, ticks are a Poisson process at [rateCps].
     * @param intensity anomaly intensity 0..1, see the class docs.
     * @param intervalMs length of the interval the counts belong to.
     */
    fun update(rateCps: Double, countsInInterval: Long?, intensity: Double, intervalMs: Long) {
        commands.add(UpdateCmd(rateCps, countsInInterval, intensity, intervalMs))
    }

    /**
     * Plays [earcon] now. If another earcon is sounding, a higher-priority one cuts it short
     * (10 ms fade); otherwise it is queued (max 4 pending, duplicates dropped).
     */
    fun playEarcon(earcon: Earcon) { commands.add(EarconCmd(earcon)) }

    /** Drops all scheduled ticks and tones (e.g. at session end). Earcons keep playing. */
    fun reset() { commands.add(ResetCmd) }

    /**
     * Discards queued readings and earcons that haven't been rendered yet, keeping settings
     * (mode, volume, mute, duck). Call before (re)starting output after a pause, so stale
     * input never plays in a burst. Thread-safe.
     */
    fun discardPendingInput() {
        commands.removeIf { it is UpdateCmd || it is EarconCmd }
        // Also silence whatever was mid-flight when rendering stopped (an earcon cut off at the
        // end of the last session must not resume hours later as a false alarm cue).
        commands.add(ClearOutputCmd)
    }

    /** Duration of [e] in milliseconds at this sample rate. */
    fun earconDurationMs(e: Earcon): Long = earconPcm.getValue(e).size * 1000L / sampleRate

    /** The rendered PCM of [e] at full scale (a copy), e.g. for a separate alarm output. */
    fun earconPcm(e: Earcon): FloatArray = earconPcm.getValue(e).copyOf()

    // ---- render (single render thread) -----------------------------------------------------

    /** Renders [frames] mono samples into [out] starting at [offset]. Values stay within (-1, 1). */
    fun render(out: FloatArray, offset: Int = 0, frames: Int = out.size - offset) {
        require(offset >= 0 && frames >= 0 && offset + frames <= out.size)
        var done = 0
        while (done < frames) {
            val n = minOf(BLOCK, frames - done)
            renderBlock(out, offset + done, n)
            done += n
        }
        divider = ticks.divider.divider
        ticksEmitted = ticks.ticksEmitted
        samplePosition = position
        earconPlaying = earcon != null
        currentEarcon = earcon
        pendingEarconSnapshot = pendingEarcons.toList()
        chirpsStarted = chirp.chirps
    }

    private fun renderBlock(out: FloatArray, off: Int, n: Int) {
        drainCommands()
        if (position - lastUpdatePos > staleSamples) {
            vario.setIntensity(0.0); accent.setIntensity(0.0); chirp.setIntensity(0.0)
        }
        bTick.fill(0f, 0, n); bVario.fill(0f, 0, n); bAccent.fill(0f, 0, n); bChirp.fill(0f, 0, n)
        renderTicks(n)
        vario.render(bVario, 0, n, 1.0)
        accent.render(bAccent, 0, n, 1.0)
        chirp.render(bChirp, 0, n, 1.0)

        for (i in 0 until n) {
            val cont = bTick[i] * gTick.next() + bVario[i] * gVario.next() +
                bAccent[i] * gAccent.next() + bChirp[i] * gChirp.next()
            gDuck.target = duckTarget()
            val ec = nextEarconSample()
            val mixed = cont * gVolume.next() * gDuck.next() + ec * gEarconVolume.next()
            out[off + i] = SoftLimiter.apply(mixed.toFloat())
        }
        position += n
    }

    private fun duckTarget(): Double {
        if (muted) return 0.0
        var d = 1.0
        if (earcon != null) d *= 0.25
        if (speechDucked) d *= 0.35
        return d
    }

    private fun drainCommands() {
        while (true) {
            when (val c = commands.poll() ?: return) {
                is SetModeCmd -> if (c.mode != mode) {
                    mode = c.mode
                    if (!usesTicks(mode)) ticks.clear()
                    applyModeGains()
                }
                is SetVolumeCmd -> {
                    gVolume.target = c.volume.toDouble()
                    gEarconVolume.target = earconVolumeFor(c.volume.toDouble())
                }
                is SetMutedCmd -> muted = c.muted
                is SetDuckedCmd -> speechDucked = c.ducked
                is UpdateCmd -> applyUpdate(c)
                is EarconCmd -> enqueueEarcon(c.earcon)
                ResetCmd -> {
                    ticks.clear()
                    lastUpdatePos = Long.MIN_VALUE / 2
                    vario.setIntensity(0.0); accent.setIntensity(0.0); chirp.setIntensity(0.0)
                }
                ClearOutputCmd -> {
                    // Only issued while nothing is audible (before output restarts), so hard
                    // resets can't click.
                    ticks.clear()
                    clickCount = 0
                    earcon = null; earconFade = -1; pendingEarcons.clear()
                    lastUpdatePos = Long.MIN_VALUE / 2
                    vario.reset(); accent.reset(); chirp.reset()
                }
            }
        }
    }

    private fun applyUpdate(c: UpdateCmd) {
        lastUpdatePos = position
        val intensity = if (c.intensity.isFinite()) c.intensity.coerceIn(0.0, 1.0) else 0.0
        vario.setIntensity(intensity)
        accent.setIntensity(intensity)
        chirp.setIntensity(intensity)
        if (!usesTicks(mode)) return
        val intervalSamples = c.intervalMs * sampleRate / 1000
        if (c.counts != null && intervalSamples > 0) {
            ticks.onCounts(position, c.counts, intervalSamples)
        } else {
            ticks.onRate(position, c.rateCps)
        }
    }

    private fun applyModeGains() {
        gTick.target = when (mode) {
            SoundMode.GEIGER -> 0.85
            SoundMode.MIXED -> 0.45
            else -> 0.0
        }
        gVario.target = if (mode == SoundMode.VARIO) 0.5 else 0.0
        gAccent.target = if (mode == SoundMode.MIXED) 0.32 else 0.0
        gChirp.target = if (mode == SoundMode.ANOMALY_ONLY) 0.55 else 0.0
    }

    private fun renderTicks(n: Int) {
        val end = position + n
        val count = ticks.collect(position, end, newTicks)
        val soft = mode == SoundMode.MIXED
        for (k in 0 until count) {
            if (clickCount == MAX_ACTIVE_CLICKS) break // pathological pile-up: drop
            clickStart[clickCount] = newTicks[k]
            clickSoft[clickCount] = soft
            clickCount++
        }
        var w = 0
        for (k in 0 until clickCount) {
            val shape = if (clickSoft[k]) softClick.samples else hardClick.samples
            val start = clickStart[k]
            val from = maxOf(start, position)
            val to = minOf(start + shape.size, end)
            var p = from
            while (p < to) {
                bTick[(p - position).toInt()] += shape[(p - start).toInt()]
                p++
            }
            if (start + shape.size > end) { // still sounding in the next block
                clickStart[w] = start; clickSoft[w] = clickSoft[k]; w++
            }
        }
        clickCount = w
    }

    private fun enqueueEarcon(e: Earcon) {
        val current = earcon
        when {
            current == null -> startEarcon(e)
            e.priority > current.priority && earconFade < 0 -> {
                earconFade = earconFadeLen
                pendingEarcons.remove(e)
                pendingEarcons.add(0, e)
            }
            e != current && e !in pendingEarcons -> {
                if (pendingEarcons.size >= MAX_PENDING_EARCONS) {
                    // Full: evict the least important, most recently queued earcon (the list's
                    // tail) if the new one outranks it, so an alarm is never crowded out.
                    if (pendingEarcons.last().priority >= e.priority) return
                    pendingEarcons.removeAt(pendingEarcons.lastIndex)
                }
                // Pending list sorted by priority, FIFO within equal priority.
                val idx = pendingEarcons.indexOfFirst { it.priority < e.priority }
                if (idx < 0) pendingEarcons.add(e) else pendingEarcons.add(idx, e)
            }
        }
    }

    private fun startEarcon(e: Earcon) {
        earcon = e; earconPos = 0; earconFade = -1
    }

    private fun nextEarconSample(): Float {
        val e = earcon ?: return 0f
        val pcm = earconPcm.getValue(e)
        var s = pcm[earconPos++]
        if (earconFade >= 0) {
            s *= earconFade.toFloat() / earconFadeLen
            if (earconFade-- == 0) {
                finishEarcon()
                return s
            }
        }
        if (earconPos >= pcm.size) finishEarcon()
        return s
    }

    private fun finishEarcon() {
        earcon = null
        earconFade = -1
        if (pendingEarcons.isNotEmpty()) startEarcon(pendingEarcons.removeAt(0))
    }

    private fun earconVolumeFor(v: Double) = maxOf(v, MIN_EARCON_VOLUME.toDouble())

    private fun usesTicks(m: SoundMode) = m == SoundMode.GEIGER || m == SoundMode.MIXED

    companion object {
        /** Intensity at which the anomaly chirp fires; equals the hotspot threshold (see [IntensityMap]). */
        const val ANOMALY_INTENSITY = 0.25

        /** Earcons never play quieter than this fraction of full scale, whatever the tick volume. */
        const val MIN_EARCON_VOLUME = 0.6f

        private const val DEFAULT_VOLUME = 0.7
        private const val BLOCK = 512
        private const val MAX_ACTIVE_CLICKS = 64
        private const val MAX_PENDING_EARCONS = 4
    }
}

/** Reference mapping from significance to the synth's `intensity`. Pure functions. */
object IntensityMap {
    /**
     * Maps a z-score (σ above background) to intensity 0..1:
     * - ≤ 1 σ → 0 (normal statistical wobble is silent);
     * - `hotspotSigma` → [SonificationSynth.ANOMALY_INTENSITY];
     * - `4 × hotspotSigma` and above → 1.
     *
     * Piecewise linear in between.
     */
    fun fromSigma(sigma: Double, hotspotSigma: Double = 4.0): Double {
        if (!sigma.isFinite() || sigma <= 1.0) return 0.0
        val hs = hotspotSigma.coerceAtLeast(1.5)
        val a = SonificationSynth.ANOMALY_INTENSITY
        return if (sigma <= hs) {
            a * (sigma - 1.0) / (hs - 1.0)
        } else {
            (a + (1 - a) * (sigma - hs) / (3 * hs)).coerceAtMost(1.0)
        }
    }
}
