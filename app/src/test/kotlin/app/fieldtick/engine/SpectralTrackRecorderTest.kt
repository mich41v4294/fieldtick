package app.fieldtick.engine

import app.fieldtick.data.db.SessionSpectrumRow
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

class SpectralTrackRecorderTest {
    private var elapsed = 0L
    private var wall = 1_700_000_000_000L
    private var seconds = 0L
    private var perRead = 5L
    private var readCostMs = 200L
    private var failNext = 0
    private var block: SpectralSkip? = null
    private val saved = ArrayList<SessionSpectrumRow>()
    private var total = LongArray(8)

    private fun spectrum() = Spectrum(durationS = seconds, a0 = 0.0, a1 = 3.0, a2 = 0.0, counts = total.copyOf())

    private fun recorder(interval: Int = 20, full: Boolean = false) = SpectralTrackRecorder(
        sessionId = 9, intervalS = { interval }, elapsedMs = { elapsed }, wallMs = { wall },
        blocked = { block },
        read = {
            if (failNext > 0) { failNext--; elapsed += readCostMs; wall += readCostMs; throw IllegalStateException("link") }
            elapsed += readCostMs; wall += readCostMs
            spectrum()
        },
        save = { saved += it; !full },
    )

    /** Lets [s] seconds pass: the detector counts [perRead] counts per second into channel 3, one tick per second. */
    private suspend fun SpectralTrackRecorder.run(s: Int) {
        repeat(s) {
            elapsed += 1_000; wall += 1_000; seconds += 1
            total[3] += perRead
            tick()
        }
    }

    @Test fun firstReadOnlyBaselinesThenSlicesAddUpToTheAccumulatedSpectrum() = runBlocking {
        total[3] = 100_000; seconds = 7_200 // the detector's spectrum holds hours from before the walk
        val r = recorder()
        r.run(100)
        // Baseline after ~5 s, then a slice about every 20 s: nothing of the earlier 100 000 counts is in a slice.
        assertThat(saved.size).isAtLeast(3)
        assertThat(saved.sumOf { it.totalCounts }).isAtMost(5L * 100)
        assertThat(saved.all { it.sessionId == 9L && it.channels == 8 }).isTrue()
        assertThat(saved.zipWithNext().all { (a, b) -> b.startWallMs == a.endWallMs }).isTrue()
        assertThat(saved.all { it.liveTimeS in 15.0..25.0 }).isTrue()
        assertThat(saved.first().counts[3]).isEqualTo((saved.first().liveTimeS * 5).toLong())
    }

    @Test fun anAlarmHoldsTheReadBackThenTheSliceCoversTheWholeWait() = runBlocking {
        val r = recorder()
        r.run(30)
        val before = saved.size
        block = SpectralSkip.ALARM
        r.run(60)
        assertThat(saved).hasSize(before)
        assertThat(r.stats().skipped[SpectralSkip.ALARM]).isGreaterThan(30)
        block = null
        r.run(2)
        assertThat(saved).hasSize(before + 1)
        assertThat(saved.last().liveTimeS).isAtLeast(60.0)
    }

    @Test fun aSpectrumResetKeepsWhatWasGatheredSinceAndFlagsTheSlice() = runBlocking {
        val r = recorder()
        r.run(30)
        total = LongArray(8); seconds = 0 // the user reset the detector's spectrum
        r.run(25)
        val flagged = saved.filter { it.flags and SessionSpectrumRow.FLAG_AFTER_RESET != 0 }
        assertThat(flagged).hasSize(1)
        assertThat(flagged.single().liveTimeS).isAtMost(25.0)
        assertThat(flagged.single().counts.all { it >= 0 }).isTrue()
    }

    @Test fun aChangedChannelCountStartsANewBaselineWithoutASlice() = runBlocking {
        val r = recorder()
        r.run(30)
        val before = saved.size
        total = LongArray(16)
        r.run(21) // the read right after the change is the new baseline
        assertThat(saved).hasSize(before)
        r.run(22)
        assertThat(saved.size).isEqualTo(before + 1)
        assertThat(saved.last().channels).isEqualTo(16)
    }

    @Test fun aSlowReadStretchesTheIntervalAndFastReadsRestoreIt() = runBlocking {
        val r = recorder(interval = 20)
        readCostMs = 4_000
        r.run(60)
        assertThat(r.stats().effectiveIntervalS).isAtLeast(40)
        readCostMs = 150
        r.run(600)
        assertThat(r.stats().effectiveIntervalS).isEqualTo(20)
    }

    @Test fun failuresBackOffExponentiallyAndNeverThrow() = runBlocking {
        val r = recorder()
        failNext = 3
        r.run(200)
        assertThat(r.stats().failures).isEqualTo(3)
        // The waits double after each failure (40 s, 80 s, 160 s): no read got through meanwhile.
        assertThat(r.stats().reads).isAtMost(1)
        r.run(300)
        assertThat(saved).isNotEmpty()
    }

    @Test fun aFullSessionDoesNotCountTheSlice() = runBlocking {
        val r = recorder(full = true)
        r.run(60)
        assertThat(saved).isNotEmpty()
        assertThat(r.stats().slices).isEqualTo(0)
    }

    @Test fun theIntervalIsClampedToTheSupportedRange() = runBlocking {
        val r = recorder(interval = 1)
        r.run(60)
        assertThat(r.stats().effectiveIntervalS).isEqualTo(10)
    }
}
