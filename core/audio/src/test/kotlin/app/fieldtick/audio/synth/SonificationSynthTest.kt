package app.fieldtick.audio.synth

import app.fieldtick.model.SoundMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

class SonificationSynthTest {

    private val sr = 48_000

    /** Renders [ms] of audio in 10 ms blocks, returning all samples. */
    private fun SonificationSynth.run(ms: Int, onBlock: (Int) -> Unit = {}): FloatArray {
        val block = sr / 100
        val blocks = ms / 10
        val all = FloatArray(blocks * block)
        for (b in 0 until blocks) {
            onBlock(b * 10)
            render(all, b * block, block)
        }
        return all
    }

    private fun synth(mode: SoundMode, seed: Int = 1) =
        SonificationSynth(sr, Random(seed)).apply { setMode(mode); setVolume(1f) }

    @Test
    fun poissonTickCountMatchesRate() {
        for (rate in listOf(3.0, 20.0)) {
            val s = synth(SoundMode.GEIGER, seed = rate.toInt())
            s.run(120_000) { t -> if (t % 500 == 0) s.update(rate, null, 0.0, 500) }
            val expected = rate * 120
            val sigma = sqrt(expected)
            assertThat(s.ticksEmitted.toDouble()).isWithin(5 * sigma).of(expected)
            assertThat(s.divider).isEqualTo(1)
        }
    }

    @Test
    fun exactCountModePlaysExactlyTheCounts() {
        val s = synth(SoundMode.GEIGER)
        val counts = longArrayOf(7, 0, 12, 3, 9, 15, 1, 0, 4, 11)
        s.run(6_000) { t ->
            if (t % 500 == 0 && t / 500 < counts.size) s.update(counts[t / 500] * 2.0, counts[t / 500], 0.0, 500)
        }
        assertThat(s.ticksEmitted).isEqualTo(counts.sum())
    }

    @Test
    fun dividerKeepsTickRateReadableAndCarriesRemainder() {
        val s = synth(SoundMode.GEIGER)
        // 200 cps → divider 8 (25 tick/s).
        val perInterval = 100L
        val intervals = 40
        s.run(intervals * 500 + 1_000) { t ->
            if (t % 500 == 0 && t / 500 < intervals) s.update(200.0, perInterval, 0.0, 500)
        }
        assertThat(s.divider).isEqualTo(8)
        // Total counts 4000, all at divider 8 after the first batch (which switched up first).
        assertThat(s.ticksEmitted).isEqualTo(intervals * perInterval / 8)
    }

    @Test
    fun dividerHysteresisDoesNotFlap() {
        val d = TickDivider()
        var changes = 0
        var last = d.divider
        var now = 0L
        // Oscillate around the up threshold 32 cps.
        repeat(200) { i ->
            now += 500
            d.update(if (i % 2 == 0) 30.0 else 34.0, now)
            if (d.divider != last) { changes++; last = d.divider }
        }
        assertThat(changes).isEqualTo(1)
        assertThat(d.divider).isEqualTo(2)
        // Falls back only when the divided rate goes below 12 and after the dwell.
        d.update(20.0, now + 100)
        assertThat(d.divider).isEqualTo(2)
        d.update(20.0, now + 5_000)
        assertThat(d.divider).isEqualTo(1)
    }

    @Test
    fun dividerJumpsSeveralLevelsAtOnceButFallsOneLevelPerDwell() {
        val d = TickDivider()
        assertThat(d.update(1_000.0, 0)).isEqualTo(32)
        assertThat(d.update(10.0, 100)).isEqualTo(32)
        assertThat(d.update(10.0, 1_600)).isEqualTo(16)
        assertThat(d.update(10.0, 1_700)).isEqualTo(16)
        assertThat(d.update(10.0, 3_100)).isEqualTo(8)
    }

    @Test
    fun rateModeStopsTickingWhenUpdatesStop() {
        val s = synth(SoundMode.GEIGER)
        s.update(30.0, null, 0.0, 500)
        s.run(2_500)
        val afterStale = s.ticksEmitted
        s.run(5_000)
        assertThat(s.ticksEmitted).isEqualTo(afterStale)
        assertThat(afterStale).isGreaterThan(20)
    }

    @Test
    fun outputNeverLeavesUnitRange() {
        for (mode in SoundMode.entries) {
            val s = synth(mode)
            val rnd = Random(9)
            val out = s.run(8_000) { t ->
                if (t % 100 == 0) {
                    s.update(5_000.0, if (t % 200 == 0) 2_500 else null, rnd.nextDouble(), 500)
                }
                if (t % 300 == 0) s.playEarcon(Earcon.entries[rnd.nextInt(Earcon.entries.size)])
            }
            for (x in out) assertThat(abs(x)).isLessThan(1f)
            assertThat(out.any { it.isNaN() }).isFalse()
        }
    }

    @Test
    fun toneLayersAreClickFreeUnderAbruptParameterChanges() {
        // Ticks are steep by design, so this applies to tone layers, mode switches and volume.
        val modes = listOf(SoundMode.VARIO, SoundMode.ANOMALY_ONLY, SoundMode.OFF)
        val s = synth(SoundMode.VARIO)
        val rnd = Random(3)
        val out = s.run(20_000) { t ->
            if (t % 100 == 0) s.update(0.0, null, if (rnd.nextBoolean()) 1.0 else 0.0, 500)
            if (t % 700 == 0) s.setVolume(if (rnd.nextBoolean()) 1f else 0.05f)
            if (t % 1_300 == 0) s.setMode(modes[rnd.nextInt(modes.size)])
            if (t % 900 == 0) s.setMuted(rnd.nextBoolean())
            if (t % 1_100 == 0) s.setDucked(rnd.nextBoolean())
        }
        var maxDelta = 0f
        for (i in 1 until out.size) maxDelta = maxOf(maxDelta, abs(out[i] - out[i - 1]))
        // A 1760 Hz full-scale sine at 48 kHz moves at most 2π·1760/48000 ≈ 0.23 per sample;
        // our tones are ≤ 0.55 of full scale, so anything above 0.25 would be a discontinuity.
        assertThat(maxDelta).isLessThan(0.25f)
        assertThat(out.maxOf { abs(it) }).isGreaterThan(0.1f) // it did actually make sound
    }

    @Test
    fun varioIsSilentInDeadBandAndAudibleAbove() {
        val s = synth(SoundMode.VARIO)
        val quiet = s.run(2_000) { t -> if (t % 500 == 0) s.update(20.0, null, 0.01, 500) }
        assertThat(quiet.maxOf { abs(it) }).isLessThan(1e-4f)
        val loud = s.run(2_000) { t -> if (t % 500 == 0) s.update(20.0, null, 0.6, 500) }
        assertThat(loud.maxOf { abs(it) }).isGreaterThan(0.2f)
    }

    @Test
    fun anomalyChirpTriggersOnCrossingAndRepeatsAfterRefractory() {
        val s = synth(SoundMode.ANOMALY_ONLY)
        s.run(2_000) { t -> if (t % 500 == 0) s.update(20.0, null, 0.1, 500) }
        assertThat(s.chirpsStarted).isEqualTo(0)
        s.run(500) { t -> if (t % 500 == 0) s.update(20.0, null, 0.3, 500) }
        assertThat(s.chirpsStarted).isEqualTo(1)
        // Stays slightly above threshold: refractory ≈ 2.3 s → about 2 more in 5 s.
        s.run(5_000) { t -> if (t % 500 == 0) s.update(20.0, null, 0.3, 500) }
        assertThat(s.chirpsStarted).isIn(2..4)
        // Drop below, come back → immediate re-trigger.
        val before = s.chirpsStarted
        s.run(1_000) { t -> if (t % 500 == 0) s.update(20.0, null, 0.05, 500) }
        s.run(100) { t -> if (t == 0) s.update(20.0, null, 0.9, 500) }
        assertThat(s.chirpsStarted).isEqualTo(before + 1)
    }

    @Test
    fun muteSilencesTicksButNotEarcons() {
        val s = synth(SoundMode.GEIGER)
        s.setMuted(true)
        val muted = s.run(2_000) { t -> if (t % 500 == 0) s.update(30.0, 15, 0.0, 500) }
        // After the 30 ms duck glide, nothing.
        assertThat(muted.copyOfRange(sr * 3 / 10, muted.size).maxOf { abs(it) }).isLessThan(1e-3f)
        s.playEarcon(Earcon.NOTICE)
        val ec = s.run(300)
        assertThat(ec.maxOf { abs(it) }).isGreaterThan(0.2f)
    }

    @Test
    fun higherPriorityEarconPreemptsAndLowerQueues() {
        val s = synth(SoundMode.OFF)
        s.playEarcon(Earcon.FIND_MARKED)
        s.run(20)
        s.playEarcon(Earcon.DANGER)
        s.playEarcon(Earcon.NOTICE) // queued after DANGER
        val danger = EarconLibrary.durationMs(Earcon.DANGER)
        val notice = EarconLibrary.durationMs(Earcon.NOTICE)
        s.run(danger + 50)
        assertThat(s.earconPlaying).isTrue() // NOTICE now
        s.run(notice + 50)
        assertThat(s.earconPlaying).isFalse()
    }

    @Test
    fun alarmEarconIsNeverCrowdedOutByAFullQueue() {
        val s = synth(SoundMode.OFF)
        s.playEarcon(Earcon.NOTICE)
        s.run(20)
        s.playEarcon(Earcon.WARNING) // preempts NOTICE (fading)
        s.playEarcon(Earcon.FIND_MARKED)
        s.playEarcon(Earcon.MUTED)
        s.playEarcon(Earcon.UNMUTED)
        s.playEarcon(Earcon.ROCK_SETTLED) // queue now full
        s.playEarcon(Earcon.DANGER) // must evict a confirmation, not be dropped
        // DANGER jumps ahead of WARNING: after NOTICE's 10 ms fade, DANGER plays first.
        s.run(30)
        assertThat(s.currentEarcon).isEqualTo(Earcon.DANGER)
        assertThat(s.pendingEarconSnapshot.first()).isEqualTo(Earcon.WARNING)
        // UNMUTED (newest, lowest priority) was evicted; ROCK_SETTLED was rejected as a peer.
        assertThat(s.pendingEarconSnapshot).containsExactly(Earcon.WARNING, Earcon.FIND_MARKED, Earcon.MUTED).inOrder()
        s.run(5_000)
        assertThat(s.earconPlaying).isFalse()
    }

    @Test
    fun discardedInputNeverPlaysInABurst() {
        val s = synth(SoundMode.GEIGER)
        // Simulate 10 minutes of readings queued while not rendering.
        repeat(1_200) { s.update(20.0, 10, 0.0, 500) }
        s.playEarcon(Earcon.NOTICE)
        s.discardPendingInput()
        s.setVolume(1f) // settings survive
        s.run(1_000)
        assertThat(s.ticksEmitted).isEqualTo(0)
        assertThat(s.earconPlaying).isFalse()
    }

    @Test
    fun earconCutOffAtSessionEndDoesNotResumeNextSession() {
        val s = synth(SoundMode.GEIGER)
        s.playEarcon(Earcon.CONNECTION_LOST)
        s.playEarcon(Earcon.FIND_MARKED)
        s.run(100) // session ends mid-earcon (render thread stops)
        assertThat(s.earconPlaying).isTrue()
        s.discardPendingInput() // engine.start() of the next session
        s.run(50)
        assertThat(s.earconPlaying).isFalse()
        assertThat(s.pendingEarconSnapshot).isEmpty()
        s.playEarcon(Earcon.NOTICE) // new-session earcons still play
        s.run(20)
        assertThat(s.currentEarcon).isEqualTo(Earcon.NOTICE)
    }

    @Test
    fun earconsHaveSensibleDistinctShapes() {
        for (e in Earcon.entries) {
            val d = EarconLibrary.durationMs(e)
            assertThat(d).isAtLeast(100)
            assertThat(d).isAtMost(1_200)
            val pcm = EarconLibrary.render(e, sr)
            assertThat(pcm.maxOf { abs(it) }).isLessThan(1f)
            assertThat(abs(pcm.first())).isLessThan(0.01f)
            assertThat(abs(pcm.last())).isLessThan(0.01f)
        }
        // Each earcon has a unique (note count, contour) signature.
        val signatures = Earcon.entries.map { e ->
            val sc = EarconLibrary.score(e)
            sc.size to sc.map { "${it.f0.toInt()}>${it.f1.toInt()}@${it.startMs}" }
        }
        assertThat(signatures.toSet()).hasSize(Earcon.entries.size)
    }

    @Test
    fun clickShapeHasNoDcAndQuietEdges() {
        for (f in listOf(1_700.0, 2_600.0)) {
            val c = ClickShape(sr, f)
            assertThat(c.samples.sum().toDouble()).isWithin(1e-4).of(0.0)
            assertThat(abs(c.samples.first())).isLessThan(0.01f)
            assertThat(abs(c.samples.last())).isLessThan(0.01f)
            assertThat(c.length * 1000.0 / sr).isIn(com.google.common.collect.Range.closed(0.3, 1.5))
        }
    }

    @Test
    fun ticksArePlacedSampleAccuratelyAcrossBlockBoundaries() {
        // Rendering the same seeded stream in odd block sizes must give identical output.
        fun render(blockSize: Int): FloatArray {
            val s = SonificationSynth(sr, Random(42)).apply { setMode(SoundMode.GEIGER); setVolume(1f) }
            s.update(25.0, 12, 0.0, 500)
            val out = FloatArray(sr / 2)
            var pos = 0
            while (pos < out.size) {
                val n = minOf(blockSize, out.size - pos)
                s.render(out, pos, n); pos += n
            }
            return out
        }
        val a = render(480)
        val b = render(37)
        assertThat(a.toList()).isEqualTo(b.toList())
        assertThat(a.count { abs(it) > 0.3f }).isGreaterThan(5)
    }

    @Test
    fun intensityMapAnchors() {
        assertThat(IntensityMap.fromSigma(0.5)).isEqualTo(0.0)
        assertThat(IntensityMap.fromSigma(4.0, 4.0)).isWithin(1e-9).of(SonificationSynth.ANOMALY_INTENSITY)
        assertThat(IntensityMap.fromSigma(16.0, 4.0)).isWithin(1e-9).of(1.0)
        assertThat(IntensityMap.fromSigma(100.0, 4.0)).isEqualTo(1.0)
        assertThat(IntensityMap.fromSigma(Double.NaN)).isEqualTo(0.0)
    }

    @Test
    fun softLimiterIsContinuousAndBounded() {
        assertThat(SoftLimiter.apply(0.5f)).isEqualTo(0.5f)
        assertThat(SoftLimiter.apply(100f)).isLessThan(1f)
        assertThat(SoftLimiter.apply(-100f)).isGreaterThan(-1f)
        val k = SoftLimiter.KNEE
        assertThat(SoftLimiter.apply(k + 1e-4f) - SoftLimiter.apply(k)).isWithin(2e-4f).of(1e-4f)
    }
}
