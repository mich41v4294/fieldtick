package app.fieldtick.data

import app.fieldtick.data.coverage.GroupSweepPlan
import app.fieldtick.data.coverage.InMemoryCoverageHub
import app.fieldtick.data.db.CoverageState
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.model.coverage.AreaCoverage
import app.fieldtick.model.coverage.CoverageGrid
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.LocalProjection
import app.fieldtick.model.coverage.SetCoverage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CoverageRepositoryTest {
    private val g = TestGraph()
    private val db = g.db
    private val repo = CoverageRepository(db, Dispatchers.IO) { 1_000L }

    @After fun tearDown() = g.close()

    private val proj = LocalProjection(50.0, 14.0)
    private val world = CoverageBox(49.0, 13.0, 51.0, 15.0)

    private suspend fun session(start: Long = 1_000_000L): Long =
        db.sessionDao().insert(Session(startWallMs = start, endWallMs = start + 3_600_000, deviceSerial = "RC-110-1"))

    /** A straight walk east at [speed] m/s, one fix per second, starting at second [from]. */
    private fun walk(sid: Long, from: Int, n: Int, speed: Double, y: Double = 0.0, acc: Float? = 4f) =
        (from until from + n).map { s ->
            val p = proj.toGeo(LocalProjection.Pt(speed * s, y))
            SamplePoint(sessionId = sid, wallMs = 1_000_000L + s * 1000L, elapsedMs = s * 1000L, cps = 20.0, cpsErrPct = 5.0,
                doseRateMicroSvH = 0.1, lat = p.lat, lon = p.lon, accuracyM = acc)
        }

    @Test fun aWalkAtAFastPaceStillMarksEveryCellOfTheLineItWalked() = runBlocking<Unit> {
        // 3.3 m/s shrinks the footprint below half a cell; the cells of the walked line itself must still all be covered.
        val a = session()
        db.sampleDao().insertAll(walk(a, 0, 20, 3.3))
        repo.catchUp()
        val cells = repo.cells(world, setOf(a)).cells.toSet()
        var x = 0.0
        while (x <= 3.3 * 19) {
            assertThat(cells).contains(CoverageGrid.cellOf(proj.toGeo(LocalProjection.Pt(x, 0.0))))
            x += 0.5
        }
    }

    @Test fun sweepHighlightsCountFindsAndThePeakDoseRateSinceTheStart() = runBlocking<Unit> {
        val a = session()
        db.sampleDao().insertAll(
            walk(a, 0, 10, 1.4).mapIndexed { i, p -> p.copy(doseRateMicroSvH = if (i == 4) 2.5 else 0.1) },
        )
        assertThat(repo.sweepHighlights(0L).peakMicroSvH).isWithin(1e-9).of(2.5)
        assertThat(repo.sweepHighlights(Long.MAX_VALUE).peakMicroSvH).isNull()
        assertThat(repo.sweepHighlights(0L).finds).isEqualTo(0)
        db.findDao().insert(app.fieldtick.data.db.Find(sessionId = a, wallMs = 1_005_000L, lat = 50.0, lon = 14.0, name = "kámen"))
        assertThat(repo.sweepHighlights(1_000_000L).finds).isEqualTo(1)
        assertThat(repo.sweepHighlights(2_000_000L).finds).isEqualTo(0)
    }

    @Test fun markingIsDerivedFromSamplesAndPersistedPerSession() = runBlocking<Unit> {
        val a = session()
        val b = session(5_000_000L)
        db.sampleDao().insertAll(walk(a, 0, 60, 1.4) + walk(b, 0, 30, 1.4, y = 40.0))
        assertThat(repo.catchUp()).isEqualTo(90)
        assertThat(repo.catchUp()).isEqualTo(0)
        val cellsA = repo.cells(world, setOf(a)).cells
        val cellsB = repo.cells(world, setOf(b)).cells
        assertThat(cellsA).isNotEmpty()
        assertThat(cellsB.toSet().intersect(cellsA.toSet())).isEmpty()
        assertThat(repo.cells(world).cells.size).isEqualTo(cellsA.size + cellsB.size)
        assertThat(repo.cellCount(a)).isEqualTo(cellsA.size)
        // The walked line itself is covered.
        val on = CoverageGrid.cellOf(proj.toGeo(LocalProjection.Pt(40.0, 0.0)))
        assertThat(cellsA.toSet()).contains(on)
    }

    @Test fun speedAndAccuracyDecideWhatCounts() = runBlocking<Unit> {
        val slow = session()
        val fast = session(5_000_000L)
        val poor = session(9_000_000L)
        db.sampleDao().insertAll(walk(slow, 0, 40, 1.4) + walk(fast, 0, 40, 6.0, y = 100.0) + walk(poor, 0, 40, 1.4, y = 200.0, acc = 60f))
        repo.catchUp()
        assertThat(repo.cellCount(slow)).isGreaterThan(25)
        assertThat(repo.cellCount(fast)).isLessThan(15) // a vehicle: only the very first spot
        assertThat(repo.cellCount(poor)).isEqualTo(0)
    }

    @Test fun incrementalCatchUpContinuesTheSameRecordingWithoutAHole() = runBlocking<Unit> {
        val a = session()
        db.sampleDao().insertAll(walk(a, 0, 20, 1.4))
        repo.catchUp()
        val firstHalf = repo.cellCount(a)
        // The recorder flushes in small batches: the next call must bridge from the last stored fix.
        db.sampleDao().insertAll(walk(a, 20, 20, 1.4))
        repo.catchUp()
        assertThat(repo.cellCount(a)).isGreaterThan(firstHalf)
        val incremental = repo.cells(world).cells.toSet()
        // The same samples in one pass give exactly the same cells.
        db.coverageDao().setState(CoverageState(1, 0, 0))
        repo.catchUp()
        assertThat(repo.cells(world).cells.toSet()).isEqualTo(incremental)
        val bridge = CoverageGrid.cellOf(proj.toGeo(LocalProjection.Pt(1.4 * 19.5, 0.0)))
        assertThat(incremental).contains(bridge)
    }

    @Test fun smallPagesGiveTheSameCellsAsOneBigPage() = runBlocking<Unit> {
        val a = session()
        db.sampleDao().insertAll(walk(a, 0, 120, 1.2))
        repo.catchUp(pageSize = 7)
        val small = repo.cells(world).cells.toSet()
        db.coverageDao().setState(CoverageState(1, 0, 0))
        repo.catchUp(pageSize = 100_000)
        assertThat(repo.cells(world).cells.toSet()).isEqualTo(small)
    }

    @Test fun deletingASessionRemovesItsCells() = runBlocking<Unit> {
        val a = session()
        val b = session(5_000_000L)
        db.sampleDao().insertAll(walk(a, 0, 30, 1.4) + walk(b, 0, 30, 1.4, y = 50.0))
        repo.catchUp()
        val bCells = repo.cellCount(b)
        db.sessionDao().delete(a)
        assertThat(repo.cellCount(a)).isEqualTo(0)
        assertThat(repo.cellCount(b)).isEqualTo(bCells)
    }

    @Test fun footprintRadiusApplies() = runBlocking<Unit> {
        val a = session()
        db.sampleDao().insertAll(walk(a, 0, 40, 1.4))
        repo.catchUp(app.fieldtick.model.coverage.CoverageParams(footprintRadiusM = 1.0))
        val narrow = repo.cellCount(a)
        db.coverageDao().setState(CoverageState(1, 0, 0))
        repo.catchUp(app.fieldtick.model.coverage.CoverageParams(footprintRadiusM = 5.0))
        assertThat(repo.cellCount(a)).isGreaterThan(narrow * 2)
    }

    @Test fun newCellsOfTheRunningSessionAreHandedToTheGroupSink() = runBlocking<Unit> {
        val hub = InMemoryCoverageHub()
        val mine = session()
        val old = session(5_000_000L)
        db.sampleDao().insertAll(walk(old, 0, 20, 1.4, y = 300.0) + walk(mine, 0, 30, 1.4))
        repo.catchUp(sink = hub.sink, publishSessionId = mine)
        val published = hub.publishedCells()
        assertThat(published).isNotEmpty()
        assertThat(published.all { it.first == CoverageGrid.GRID_ID }).isTrue()
        val sent = published.flatMap { it.second.toList() }.toSet()
        assertThat(sent).isEqualTo(repo.cells(world, setOf(mine)).cells.toSet())
    }

    @Test fun areaPercentUnionsOwnSurveysWithOtherMembers() = runBlocking<Unit> {
        val a = session()
        // Walk three lines across a 40 m x 20 m area.
        db.sampleDao().insertAll(walk(a, 0, 30, 1.4) + walk(a, 40, 30, 1.4, y = 4.0) + walk(a, 80, 30, 1.4, y = 8.0))
        repo.catchUp()
        val area = GeoPolygon(listOf(
            proj.toGeo(LocalProjection.Pt(0.0, -3.0)), proj.toGeo(LocalProjection.Pt(40.0, -3.0)),
            proj.toGeo(LocalProjection.Pt(40.0, 11.0)), proj.toGeo(LocalProjection.Pt(0.0, 11.0)),
        ))
        val own = repo.measure(area)
        assertThat(own.percent).isGreaterThan(30.0)
        assertThat(own.percent).isLessThan(95.0)
        val everything = SetCoverage(AreaCoverage.cellsIn(area).cells.toSet())
        assertThat(repo.measure(area, extra = everything).percent).isEqualTo(100.0)
        assertThat(repo.measure(area, sessionIds = emptySet()).percent).isEqualTo(0.0)
    }

    @Test fun antimeridianBoxFindsCellsOnBothSides() = runBlocking<Unit> {
        val a = session()
        val p = LocalProjection(10.0, 180.0)
        db.sampleDao().insertAll((0 until 40).map { s ->
            val q = p.toGeo(LocalProjection.Pt(-20.0 + s * 1.4, 0.0))
            SamplePoint(sessionId = a, wallMs = 1_000_000L + s * 1000L, elapsedMs = s * 1000L, cps = 1.0, cpsErrPct = 1.0, doseRateMicroSvH = 0.1, lat = q.lat, lon = q.lon, accuracyM = 4f)
        })
        repo.catchUp()
        val cells = repo.cells(CoverageBox(9.9, 179.99, 10.1, -179.99)).cells
        assertThat(cells.any { CoverageGrid.cellX(it) > (1 shl 22) }).isTrue()
        assertThat(cells.any { CoverageGrid.cellX(it) < (1 shl 22) }).isTrue()
    }

    @Test fun sweepStartStopRegeneratesTheSamePlanFromStoredParameters() = runBlocking<Unit> {
        val area = GeoPolygon(listOf(
            proj.toGeo(LocalProjection.Pt(-50.0, -20.0)), proj.toGeo(LocalProjection.Pt(50.0, -20.0)),
            proj.toGeo(LocalProjection.Pt(50.0, 20.0)), proj.toGeo(LocalProjection.Pt(-50.0, 20.0)),
        ))
        val id = repo.saveArea("Dump A", area, sourceLabel = "")!!
        val started = repo.startSweep(id, 4.0, bearingDeg = null, startNear = GeoPoint(proj.toGeo(LocalProjection.Pt(50.0, 20.0)).lat, proj.toGeo(LocalProjection.Pt(50.0, 20.0)).lon))!!
        assertThat(started.plan.lines).hasSize(10)
        assertThat(started.plan.bearingDeg).isWithin(0.01).of(90.0)
        val again = repo.activeSweep(repo.areas())!!
        assertThat(again.plan).isEqualTo(started.plan)
        // A second area replaces the running sweep.
        val id2 = repo.saveArea("Dump B", area)!!
        repo.startSweep(id2, 5.0)
        assertThat(repo.areas().filter { it.sweepActive }.map { it.id }).containsExactly(id2)
        // Only surveys recorded since the sweep started count for it (the clock is fixed at 1 000 ms in this test).
        val older = db.sessionDao().insert(Session(startWallMs = 10, endWallMs = 500, deviceSerial = "RC-110-1"))
        val running = db.sessionDao().insert(Session(startWallMs = 2_000, endWallMs = null, deviceSerial = "RC-110-1"))
        assertThat(repo.sessionsSince(repo.areas().first { it.sweepActive }.sweepStartedWallMs!!)).containsExactly(running)
        assertThat(older).isNotEqualTo(running)
        repo.stopSweep()
        assertThat(repo.activeSweep(repo.areas())).isNull()
        assertThat(repo.startSweep(id, 0.0)).isNull() // bad spacing
        assertThat(repo.saveArea("x", GeoPolygon(listOf(GeoPoint(1.0, 1.0))))).isNull()
        repo.deleteArea(id)
        assertThat(repo.areas().map { it.id }).containsExactly(id2)
    }

    @Test fun anOutingsSharedPlanBecomesTheSweepWithIdenticalLinesAndIsNotAdoptedTwice() = runBlocking<Unit> {
        val polygon = GeoPolygon(listOf(
            proj.toGeo(LocalProjection.Pt(-50.0, -20.0)), proj.toGeo(LocalProjection.Pt(50.0, -20.0)),
            proj.toGeo(LocalProjection.Pt(50.0, 20.0)), proj.toGeo(LocalProjection.Pt(-50.0, 20.0)),
        ))
        val shared = GroupSweepPlan("plan-1", polygon, spacingM = 4, bearingDeg = 90, lineCount = 10)
        val mine = repo.adoptGroupPlan(shared, "Group area")!!
        assertThat(mine.area.groupPlanId).isEqualTo("plan-1")
        assertThat(mine.plan.lines).hasSize(shared.lineCount)
        // Another phone regenerates the same lines from the same integers (here: the same call on the stored polygon).
        val other = app.fieldtick.model.coverage.SweepPlanner.plan(
            app.fieldtick.model.coverage.PolygonCodec.decode(app.fieldtick.model.coverage.PolygonCodec.encode(polygon))!!, 4.0, 90.0,
        ) as app.fieldtick.model.coverage.SweepResult.Ok
        assertThat(other.plan).isEqualTo(mine.plan)
        // Adopting again is a no-op: one area, still running.
        repo.adoptGroupPlan(shared, "Group area")
        assertThat(repo.areas()).hasSize(1)
        assertThat(repo.areas().single().sweepActive).isTrue()
        // Stopped by the user, the same plan can be started again later from the same saved area.
        repo.stopSweep()
        assertThat(repo.adoptGroupPlan(shared, "Group area")).isNotNull()
        assertThat(repo.areas()).hasSize(1)
    }

    @Test fun aSharedPlanThatCarriesContourLinesIsAdoptedExactlyAndSurvivesARestart() = runBlocking<Unit> {
        val polygon = GeoPolygon(listOf(
            proj.toGeo(LocalProjection.Pt(-50.0, -50.0)), proj.toGeo(LocalProjection.Pt(50.0, -50.0)),
            proj.toGeo(LocalProjection.Pt(50.0, 50.0)), proj.toGeo(LocalProjection.Pt(-50.0, 50.0)),
        ))
        // Rings round a heap: lines that spacing and direction could never regenerate.
        val rings = (0 until 5).map { i ->
            val pts = (0 until 24).map { k -> proj.toGeo(LocalProjection.Pt((10.0 + 8 * i) * Math.cos(Math.PI * k / 12), (10.0 + 8 * i) * Math.sin(Math.PI * k / 12))) }
            val closed = pts + pts.first()
            app.fieldtick.model.coverage.SweepLine(i, i, closed, app.fieldtick.model.coverage.Polyline.lengthM(closed), true, 30.0 - 5 * i)
        }
        val contourPlan = app.fieldtick.model.coverage.SweepPlan(0.0, 4.0, rings, app.fieldtick.model.coverage.SweepMode.FOLLOW_CONTOURS)
        // The event's polygon has 1e-7 degree precision: the reference of the codec is its first vertex, as on every phone.
        val wirePolygon = app.fieldtick.model.coverage.PolygonCodec.decode(app.fieldtick.model.coverage.PolygonCodec.encode(polygon))!!
        val carried = app.fieldtick.model.coverage.SweepPlanCodec.encode(contourPlan, wirePolygon.outer.first())!!
        val params = app.fieldtick.data.coverage.PlanParams("Heap", 30, "FOLLOW_CONTOURS", false, mapOf("p" to carried.text)).encode()
        assertThat(params.toByteArray().size).isLessThan(app.fieldtick.data.coverage.PlanParams.MAX_BYTES)
        val shared = GroupSweepPlan("plan-c", wirePolygon, 4, 0, 5, params, "b".repeat(32))
        val mine = repo.adoptGroupPlan(shared, "Heap")!!
        assertThat(mine.plan).isEqualTo(carried.plan)
        assertThat(mine.plan.lines.all { it.closed }).isTrue()
        assertThat(mine.area.groupPlanId).isEqualTo("plan-c")
        // After a restart the plan is regenerated from what is stored: the same rings, not straight lines.
        val again = repo.activeSweep(repo.areas())!!
        assertThat(again.plan).isEqualTo(carried.plan)
        // A phone with the same event gets identical lines.
        assertThat(app.fieldtick.model.coverage.SweepPlanCodec.decode(shared.meta.extra.getValue("p"), wirePolygon.outer.first())).isEqualTo(carried.plan)
    }

    @Test fun aSharedPlanWhoseLinesCannotBeReadIsRefusedInsteadOfWalkingOtherLines() = runBlocking<Unit> {
        val polygon = GeoPolygon(listOf(
            proj.toGeo(LocalProjection.Pt(-50.0, -20.0)), proj.toGeo(LocalProjection.Pt(50.0, -20.0)),
            proj.toGeo(LocalProjection.Pt(50.0, 20.0)), proj.toGeo(LocalProjection.Pt(-50.0, 20.0)),
        ))
        val broken = GroupSweepPlan("plan-x", polygon, 4, 90, 10, app.fieldtick.data.coverage.PlanParams("A", 5, "FOLLOW_CONTOURS", false, mapOf("p" to "AAAA-truncated")).encode(), "b".repeat(32))
        assertThat(repo.adoptGroupPlan(broken, "A")).isNull()
        assertThat(repo.areas()).isEmpty() // nothing was saved for it either
        // A text that decodes to another number of lines than the header says is just as wrong.
        val line = app.fieldtick.model.coverage.SweepLine(0, 0, polygon.outer[0], polygon.outer[1], 100.0)
        val text = app.fieldtick.model.coverage.SweepPlanCodec.encode(app.fieldtick.model.coverage.SweepPlan(90.0, 4.0, listOf(line)), polygon.outer.first())!!.text
        val mismatch = GroupSweepPlan("plan-y", polygon, 4, 90, 7, app.fieldtick.data.coverage.PlanParams("A", 5, "STRAIGHT", false, mapOf("p" to text)).encode(), "b".repeat(32))
        assertThat(repo.adoptGroupPlan(mismatch, "A")).isNull()
        // Without lines in the plan the old behaviour stays: regenerate from spacing and direction.
        assertThat(repo.adoptGroupPlan(GroupSweepPlan("plan-z", polygon, 4, 90, 10), "A")).isNotNull()
    }

    @Test fun mergedTripSessionsAreCoveredLikeOwnOnes() = runBlocking<Unit> {
        val trip = db.sessionDao().insert(Session(startWallMs = 1_000_000L, endWallMs = 2_000_000L, deviceSerial = "RC-110-1", originTripUuid = "trip-1", originLabel = "Trip · Friend"))
        db.sampleDao().insertAll(walk(trip, 0, 40, 1.4))
        repo.catchUp()
        assertThat(repo.cellCount(trip)).isGreaterThan(25)
        assertThat(repo.cells(world).cells).isNotEmpty()
    }

    @Test fun membersCellsMergeIdempotentlyAndShowInHistoryAndPercent() = runBlocking<Unit> {
        val area = GeoPolygon(listOf(
            proj.toGeo(LocalProjection.Pt(0.0, 0.0)), proj.toGeo(LocalProjection.Pt(30.0, 0.0)),
            proj.toGeo(LocalProjection.Pt(30.0, 30.0)), proj.toGeo(LocalProjection.Pt(0.0, 30.0)),
        ))
        val cells = AreaCoverage.cellsIn(area).cells
        val half = cells.take(cells.size / 2).toLongArray()
        repo.addRemoteCells("a".repeat(32), half)
        repo.addRemoteCells("a".repeat(32), half) // re-delivered
        assertThat(repo.remoteCellCount()).isEqualTo(half.size)
        // The late part of a partition arrives afterwards, overlapping: only new cells are added.
        repo.addRemoteCells("b".repeat(32), cells.drop(cells.size / 4).toLongArray())
        assertThat(repo.measure(area).percent).isEqualTo(100.0)
        // "All surveys" includes them; "this survey" does not.
        assertThat(repo.cells(world, includeRemote = true).cells.toSet()).containsAtLeastElementsIn(cells.toSet())
        assertThat(repo.cells(world, includeRemote = false).cells).isEmpty()
        assertThat(repo.remoteCells(world).keys).containsExactly("a".repeat(32), "b".repeat(32))
    }
}
