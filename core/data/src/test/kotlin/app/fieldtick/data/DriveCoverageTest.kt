package app.fieldtick.data

import app.fieldtick.data.db.EventKinds
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SessionEvent
import app.fieldtick.model.coverage.CoverageGrid
import app.fieldtick.model.coverage.LocalProjection
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A drive session (marked by a `drive` event) fills the road corridor; every other session keeps the walking rules. */
@RunWith(RobolectricTestRunner::class)
class DriveCoverageTest {
    private val g = TestGraph()
    private val db = g.db
    private val repo = CoverageRepository(db, Dispatchers.IO) { 1_000L }
    private val proj = LocalProjection(50.0, 14.0)
    private val world = CoverageBox(49.0, 13.0, 51.0, 15.0)

    @After fun tearDown() = g.close()

    private suspend fun session(start: Long, drive: Boolean): Long {
        val id = db.sessionDao().insert(Session(startWallMs = start, endWallMs = start + 3_600_000, deviceSerial = "RC-110-1"))
        if (drive) db.eventDao().insert(SessionEvent(sessionId = id, wallMs = start, kind = EventKinds.DRIVE, payload = "{}"))
        return id
    }

    private fun run(sid: Long, speed: Double, seconds: Int, y: Double) = (0 until seconds).map { s ->
        val p = proj.toGeo(LocalProjection.Pt(speed * s, y))
        SamplePoint(sessionId = sid, wallMs = 1_000_000L + s * 1000L, elapsedMs = s * 1000L, cps = 20.0, cpsErrPct = 5.0,
            doseRateMicroSvH = 0.1, lat = p.lat, lon = p.lon, accuracyM = 5f)
    }

    @Test fun aDriveCoversTheRoadCorridorAtRoadSpeed() = runBlocking<Unit> {
        val drive = session(1_000_000L, drive = true)
        val walkLike = session(9_000_000L, drive = false)
        db.sampleDao().insertAll(run(drive, 14.0, 60, 0.0) + run(walkLike, 14.0, 60, 500.0))
        repo.catchUp()
        val cells = repo.cells(world, setOf(drive)).cells.toSet()
        // Along the road, on the line and 8 m to the side are covered, 25 m away is not.
        for (x in listOf(100.0, 400.0, 700.0)) {
            assertThat(CoverageGrid.cellOf(proj.toGeo(LocalProjection.Pt(x, 0.0)))).isIn(cells)
            assertThat(CoverageGrid.cellOf(proj.toGeo(LocalProjection.Pt(x, 8.0)))).isIn(cells)
            assertThat(CoverageGrid.cellOf(proj.toGeo(LocalProjection.Pt(x, 25.0))) in cells).isFalse()
        }
        // The same speed in a session that is not a drive stays unmarked (walking rules: a vehicle covers nothing).
        assertThat(repo.cellCount(walkLike)).isLessThan(15)
    }

    @Test fun aVeryFastDriveCoversNothing() = runBlocking<Unit> {
        val drive = session(1_000_000L, drive = true)
        db.sampleDao().insertAll(run(drive, 40.0, 40, 0.0))
        repo.catchUp()
        assertThat(repo.cellCount(drive)).isLessThan(60) // only the first spot (a 10 m disc)
    }
}
