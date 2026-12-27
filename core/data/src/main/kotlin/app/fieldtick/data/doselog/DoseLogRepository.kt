package app.fieldtick.data.doselog

import app.fieldtick.data.db.EventKinds
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.Session
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/**
 * Reads sessions, detector-counter events and (only for sessions across midnight) samples, and turns them into
 * [DoseSessionInput]s for [DoseLog.report]. Nothing is stored: the log is derived from the database, so it is backed up
 * and restored with it.
 */
class DoseLogRepository(
    private val db: FieldTickDatabase,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val nowWallMs: () -> Long = System::currentTimeMillis,
) {
    /** Emits whenever sessions change (a running session updates its dose about every two seconds). */
    fun changes(): Flow<Int> = db.sessionDao().observeSummaries().map { it.size }

    suspend fun inputs(zone: ZoneId): List<DoseSessionInput> = withContext(io) {
        val sessions = db.sessionDao().allOldestFirst()
        if (sessions.isEmpty()) return@withContext emptyList()
        val counters = db.eventDao().payloadsOfKind(DoseMath.DEVICE_DOSE_EVENT)
            .mapNotNull { r -> DoseMath.parseCounterPayload(r.payload)?.let { r.sessionId to CounterReading(r.wallMs, it) } }
            .groupBy({ it.first }, { it.second })
        val importedIds = db.eventDao().sessionIdsWithKind(EventKinds.IMPORTED).toHashSet()
        val now = nowWallMs()
        sessions.map { s -> build(s, zone, now, counters[s.id].orEmpty(), s.id in importedIds || s.originTripUuid != null) }
    }

    private suspend fun build(s: Session, zone: ZoneId, now: Long, readings: List<CounterReading>, imported: Boolean): DoseSessionInput {
        val end = (s.endWallMs ?: now).coerceAtLeast(s.startWallMs)
        val counter = DoseMath.counter(readings)?.takeIf { DoseMath.counterCoversSession(it, s.startWallMs, end) }
        val crosses = Instant.ofEpochMilli(s.startWallMs).atZone(zone).toLocalDate() != Instant.ofEpochMilli(end).atZone(zone).toLocalDate()
        val total = counter?.microSv ?: s.sessionDoseMicroSv.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val shape = when {
            !crosses -> null
            counter != null -> counter.curve
            total > 0.0 -> samplesCurve(s.id)
            else -> null
        }
        return DoseSessionInput(
            id = s.id, uuid = s.uuid, name = s.name, startWallMs = s.startWallMs, endWallMs = end, microSv = total,
            source = if (counter != null) DoseSource.DEVICE else DoseSource.INTEGRATED,
            counterResets = counter?.resets ?: 0, imported = imported, shape = shape,
        )
    }

    private suspend fun samplesCurve(sessionId: Long): DoseCurve {
        val dao = db.sampleDao()
        val out = ArrayList<DoseSample>()
        var after = 0L
        while (true) {
            val page = dao.page(sessionId, after, PAGE)
            if (page.isEmpty()) break
            page.mapTo(out) { DoseSample(it.wallMs, it.elapsedMs, it.doseRateMicroSvH) }
            after = page.last().rowId
            if (page.size < PAGE) break
        }
        return DoseMath.curve(out)
    }

    private companion object {
        const val PAGE = 2_000
    }
}
