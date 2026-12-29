package app.fieldtick.data

import androidx.room.withTransaction
import app.fieldtick.data.db.ChartPoint
import app.fieldtick.data.db.DEFAULT_DRIVER
import app.fieldtick.data.db.EventKinds
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.HeatCell
import app.fieldtick.data.db.OriginSession
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SessionEvent
import app.fieldtick.data.db.SessionSummary
import app.fieldtick.data.storage.FileStore
import app.fieldtick.location.TrackBuilder
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.GeoFix
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.max

/** Sessions, their samples/events, and the single active [SessionRecorder]. */
class SessionRepository internal constructor(
    private val db: FieldTickDatabase,
    private val files: FileStore,
    private val appScope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val recorderConfig: RecorderConfig = RecorderConfig(),
    private val nowWallMs: () -> Long = System::currentTimeMillis,
) {
    private val sessions = db.sessionDao()
    private val sampleDao = db.sampleDao()
    private val eventDao = db.eventDao()
    private val startMutex = Mutex()
    private val _active = MutableStateFlow<SessionRecorder?>(null)

    /** The recorder of the currently recording session, or null. */
    val activeRecorder: StateFlow<SessionRecorder?> = _active.asStateFlow()

    /**
     * Creates a session row and returns its recorder. If another session is recording it is finished
     * first (only one recording at a time).
     *
     * @param deviceSerial vendor serial (display/export).
     * @param deviceDriver detector driver id (`"radiacode"`, `"simulator"`, `"scinticore"`, …).
     * @param deviceKey the driver's storage key for per-device lookups; blank = [deviceSerial] (RadiaCode/simulator).
     * @param firmwareBuild detector firmware build identifier, alongside the application version in [firmware].
     *
     * With [resumeWithinMs] > 0 an *interrupted* session is continued instead of starting a new one: the most
     * recent session, if it was recorded with the same detector (same [deviceKey], blank = [deviceSerial]), its recording was cut off
     * rather than stopped (still open, or closed by crash recovery with nothing written after that), and its
     * last sample is at most [resumeWithinMs] old. Its row is reopened (a [EventKinds.RESUMED] event marks the
     * gap) and the recorder continues its stats. So a process restart or reboot mid-walk doesn't split the walk.
     */
    suspend fun startSession(
        deviceSerial: String,
        deviceModel: String,
        firmware: String,
        name: String = "",
        isPrivate: Boolean = true,
        backgroundCps: Double? = null,
        backgroundMicroSvH: Double? = null,
        backgroundCapturedAt: Long? = null,
        deviceDriver: String = DEFAULT_DRIVER,
        deviceKey: String = "",
        firmwareBuild: String? = null,
        resumeWithinMs: Long = 0,
    ): SessionRecorder = startMutex.withLock {
        _active.value?.finish()
        if (resumeWithinMs > 0) {
            val resumed = withContext(io) { reopenInterrupted(deviceKey.ifBlank { deviceSerial }, resumeWithinMs, backgroundCps, backgroundMicroSvH, backgroundCapturedAt) }
            if (resumed != null) return@withLock newRecorder(resumed.id, resumed.stats, resumed = true)
        }
        val id = withContext(io) {
            // SessionDao.insert fills a blank deviceKey with the serial.
            sessions.insert(
                Session(
                    startWallMs = nowWallMs(), deviceSerial = deviceSerial, deviceModel = deviceModel, firmware = firmware,
                    name = name, isPrivate = isPrivate, backgroundCps = backgroundCps,
                    backgroundMicroSvH = backgroundMicroSvH, backgroundCapturedAt = backgroundCapturedAt,
                    deviceDriver = deviceDriver, deviceKey = deviceKey, firmwareBuild = firmwareBuild,
                ),
            )
        }
        newRecorder(id, SessionStats())
    }

    private fun newRecorder(id: Long, initial: SessionStats, resumed: Boolean = false): SessionRecorder {
        val recorder = SessionRecorder(id, db, appScope, io, recorderConfig, nowWallMs, initial, resumed) { closed ->
            _active.update { if (it === closed) null else it }
        }
        _active.value = recorder
        return recorder
    }

    private class Resumed(val id: Long, val stats: SessionStats)

    /** Under [startMutex], with no active recorder. See [startSession]. */
    private suspend fun reopenInterrupted(
        /** Storage key of the detector (RadiaCode: the serial); a session of another detector is never continued. */
        key: String,
        withinMs: Long,
        backgroundCps: Double?,
        backgroundMicroSvH: Double?,
        backgroundCapturedAt: Long?,
    ): Resumed? {
        // Whether or not start-up recovery already ran: close (and recompute) anything left open first, so the
        // candidate's row holds the stats of its stored samples.
        recoverUnfinishedLocked()
        val s = sessions.latest() ?: return null
        if (key.isBlank() || s.deviceKey.ifBlank { s.deviceSerial } != key) return null
        // A recording the user stopped has no RECOVERED event last; only a cut-off one is continued.
        if (eventDao.lastKind(s.id) != EventKinds.RECOVERED) return null
        val lastData = sampleDao.lastWallMs(s.id) ?: s.endWallMs ?: s.startWallMs
        val now = nowWallMs()
        if (now - lastData > withinMs || now < lastData - withinMs) return null
        db.withTransaction {
            sessions.reopen(s.id)
            if (backgroundCps != null) sessions.setBackground(s.id, backgroundCps, backgroundMicroSvH, backgroundCapturedAt)
            eventDao.insert(SessionEvent(sessionId = s.id, wallMs = now, kind = EventKinds.RESUMED, level = AlarmLevel.NONE))
        }
        val row = sessions.get(s.id) ?: return null
        return Resumed(
            s.id,
            SessionStats(
                sampleCount = row.sampleCount, maxDoseRate = row.maxDoseRate, maxCps = row.maxCps,
                sessionDoseMicroSv = row.sessionDoseMicroSv, distanceM = row.distanceM, lastSampleWallMs = lastData,
                flushedSamples = row.sampleCount,
            ),
        )
    }

    /** Finishes the active recording, if any. */
    suspend fun finishActive(endWallMs: Long? = null) {
        _active.value?.finish(endWallMs)
    }

    /**
     * Crash recovery — call once on app start (before starting a new session). Every session without
     * `endWallMs` that is not the active one gets its stats recomputed from stored samples and is closed
     * at its last sample time (or start time if empty). Returns the recovered session ids.
     */
    suspend fun recoverUnfinished(): List<Long> = startMutex.withLock {
        withContext(io) { recoverUnfinishedLocked() }
    }

    private suspend fun recoverUnfinishedLocked(): List<Long> {
        // Under startMutex: a session being started concurrently is either fully active or not yet inserted.
        val activeId = _active.value?.sessionId
        return sessions.unfinished().filter { it.id != activeId }.map { s ->
            recomputeStats(s.id)
            val end = sampleDao.lastWallMs(s.id) ?: s.startWallMs
            db.withTransaction {
                sessions.setEnd(s.id, end)
                eventDao.insert(SessionEvent(sessionId = s.id, wallMs = end, kind = EventKinds.RECOVERED, level = AlarmLevel.NONE))
            }
            s.id
        }
    }

    /** Recomputes max/dose/distance/count of a session from its samples (streams in pages). */
    suspend fun recomputeStats(sessionId: Long) = withContext(io) {
        val track = TrackBuilder(recorderConfig.track)
        var after = 0L
        var count = 0
        var maxDose = 0.0
        var maxCps = 0.0
        var dose = 0.0
        var prev: SamplePoint? = null
        while (true) {
            val page = sampleDao.page(sessionId, after, PAGE)
            if (page.isEmpty()) break
            for (p in page) {
                count++
                if (p.doseRateMicroSvH.isFinite()) maxDose = max(maxDose, p.doseRateMicroSvH)
                if (p.cps.isFinite()) maxCps = max(maxCps, p.cps)
                prev?.let { q ->
                    dose += SessionMath.doseIncrement(
                        q.elapsedMs, q.wallMs, q.doseRateMicroSvH, p.elapsedMs, p.wallMs, p.doseRateMicroSvH,
                        recorderConfig.maxDoseGapMs,
                    )
                }
                prev = p
                if (p.lat != null && p.lon != null) {
                    track.add(GeoFix(p.wallMs, p.elapsedMs, p.lat, p.lon, p.accuracyM ?: Float.NaN, p.altitudeM))
                }
            }
            after = page.last().rowId
        }
        sessions.updateStats(sessionId, maxDose, maxCps, dose, track.distanceM, count)
    }

    /**
     * Recomputes the stored stats of every finished session with [recomputeStats] (the same code path as the detail
     * view, so list and detail agree). The active recording is never touched; one failing session is logged and
     * skipped. Cooperative: cancellation stops it between sessions. Returns the number of sessions recomputed.
     */
    suspend fun recomputeAllFinishedStats(onFailure: (Long, Throwable) -> Unit = { _, _ -> }): Int = withContext(io) {
        var done = 0
        for (id in sessions.finishedIds()) {
            ensureActive()
            if (_active.value?.sessionId == id) continue
            try {
                recomputeStats(id)
                done++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure(id, e)
            }
            yield()
        }
        done
    }

    fun observeSessions(): Flow<List<SessionSummary>> = sessions.observeSummaries()
    fun observeSession(id: Long): Flow<Session?> = sessions.observe(id)
    fun observeOriginSessions(): Flow<List<OriginSession>> = sessions.observeOriginSessions()
    suspend fun getSession(id: Long): Session? = withContext(io) { sessions.get(id) }

    /** Links the session with [sessionUuid] to the group outing [outingId] (hex), or unlinks it with null. */
    suspend fun linkGroupOuting(sessionUuid: String, outingId: String?) = withContext(io) { sessions.setGroupOuting(sessionUuid, outingId) }

    /** Your sessions that took part in a group outing. */
    fun observeGroupSessions(): Flow<List<Session>> = sessions.observeGroupSessions()

    suspend fun sessionsOfGroupOuting(outingId: String): List<Session> = withContext(io) { sessions.forGroupOuting(outingId) }
    fun observeEvents(sessionId: Long): Flow<List<SessionEvent>> = eventDao.observe(sessionId)
    suspend fun events(sessionId: Long): List<SessionEvent> = withContext(io) { eventDao.all(sessionId) }

    /** All samples of a session in time order (≈30k rows max; fine for export). */
    suspend fun samples(sessionId: Long): List<SamplePoint> = withContext(io) { sampleDao.all(sessionId) }

    /** Keyset page of samples (insertion order) for streaming large exports. */
    suspend fun samplesPage(sessionId: Long, afterRowId: Long = 0, limit: Int = PAGE): List<SamplePoint> =
        withContext(io) { sampleDao.page(sessionId, afterRowId, limit) }

    /** Raw samples in a time window (e.g. the last minutes of a live session). */
    fun observeSamples(sessionId: Long, fromMs: Long, toMs: Long = Long.MAX_VALUE): Flow<List<SamplePoint>> =
        sampleDao.observeRange(sessionId, fromMs, toMs)

    /**
     * Chart data downsampled in SQL to at most ~[maxPoints] min/avg/max buckets over [fromMs, toMs].
     * Re-emits whenever samples are flushed (≈ every 2 s while recording).
     */
    fun observeChart(sessionId: Long, fromMs: Long, toMs: Long, maxPoints: Int = 600): Flow<List<ChartPoint>> =
        sampleDao.observeDownsampled(sessionId, fromMs, toMs, bucketMs(fromMs, toMs, maxPoints))

    suspend fun chart(sessionId: Long, fromMs: Long, toMs: Long, maxPoints: Int = 600): List<ChartPoint> =
        withContext(io) { sampleDao.downsample(sessionId, fromMs, toMs, bucketMs(fromMs, toMs, maxPoints)) }

    /**
     * Heat-map grid of a session with square-ish cells of [cellMeters] around [refLat] (use the session's
     * area; the cell width in longitude is scaled by cos(lat)). Samples worse than [maxAccuracyM] are excluded.
     */
    fun observeHeatCells(sessionId: Long, cellMeters: Double, refLat: Double, maxAccuracyM: Float = 25f): Flow<List<HeatCell>> {
        val cellLat = cellMeters / METERS_PER_DEG_LAT
        val cellLon = cellMeters / (METERS_PER_DEG_LAT * cos(Math.toRadians(refLat)).coerceAtLeast(0.01))
        return sampleDao.observeHeatCells(sessionId, cellLat, cellLon, maxAccuracyM)
    }

    suspend fun rename(id: Long, name: String, note: String) = withContext(io) { sessions.rename(id, name, note) }
    suspend fun setPrivate(id: Long, isPrivate: Boolean) = withContext(io) { sessions.setPrivate(id, isPrivate) }

    /** Sets the background of a finished/inactive session (for the active one use [SessionRecorder.setBackground]). */
    suspend fun setBackground(id: Long, cps: Double?, microSvH: Double?, capturedAt: Long?) =
        withContext(io) { sessions.setBackground(id, cps, microSvH, capturedAt) }

    /** Adds an event to any session directly (not buffered). */
    suspend fun addEvent(sessionId: Long, kind: String, level: AlarmLevel = AlarmLevel.NONE, payload: String = "", wallMs: Long = nowWallMs()): Long =
        withContext(io) { eventDao.insert(SessionEvent(sessionId = sessionId, wallMs = wallMs, kind = kind, level = level, payload = payload)) }

    /**
     * Imports a completed session with its samples and an [EventKinds.IMPORTED] marker event containing [contentHash].
     * Recomputes summary stats in the same transaction. Does not disturb any active recording.
     */
    suspend fun importSession(
        session: Session,
        samples: List<SamplePoint>,
        contentHash: String,
        sourceLabel: String = "",
        format: String = "",
    ): Long = withContext(io) {
        val id = db.withTransaction {
            val sid = sessions.insert(session.copy(id = 0))
            if (samples.isNotEmpty()) {
                val batchSize = 500
                var i = 0
                while (i < samples.size) {
                    val end = minOf(i + batchSize, samples.size)
                    sampleDao.insertAll(samples.subList(i, end).map { it.copy(rowId = 0, sessionId = sid) })
                    i = end
                }
            }
            val payload = org.json.JSONObject()
                .put("sha256", contentHash)
                .put("format", format)
                .put("source", sourceLabel)
                .toString()
            eventDao.insert(
                SessionEvent(
                    sessionId = sid,
                    wallMs = session.startWallMs,
                    kind = EventKinds.IMPORTED,
                    level = AlarmLevel.NONE,
                    payload = payload,
                ),
            )
            sid
        }
        recomputeStats(id)
        id
    }

    /** Returns the id of an already-imported session matching [contentHash] (SHA-256 hex), or null. */
    suspend fun findImportedSessionByHash(contentHash: String): Long? = withContext(io) {
        if (contentHash.isBlank()) return@withContext null
        val escaped = contentHash.replace("%", "").replace("_", "")
        eventDao.findSessionByPayload(EventKinds.IMPORTED, "%\"sha256\":\"$escaped\"%")
    }

    /**
     * Deletes a session with its samples and events. Finds, rock measurements and spectra are kept
     * (detached) unless [deleteFinds] is true, in which case the session's finds are deleted together
     * with their photos, rock measurements and spectra. Refuses (returns false) for the active session.
     */
    suspend fun delete(id: Long, deleteFinds: Boolean = false): Boolean {
        if (_active.value?.sessionId == id) return false
        val gone = withContext(io) {
            db.withTransaction {
                val gone = mutableListOf<DeletedFindFiles>()
                if (deleteFinds) {
                    for (f in db.findDao().forSession(id)) gone += FindRepository.deleteFindRows(db, f)
                }
                sessions.delete(id)
                gone
            }
        }
        withContext(io) { gone.forEach { it.deleteFrom(files) } }
        return true
    }

    /** Bucket width so that bucket indices over the inclusive range [fromMs, toMs] stay < maxPoints. */
    internal fun bucketMs(fromMs: Long, toMs: Long, maxPoints: Int): Long {
        val n = maxPoints.coerceAtLeast(1).toLong()
        val diff = toMs - fromMs
        // Inclusive span; saturate on overflow (e.g. toMs = Long.MAX_VALUE).
        val span = if (diff < 0 || diff == Long.MAX_VALUE) Long.MAX_VALUE else diff + 1
        return (span / n + if (span % n != 0L) 1 else 0).coerceAtLeast(1)
    }

    internal companion object {
        const val PAGE = 2_000
        const val METERS_PER_DEG_LAT = 111_195.08
    }
}
