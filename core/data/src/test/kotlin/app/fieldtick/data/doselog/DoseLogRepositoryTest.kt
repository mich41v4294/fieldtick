package app.fieldtick.data.doselog

import app.fieldtick.data.TestGraph
import app.fieldtick.data.db.EventKinds
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SessionEvent
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
class DoseLogRepositoryTest {
    private val g = TestGraph()
    private val zone = ZoneId.of("Europe/Prague")
    private val t0 = ZonedDateTime.of(2026, 6, 10, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val hour = 3_600_000L

    @After fun tearDown() = g.close()

    private suspend fun addSession(start: Long, end: Long?, dose: Double, uuid: String, origin: String? = null) =
        g.db.sessionDao().insert(Session(uuid = uuid, startWallMs = start, endWallMs = end, sessionDoseMicroSv = dose, originTripUuid = origin))

    private suspend fun counter(sessionId: Long, wall: Long, v: Double) =
        g.db.eventDao().insert(SessionEvent(sessionId = sessionId, wallMs = wall, kind = DoseMath.DEVICE_DOSE_EVENT, payload = DoseMath.counterPayload(v)))

    private fun repo(now: Long = t0 + 10 * hour) =
        DoseLogRepository(g.db, Dispatchers.IO, { now })

    @Test fun deviceCounterIsPreferredWhenItCoversTheSession() = runBlocking<Unit> {
        val id = addSession(t0, t0 + hour, dose = 5.0, uuid = "a")
        counter(id, t0 + 1_000, 100.0); counter(id, t0 + hour - 1_000, 102.0)
        val s = repo().inputs(zone).single()
        assertThat(s.source).isEqualTo(DoseSource.DEVICE)
        assertThat(s.microSv).isWithin(1e-9).of(2.0)
    }

    @Test fun integratedValueIsUsedWhenTheCounterOnlyCoveredPartOfTheSession() = runBlocking<Unit> {
        val id = addSession(t0, t0 + hour, dose = 5.0, uuid = "a")
        counter(id, t0 + 50 * 60_000L, 100.0); counter(id, t0 + 55 * 60_000L, 100.5)
        val s = repo().inputs(zone).single()
        assertThat(s.source).isEqualTo(DoseSource.INTEGRATED)
        assertThat(s.microSv).isWithin(1e-9).of(5.0)
    }

    @Test fun noCounterEventsMeansIntegrated() = runBlocking<Unit> {
        addSession(t0, t0 + hour, dose = 1.5, uuid = "a")
        val s = repo().inputs(zone).single()
        assertThat(s.source).isEqualTo(DoseSource.INTEGRATED)
        assertThat(s.microSv).isWithin(1e-9).of(1.5)
    }

    @Test fun counterResetInsideASessionIsCountedOnce() = runBlocking<Unit> {
        val id = addSession(t0, t0 + hour, dose = 5.0, uuid = "a")
        counter(id, t0, 50.0); counter(id, t0 + hour / 2, 51.0); counter(id, t0 + hour - 1, 0.5)
        val s = repo().inputs(zone).single()
        assertThat(s.counterResets).isEqualTo(1)
        assertThat(s.microSv).isWithin(1e-9).of(1.5)
    }

    @Test fun importedAndTripSessionsAreFlagged() = runBlocking<Unit> {
        val own = addSession(t0, t0 + hour, 1.0, "own")
        val file = addSession(t0, t0 + hour, 1.0, "file")
        g.db.eventDao().insert(SessionEvent(sessionId = file, wallMs = t0, kind = EventKinds.IMPORTED, payload = "{}"))
        val trip = addSession(t0, t0 + hour, 1.0, "trip", origin = "trip-1")
        val byId = repo().inputs(zone).associateBy { it.id }
        assertThat(byId.getValue(own).imported).isFalse()
        assertThat(byId.getValue(file).imported).isTrue()
        assertThat(byId.getValue(trip).imported).isTrue()
        val report = DoseLog.report(byId.values.toList(), zone, LocalDate.of(2026, 6, 10))
        assertThat(report.sessionsCounted).isEqualTo(1)
    }

    @Test fun activeSessionRunsUntilNow() = runBlocking<Unit> {
        addSession(t0, null, 0.3, "live")
        val s = repo(now = t0 + 2 * hour).inputs(zone).single()
        assertThat(s.endWallMs).isEqualTo(t0 + 2 * hour)
    }

    @Test fun sessionAcrossMidnightIsSplitByTheRecordedSamples() = runBlocking<Unit> {
        val start = ZonedDateTime.of(2026, 6, 10, 23, 0, 0, 0, zone).toInstant().toEpochMilli()
        val id = addSession(start, start + 2 * hour, dose = 3.0, uuid = "night")
        // 1 s samples: 10.8 µSv/h in the first hour (0.003 µSv/s... dose only counted before midnight), nothing after
        g.db.sampleDao().insertAll(
            (0..7200 step 10).map { s ->
                SamplePoint(sessionId = id, wallMs = start + s * 1000L, elapsedMs = 1_000L + s * 1000L, cps = 1.0, cpsErrPct = 1.0, doseRateMicroSvH = if (s <= 3600) 3.0 else 0.0)
            },
        )
        val inputs = repo().inputs(zone)
        val report = DoseLog.report(inputs, zone, LocalDate.of(2026, 6, 11))
        assertThat(report.byDay[LocalDate.of(2026, 6, 10)]).isWithin(0.01).of(3.0)
        assertThat(report.byDay[LocalDate.of(2026, 6, 11)] ?: 0.0).isWithin(0.01).of(0.0)
    }
}
