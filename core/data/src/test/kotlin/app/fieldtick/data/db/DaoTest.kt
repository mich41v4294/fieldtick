package app.fieldtick.data.db

import app.fieldtick.data.T0
import app.fieldtick.data.TestGraph
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DaoTest {
    private val g = TestGraph()
    private val db = g.db

    @After fun tearDown() = g.close()

    private suspend fun session(start: Long = T0): Long = db.sessionDao().insert(Session(startWallMs = start, deviceSerial = "RC-110-1"))

    private fun pt(sid: Long, i: Int, cps: Double, dose: Double, lat: Double? = 49.0, lon: Double? = 17.0, acc: Float? = 4f) =
        SamplePoint(sessionId = sid, wallMs = T0 + i * 500L, elapsedMs = i * 500L, cps = cps, cpsErrPct = 5.0,
            doseRateMicroSvH = dose, lat = lat, lon = lon, accuracyM = acc)

    @Test fun sessionSummariesCountFindsAndEvents() = runBlocking<Unit> {
        val a = session(T0)
        val b = session(T0 + 10_000)
        db.findDao().insert(Find(sessionId = a, wallMs = T0))
        db.findDao().insert(Find(sessionId = a, wallMs = T0 + 1))
        db.eventDao().insert(SessionEvent(sessionId = b, wallMs = T0, kind = EventKinds.ALARM, level = AlarmLevel.WARNING))
        val list = db.sessionDao().observeSummaries().first()
        assertThat(list.map { it.session.id }).containsExactly(b, a).inOrder()
        assertThat(list.first { it.session.id == a }.findCount).isEqualTo(2)
        assertThat(list.first { it.session.id == b }.eventCount).isEqualTo(1)
        assertThat(db.eventDao().all(b).single().level).isEqualTo(AlarmLevel.WARNING)
    }

    @Test fun downsampleBuildsEnvelope() = runBlocking<Unit> {
        val sid = session()
        // 1000 samples at 2 Hz = 500 s; spike at i = 500
        db.sampleDao().insertAll((0 until 1000).map { i -> pt(sid, i, if (i == 500) 900.0 else 20.0, if (i == 500) 11.0 else 0.25) })
        val pts = db.sampleDao().downsample(sid, T0, T0 + 500_000, 5_000) // 100 buckets
        assertThat(pts).hasSize(100)
        assertThat(pts.sumOf { it.n }).isEqualTo(1000)
        assertThat(pts.maxOf { it.cpsMax }).isEqualTo(900.0)
        assertThat(pts.maxOf { it.doseMax }).isEqualTo(11.0)
        val spike = pts.single { it.cpsMax == 900.0 }
        assertThat(spike.cpsMin).isEqualTo(20.0)
        assertThat(spike.cpsAvg).isWithin(1e-9).of((9 * 20.0 + 900.0) / 10)
        assertThat(pts.map { it.wallMs }).isInOrder()
        // windowing
        assertThat(db.sampleDao().downsample(sid, T0 + 100_000, T0 + 199_999, 10_000).sumOf { it.n }).isEqualTo(200)
    }

    @Test fun heatCellsAggregateAndGate() = runBlocking<Unit> {
        val sid = session()
        db.sampleDao().insertAll(
            listOf(
                pt(sid, 0, 10.0, 0.1, lat = 49.00001, lon = 17.00001),
                pt(sid, 1, 30.0, 0.3, lat = 49.00002, lon = 17.00002),
                pt(sid, 2, 99.0, 9.9, lat = 49.00002, lon = 17.00002, acc = 80f), // gated out
                pt(sid, 3, 50.0, 0.5, lat = null, lon = null), // no fix
                pt(sid, 4, 70.0, 0.7, lat = 49.001, lon = 17.0),
            ),
        )
        val cells = db.sampleDao().observeHeatCells(sid, 0.0001, 0.0001, 25f).first()
        assertThat(cells).hasSize(2)
        val first = cells.single { it.n == 2 }
        assertThat(first.cpsMax).isEqualTo(30.0)
        assertThat(first.doseAvg).isWithin(1e-9).of(0.2)
    }

    @Test fun aggregateAndPaging() = runBlocking<Unit> {
        val sid = session()
        db.sampleDao().insertAll((0 until 250).map { pt(sid, it, it.toDouble(), it / 100.0) })
        val agg = db.sampleDao().aggregate(sid)
        assertThat(agg.n).isEqualTo(250)
        assertThat(agg.maxCps).isEqualTo(249.0)
        assertThat(agg.maxWallMs).isEqualTo(T0 + 249 * 500L)
        val p1 = db.sampleDao().page(sid, 0, 100)
        val p2 = db.sampleDao().page(sid, p1.last().rowId, 100)
        val p3 = db.sampleDao().page(sid, p2.last().rowId, 100)
        assertThat(p1.size + p2.size + p3.size).isEqualTo(250)
        assertThat(db.sampleDao().aggregate(session()).maxWallMs).isNull()
    }

    @Test fun cascadeAndSetNull() = runBlocking<Unit> {
        val sid = session()
        db.sampleDao().insertAll(listOf(pt(sid, 0, 1.0, 0.1)))
        db.eventDao().insert(SessionEvent(sessionId = sid, wallMs = T0, kind = "x"))
        val fid = db.findDao().insert(Find(sessionId = sid, wallMs = T0))
        val rid = db.rockDao().insert(rock(sessionId = sid, score = 1.0))
        db.sessionDao().delete(sid)
        assertThat(db.sampleDao().count(sid)).isEqualTo(0)
        assertThat(db.eventDao().all(sid)).isEmpty()
        assertThat(db.findDao().get(fid)!!.sessionId).isNull()
        assertThat(db.rockDao().get(rid)!!.sessionId).isNull()
    }

    @Test fun findLeaderboards() = runBlocking<Unit> {
        val a = db.findDao().insert(Find(wallMs = T0, name = "a", peakDoseRate = 1.0, ratio = null))
        val b = db.findDao().insert(Find(wallMs = T0 + 1, name = "b", peakDoseRate = 5.0, ratio = 4.0))
        val c = db.findDao().insert(Find(wallMs = T0 + 2, name = "c", peakDoseRate = 3.0, ratio = 12.0))
        val rb = db.rockDao().insert(rock(findId = b, score = 50.0))
        val rc = db.rockDao().insert(rock(findId = c, score = 10.0))
        db.findDao().linkRock(b, rb)
        db.findDao().linkRock(c, rc)
        assertThat(db.findDao().observeNewest().first().map { it.find.id }).containsExactly(c, b, a).inOrder()
        assertThat(db.findDao().observeByPeakDose().first().map { it.find.id }).containsExactly(b, c, a).inOrder()
        assertThat(db.findDao().observeByRatio().first().map { it.find.id }).containsExactly(c, b, a).inOrder()
        val byScore = db.findDao().observeByScore().first()
        assertThat(byScore.map { it.find.id }).containsExactly(b, c, a).inOrder()
        assertThat(byScore[0].rock!!.score).isEqualTo(50.0)
        assertThat(byScore[2].rock).isNull()
    }

    @Test fun rockRankings() = runBlocking<Unit> {
        db.rockDao().insert(rock(score = 3.0, contact = 0.5, ratio = 2.0, settled = false))
        db.rockDao().insert(rock(score = 1.0, contact = 2.0, ratio = 9.0, settled = true))
        db.rockDao().insert(rock(score = 2.0, contact = 1.0, ratio = 5.0, settled = true))
        assertThat(db.rockDao().observeByScore(false).first().map { it.score }).containsExactly(3.0, 2.0, 1.0).inOrder()
        assertThat(db.rockDao().observeByScore(true).first().map { it.score }).containsExactly(2.0, 1.0).inOrder()
        assertThat(db.rockDao().observeByContactDose(false).first().map { it.contactMicroSvH }).containsExactly(2.0, 1.0, 0.5).inOrder()
        assertThat(db.rockDao().observeByRatio(false).first().map { it.ratio }).containsExactly(9.0, 5.0, 2.0).inOrder()
    }

    @Test fun spectraRoundTripAndSummaries() = runBlocking<Unit> {
        val counts = LongArray(1024) { (it * 7 % 101).toLong() }
        val id = db.spectrumDao().insert(spectrum(counts, isBackground = true, serial = "S1", end = T0 + 600_000))
        db.spectrumDao().insert(spectrum(LongArray(1024), isBackground = true, serial = "S2", end = T0 + 900_000))
        val loaded = db.spectrumDao().get(id)!!
        assertThat(loaded.counts).isEqualTo(counts)
        assertThat(loaded.channels).isEqualTo(1024)
        assertThat(loaded.totalCounts).isEqualTo(counts.sum())
        // The DAO stores a blank deviceKey as the serial (safety net).
        assertThat(loaded).isEqualTo(spectrum(counts, isBackground = true, serial = "S1", end = T0 + 600_000).copy(id = id, uuid = loaded.uuid, deviceKey = "S1"))
        val list = db.spectrumDao().observeSummaries().first()
        assertThat(list).hasSize(2)
        assertThat(db.spectrumDao().latestBackground("S1")!!.id).isEqualTo(id)
        assertThat(db.spectrumDao().latestBackground(null)!!.deviceSerial).isEqualTo("S2")
        assertThat(db.spectrumDao().latestBackground("nope")).isNull()
    }

    @Test fun findPhotoListPersists() = runBlocking<Unit> {
        val id = db.findDao().insert(Find(wallMs = T0, photoPaths = listOf("a.jpg", "b.jpg")))
        assertThat(db.findDao().get(id)!!.photoPaths).containsExactly("a.jpg", "b.jpg").inOrder()
        assertThat(db.findDao().allPhotoPaths()).containsExactly("a.jpg\nb.jpg")
    }

    companion object {
        fun rock(findId: Long? = null, sessionId: Long? = null, score: Double, contact: Double = 1.0, ratio: Double = 3.0, settled: Boolean = true) =
            RockMeasurement(
                findId = findId, sessionId = sessionId, wallMs = T0, durationS = 60.0, netCps = 100.0, netCpsSigma = 2.0,
                grossCps = 120.0, backgroundCps = 20.0, ratio = ratio, contactMicroSvH = contact, peakCps = 130.0,
                deviceSerial = "RC-110-1", deviceModel = "RC-110", cpsPerMicroSvH = 77.0, settled = settled, score = score,
            )

        fun spectrum(counts: LongArray, isBackground: Boolean = false, serial: String = "S1", end: Long = T0 + 60_000) = SpectrumSnapshot(
            startWallMs = T0, endWallMs = end, realTimeS = 600.0, liveTimeS = 598.5, a0 = -5.0, a1 = 2.9, a2 = 0.0004,
            counts = counts, deviceSerial = serial, deviceModel = "RC-110", name = "bg", isBackground = isBackground,
        )
    }
}
