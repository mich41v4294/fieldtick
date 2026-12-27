package app.fieldtick.data

import android.database.sqlite.SQLiteConstraintException
import android.util.Log
import androidx.room.withTransaction
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.SessionEvent
import app.fieldtick.location.TrackBuilder
import app.fieldtick.location.TrackConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.GeoFix
import app.fieldtick.model.Sample
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Tuning for [SessionRecorder]. */
data class RecorderConfig(
    /** Flush buffered rows at least this often. */
    val flushIntervalMs: Long = 2_000,
    /** …or as soon as this many samples are buffered. */
    val flushBatchSize: Int = 50,
    /** Dose-rate gaps longer than this (e.g. BLE outage) are not integrated into the session dose. */
    val maxDoseGapMs: Long = 10_000,
    /** A fix older than this relative to the sample is not attached to it (position unknown). */
    val maxFixAgeMs: Long = 10_000,
    /** Safety valve if the DB keeps failing: oldest unflushed samples beyond this are dropped. */
    val maxBufferedSamples: Int = 100_000,
    val track: TrackConfig = TrackConfig(),
)

/** Live running statistics of a recording session. */
data class SessionStats(
    val sampleCount: Int = 0,
    val maxDoseRate: Double = 0.0,
    val maxCps: Double = 0.0,
    val sessionDoseMicroSv: Double = 0.0,
    val distanceM: Double = 0.0,
    val lastSampleWallMs: Long? = null,
    /** Rows written so far (lags [sampleCount] by at most one flush). */
    val flushedSamples: Int = 0,
    /** Consecutive failed flushes (0 = healthy). */
    val flushFailures: Int = 0,
    /** Readings rejected (non-finite cps/dose) or rows dropped after repeated DB failures. */
    val droppedInvalid: Int = 0,
)

/**
 * Buffered, non-blocking writer for one session.
 *
 * - [append]/[event] never suspend or block: they enqueue into an unbounded channel and return.
 * - A single consumer on the IO dispatcher batches rows and writes them in one transaction every
 *   [RecorderConfig.flushIntervalMs] or [RecorderConfig.flushBatchSize] samples, together with the
 *   running stats on the session row — so after a crash at most ~2 s of data is lost and the session
 *   row is nearly up to date. A failed flush keeps the rows and retries on the next tick.
 * - [finish] drains everything, writes `endWallMs`, and closes the recorder.
 *
 * Obtain via [SessionRepository.startSession]; do not construct directly.
 */
class SessionRecorder internal constructor(
    val sessionId: Long,
    private val db: FieldTickDatabase,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val config: RecorderConfig,
    private val nowWallMs: () -> Long,
    /** Stats of the stored part of a resumed session (all zero for a new one): the recorder continues from them. */
    initial: SessionStats = SessionStats(),
    /** This recorder continues an interrupted session (see [SessionRepository.startSession]). */
    val resumed: Boolean = false,
    private val onClosed: (SessionRecorder) -> Unit,
) {
    private sealed interface Cmd {
        class Row(val sample: Sample, val fix: GeoFix?, val pressureHpa: Double?) : Cmd
        class Ev(val event: SessionEvent) : Cmd
        class Background(val cps: Double?, val microSvH: Double?, val capturedAt: Long?) : Cmd
        data object Tick : Cmd
        class Flush(val done: CompletableDeferred<Unit>) : Cmd
        class Finish(val endWallMs: Long?, val done: CompletableDeferred<Unit>) : Cmd
    }

    private val channel = Channel<Cmd>(Channel.UNLIMITED)
    private val _stats = MutableStateFlow(initial)

    /** Running stats (updated as rows are consumed, not only on flush). */
    val stats: StateFlow<SessionStats> = _stats.asStateFlow()

    @Volatile var isClosed: Boolean = false
        private set

    // Consumer-confined state.
    private val samples = ArrayList<SamplePoint>(config.flushBatchSize * 2)
    private val events = ArrayList<SessionEvent>()
    private val track = TrackBuilder(config.track)
    /** Track length already stored (a resumed session); the new track is added to it. */
    private val baseDistanceM = initial.distanceM
    private var prev: Sample? = null
    private var s = initial
    private var retryAtNanos = 0L

    private val ticker: Job = scope.launch(io) {
        while (isActive) {
            delay(config.flushIntervalMs)
            if (channel.trySend(Cmd.Tick).isClosed) break
        }
    }

    private val consumer: Job = scope.launch(io) {
        try {
            for (cmd in channel) {
                when (cmd) {
                    is Cmd.Row -> {
                        consume(cmd.sample, cmd.fix, cmd.pressureHpa)
                        if (samples.size >= config.flushBatchSize) flushBuffered()
                    }
                    is Cmd.Ev -> events += cmd.event
                    is Cmd.Background -> {
                        flushBuffered()
                        runCatchingDb { db.sessionDao().setBackground(sessionId, cmd.cps, cmd.microSvH, cmd.capturedAt) }
                    }
                    Cmd.Tick -> if (samples.isNotEmpty() || events.isNotEmpty()) flushBuffered()
                    is Cmd.Flush -> {
                        flushBuffered(force = true)
                        cmd.done.complete(Unit)
                    }
                    is Cmd.Finish -> {
                        withContext(NonCancellable) {
                            flushBuffered(force = true)
                            if (samples.isNotEmpty() || events.isNotEmpty()) flushBuffered(force = true) // one retry
                            val end = cmd.endWallMs ?: s.lastSampleWallMs ?: nowWallMs()
                            runCatchingDb { db.sessionDao().setEnd(sessionId, end) }
                        }
                        close() // before completing, so finish() callers observe the closed state
                        cmd.done.complete(Unit)
                        break
                    }
                }
            }
        } finally {
            close()
        }
    }

    /**
     * Enqueues a reading with the latest known [fix] (may be null) and, when the phone has a barometer, the current
     * air pressure [pressureHpa]. Never blocks.
     * @return false if the recorder is already closed.
     */
    fun append(sample: Sample, fix: GeoFix?, pressureHpa: Double? = null): Boolean =
        !isClosed && channel.trySend(Cmd.Row(sample, fix, pressureHpa)).isSuccess

    /** Enqueues a session event. Never blocks. */
    fun event(kind: String, level: AlarmLevel = AlarmLevel.NONE, payload: String = "", wallMs: Long = nowWallMs()): Boolean =
        !isClosed && channel.trySend(Cmd.Ev(SessionEvent(sessionId = sessionId, wallMs = wallMs, kind = kind, level = level, payload = payload))).isSuccess

    /** Stores the background used for this session (ordered with respect to buffered rows). */
    fun setBackground(cps: Double?, microSvH: Double?, capturedAt: Long?): Boolean =
        !isClosed && channel.trySend(Cmd.Background(cps, microSvH, capturedAt)).isSuccess

    /** Forces a flush and waits for it (e.g. before exporting a live session). No-op when closed. */
    suspend fun flush() {
        val done = CompletableDeferred<Unit>()
        if (isClosed || !channel.trySend(Cmd.Flush(done)).isSuccess) return
        done.await()
    }

    /**
     * Drains the buffer, writes the end time (default: last sample time, else now) and closes.
     * Idempotent; safe to call from any coroutine.
     */
    suspend fun finish(endWallMs: Long? = null) {
        val done = CompletableDeferred<Unit>()
        if (channel.trySend(Cmd.Finish(endWallMs, done)).isSuccess) done.await() else consumer.join()
    }

    // ---- consumer side ----

    private fun consume(sample: Sample, fix: GeoFix?, pressureHpa: Double?) {
        // SQLite stores NaN as NULL, which would violate NOT NULL and wedge every later flush.
        if (!sample.cps.isFinite() || !sample.doseRateMicroSvH.isFinite()) {
            s = s.copy(droppedInvalid = s.droppedInvalid + 1)
            _stats.value = s
            return
        }
        val usableFix = fix?.takeIf {
            sample.elapsedMs - it.elapsedMs <= config.maxFixAgeMs && it.lat.isFinite() && it.lon.isFinite()
        }
        if (usableFix != null) track.add(usableFix)
        val p = prev
        var dose = s.sessionDoseMicroSv
        if (p != null) {
            dose += SessionMath.doseIncrement(
                p.elapsedMs, p.wallMs, p.doseRateMicroSvH,
                sample.elapsedMs, sample.wallMs, sample.doseRateMicroSvH, config.maxDoseGapMs,
            )
        }
        prev = sample
        s = s.copy(
            sampleCount = s.sampleCount + 1,
            maxDoseRate = maxOf(s.maxDoseRate, sample.doseRateMicroSvH),
            maxCps = maxOf(s.maxCps, sample.cps),
            sessionDoseMicroSv = dose,
            distanceM = baseDistanceM + track.distanceM,
            lastSampleWallMs = sample.wallMs,
        )
        _stats.value = s
        samples += SamplePoint(
            sessionId = sessionId,
            wallMs = sample.wallMs,
            elapsedMs = sample.elapsedMs,
            cps = sample.cps,
            cpsErrPct = sample.cpsErrPct.finiteOr0(),
            doseRateMicroSvH = sample.doseRateMicroSvH,
            doseRateErrPct = sample.doseRateErrPct.finiteOr0(),
            altitudeM = usableFix?.altitudeM?.takeIf { it.isFinite() },
            pressureHpa = pressureHpa?.takeIf { it.isFinite() },
            lat = usableFix?.lat,
            lon = usableFix?.lon,
            accuracyM = usableFix?.accuracyM?.takeIf { it.isFinite() },
        )
        if (samples.size > config.maxBufferedSamples) {
            val drop = samples.size - config.maxBufferedSamples
            samples.subList(0, drop).clear()
            Log.w(TAG, "Session $sessionId: dropped $drop unflushed samples (DB failing)")
        }
    }

    private suspend fun flushBuffered(force: Boolean = false) {
        if (samples.isEmpty() && events.isEmpty() && s.flushedSamples == s.sampleCount) return
        // While failing, back off instead of retrying on every append/tick.
        if (!force && s.flushFailures > 0 && System.nanoTime() < retryAtNanos) return
        val rows = ArrayList(samples)
        val evs = ArrayList(events)
        val stats = s
        val error = tryDb {
            db.withTransaction {
                if (rows.isNotEmpty()) db.sampleDao().insertAll(rows)
                if (evs.isNotEmpty()) db.eventDao().insertAll(evs)
                db.sessionDao().updateStats(
                    sessionId, stats.maxDoseRate, stats.maxCps, stats.sessionDoseMicroSv, stats.distanceM,
                    stats.flushedSamples + rows.size,
                )
            }
        }
        if (error == null) {
            samples.subList(0, rows.size).clear()
            events.subList(0, evs.size).clear()
            if (s.flushFailures > 0) Log.i(TAG, "Session $sessionId: DB writes recovered after ${s.flushFailures} failures")
            s = s.copy(flushedSamples = s.flushedSamples + rows.size, flushFailures = 0)
        } else {
            val failures = s.flushFailures + 1
            s = s.copy(flushFailures = failures)
            if (failures == 1 || failures % 20 == 0) Log.e(TAG, "Session $sessionId: flush failed ($failures×), ${samples.size} rows buffered", error)
            val backoffMs = minOf(config.flushIntervalMs shl minOf(failures, 5), MAX_BACKOFF_MS)
            retryAtNanos = System.nanoTime() + backoffMs * 1_000_000
            // Only a constraint violation means "some row is unwritable"; anything else (disk full, I/O)
            // is systemic and everything stays buffered for the next attempt.
            if (error.isConstraintViolation()) salvageRowByRow()
        }
        _stats.value = s
    }

    /**
     * After a constraint violation: inserts rows one by one and drops only those that violate a
     * constraint. Stops (keeping the rest buffered) at the first non-constraint error.
     */
    private suspend fun salvageRowByRow() {
        var written = 0
        var dropped = 0
        val sampleIt = samples.iterator()
        while (sampleIt.hasNext()) {
            val e = tryDb { db.sampleDao().insertAll(listOf(sampleIt.next())) }
            when {
                e == null -> { written++; sampleIt.remove() }
                e.isConstraintViolation() -> { dropped++; sampleIt.remove() }
                else -> break
            }
        }
        val eventIt = events.iterator()
        while (eventIt.hasNext()) {
            val e = tryDb { db.eventDao().insertAll(listOf(eventIt.next())) }
            when {
                e == null -> eventIt.remove()
                e.isConstraintViolation() -> { dropped++; eventIt.remove() }
                else -> break
            }
        }
        val st = s.copy(flushedSamples = s.flushedSamples + written, droppedInvalid = s.droppedInvalid + dropped)
        val statsErr = tryDb {
            db.sessionDao().updateStats(sessionId, st.maxDoseRate, st.maxCps, st.sessionDoseMicroSv, st.distanceM, st.flushedSamples)
        }
        s = if (statsErr == null && samples.isEmpty() && events.isEmpty()) st.copy(flushFailures = 0) else st
        Log.w(TAG, "Session $sessionId: salvaged $written rows, dropped $dropped unwritable rows")
    }

    /** Runs a DB block on [io]; returns the exception instead of throwing (cancellation still propagates). */
    private suspend fun tryDb(block: suspend () -> Unit): Exception? = try {
        withContext(io) { block() }
        null
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        e
    }

    private suspend fun runCatchingDb(block: suspend () -> Unit): Boolean {
        val e = tryDb(block) ?: return true
        Log.e(TAG, "Session $sessionId: DB write failed", e)
        return false
    }

    private fun Throwable.isConstraintViolation(): Boolean =
        generateSequence(this) { it.cause }.take(8).any { it is SQLiteConstraintException }

    private fun close() {
        if (!isClosed) {
            isClosed = true
            channel.close()
            ticker.cancel()
            onClosed(this)
        }
        // Release anyone waiting on commands queued behind Finish (rows after finish are discarded).
        while (true) {
            val cmd = channel.tryReceive().getOrNull() ?: break
            when (cmd) {
                is Cmd.Flush -> cmd.done.complete(Unit)
                is Cmd.Finish -> cmd.done.complete(Unit)
                else -> Unit
            }
        }
    }

    private fun Double.finiteOr0() = if (isFinite()) this else 0.0

    private companion object {
        const val TAG = "SessionRecorder"
        const val MAX_BACKOFF_MS = 30_000L
    }
}
