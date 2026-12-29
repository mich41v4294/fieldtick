package app.fieldtick.engine

import app.fieldtick.data.db.SessionSpectrumRow

/** Why a due spectrum read was held back this tick (it is tried again on the next tick; nothing is skipped for good). */
enum class SpectralSkip { ALARM, HOTSPOT, ROCK, BUSY, LINK, DATA_LATE }

/** What the recorder counted since it started; for the diagnostics log and tests. */
data class SpectralStats(
    val reads: Int = 0,
    val slices: Int = 0,
    val failures: Int = 0,
    val maxReadMs: Long = 0,
    val skipped: Map<SpectralSkip, Int> = emptyMap(),
    /** Current stretch between reads, s (the setting, stretched when reads are slow or failing). */
    val effectiveIntervalS: Long = 0,
)

/**
 * Saves the detector's spectrum along the walk while a session records ("spectrum along the walk",
 * docs/design/SPECTRUM_ANALYSIS.md): every N seconds it reads the detector's spectrum and stores the **difference** to
 * the previous read as one [SessionSpectrumRow]. The first read of a recording only sets the baseline, because the
 * detector's spectrum holds everything since its last reset, not this walk.
 *
 * Live data comes first. A read holds the link (the poll loop waits behind it, the detector buffers its records), so
 * [tick] reads only when nothing is happening that the user watches: no alarm (any level), no hotspot, no rock
 * measurement, no other bulk transfer, a connected link and fresh readings (a late poll means the link is already
 * struggling). A read that has to wait is retried on the next tick, never dropped. A slow read (over
 * [SLOW_READ_MS]) doubles the stretch between reads (up to 4×); fast reads bring it back. A failed read backs off
 * exponentially up to [MAX_BACKOFF_MS].
 *
 * A reset of the detector's spectrum in between (accumulation time goes backwards, a count decreases) keeps what was
 * gathered since the reset as a slice flagged [SessionSpectrumRow.FLAG_AFTER_RESET] (the same rule as the energy
 * calibration wizard's capture); a changed channel count starts a new baseline without a slice.
 *
 * Not thread-safe: the engine drives it from its own coroutine, one [tick] at a time.
 */
class SpectralTrackRecorder(
    private val sessionId: Long,
    private val intervalS: () -> Int,
    private val elapsedMs: () -> Long,
    private val wallMs: () -> Long,
    /** Null when a read may go ahead, else the reason to wait. */
    private val blocked: (nowElapsed: Long) -> SpectralSkip?,
    private val read: suspend () -> Spectrum,
    /** Stores a slice; false = the session is full or the write failed (reported, never thrown). */
    private val save: suspend (SessionSpectrumRow) -> Boolean,
    private val log: (String) -> Unit = {},
) {
    private var baseline: Spectrum? = null
    private var baselineWallMs = 0L
    private var nextDueElapsed: Long = Long.MIN_VALUE
    private var slowFactor = 1
    private var fastReads = 0
    private var failures = 0
    private var stats = SpectralStats()

    fun stats(): SpectralStats = stats.copy(effectiveIntervalS = effectiveIntervalMs() / 1_000)

    private fun effectiveIntervalMs(): Long = intervalS().coerceIn(MIN_INTERVAL_S, MAX_INTERVAL_S) * 1_000L * slowFactor

    /** Called about once a second. Returns once the due read (if any) has finished and been stored. */
    suspend fun tick() {
        val now = elapsedMs()
        if (nextDueElapsed == Long.MIN_VALUE) nextDueElapsed = now + effectiveIntervalMs().coerceAtMost(FIRST_READ_DELAY_MS)
        if (now < nextDueElapsed) return
        blocked(now)?.let { reason ->
            stats = stats.copy(skipped = stats.skipped + (reason to (stats.skipped[reason] ?: 0) + 1))
            return
        }
        val started = elapsedMs()
        val sp = try {
            read()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failures++
            stats = stats.copy(failures = stats.failures + 1)
            nextDueElapsed = elapsedMs() + minOf(effectiveIntervalMs() shl failures.coerceAtMost(6), MAX_BACKOFF_MS)
            log("spectrum along the walk: read failed (${e.message}), next try in ${(nextDueElapsed - elapsedMs()) / 1000} s")
            return
        }
        val took = elapsedMs() - started
        failures = 0
        val wall = wallMs()
        stats = stats.copy(reads = stats.reads + 1, maxReadMs = maxOf(stats.maxReadMs, took))
        adapt(took)
        nextDueElapsed = elapsedMs() + effectiveIntervalMs()

        val prev = baseline
        val prevWall = baselineWallMs
        baseline = sp
        baselineWallMs = wall
        if (prev == null || prev.channels != sp.channels) return
        val slice = slice(prev, sp, prevWall, wall) ?: return
        if (save(slice)) stats = stats.copy(slices = stats.slices + 1)
    }

    private fun adapt(tookMs: Long) {
        if (tookMs > SLOW_READ_MS) {
            fastReads = 0
            if (slowFactor < MAX_SLOW_FACTOR) {
                slowFactor *= 2
                log("spectrum along the walk: a read took $tookMs ms, reading every ${effectiveIntervalMs() / 1000} s from now on")
            }
        } else if (slowFactor > 1 && ++fastReads >= 3) {
            slowFactor /= 2
            fastReads = 0
        }
    }

    private fun slice(prev: Spectrum, cur: Spectrum, prevWall: Long, wall: Long): SessionSpectrumRow? {
        val delta = LongArray(cur.channels) { cur.counts[it] - prev.counts[it] }
        val reset = cur.durationS < prev.durationS || delta.any { it < 0 }
        val counts: LongArray
        val live: Double
        val start: Long
        if (reset) {
            counts = cur.counts
            live = cur.durationS.toDouble()
            start = maxOf(prevWall, wall - cur.durationS * 1_000L)
        } else {
            counts = delta
            live = (cur.durationS - prev.durationS).toDouble()
            start = prevWall
        }
        if (live <= 0.0 || wall <= start) return null
        return SessionSpectrumRow(
            sessionId = sessionId, startWallMs = start, endWallMs = wall, liveTimeS = live,
            a0 = cur.a0, a1 = cur.a1, a2 = cur.a2, a3 = cur.a3,
            channels = counts.size, totalCounts = counts.sum(),
            flags = if (reset) SessionSpectrumRow.FLAG_AFTER_RESET else 0,
            calSource = cur.provenance?.source?.code, counts = counts,
        )
    }

    companion object {
        const val MIN_INTERVAL_S = 10
        const val MAX_INTERVAL_S = 60

        /** The first read (the baseline) comes at most this long after the recording starts, so the first slice is not a whole interval late. */
        const val FIRST_READ_DELAY_MS = 5_000L

        /** A read slower than this doubles the stretch between reads (the poll loop waited this long behind it). */
        const val SLOW_READ_MS = 2_500L
        const val MAX_SLOW_FACTOR = 4
        const val MAX_BACKOFF_MS = 5 * 60_000L
    }
}
