package app.fieldtick.data

import app.fieldtick.data.db.HeatState
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.heat.HeatTiles
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
class HeatHistoryRepositoryTest {
    private val g = TestGraph()
    private val db = g.db
    private val repo = HeatHistoryRepository(db, Dispatchers.IO)

    @After fun tearDown() = g.close()

    private val world = HeatBox(48.0, 12.0, 51.0, 19.0)

    private suspend fun session(start: Long = T0, end: Long? = start + 3_600_000, serial: String = "RC-110-1"): Long =
        db.sessionDao().insert(Session(startWallMs = start, endWallMs = end, deviceSerial = serial))

    private fun pt(sid: Long, i: Int, dose: Double, lat: Double? = 49.0, lon: Double? = 17.0, acc: Float? = 4f) =
        SamplePoint(sessionId = sid, wallMs = T0 + i * 500L, elapsedMs = i * 500L, cps = dose * 100, cpsErrPct = 5.0,
            doseRateMicroSvH = dose, lat = lat, lon = lon, accuracyM = acc)

    private suspend fun total(z: Int, filter: HeatFilter = HeatFilter()) =
        repo.queryLevel(world, z, filter).cells.sumOf { it.n }

    @Test fun mergesSessionsWithWeightedMeanAndMax() = runBlocking<Unit> {
        val a = session()
        val b = session(T0 + 10_000_000)
        db.sampleDao().insertAll(
            listOf(pt(a, 0, 1.0), pt(a, 1, 3.0), pt(a, 2, 5.0), pt(b, 3, 9.0)) +
                listOf(pt(a, 4, 50.0, acc = 80f), pt(a, 5, 50.0, lat = null, lon = null)),
        )
        assertThat(repo.catchUp()).isEqualTo(4)
        val cell = repo.queryLevel(world, 21).cells.single()
        assertThat(cell.n).isEqualTo(4)
        assertThat(cell.meanDose).isWithin(1e-9).of(4.5)
        assertThat(cell.maxDose).isEqualTo(9.0)
        assertThat(cell.west).isAtMost(17.0)
        assertThat(cell.east).isAtLeast(17.0)
        assertThat(cell.south).isAtMost(49.0)
        assertThat(cell.north).isAtLeast(49.0)
    }

    @Test fun incrementalCatchUpCountsOnlyNewSamples() = runBlocking<Unit> {
        val a = session()
        db.sampleDao().insertAll((0 until 100).map { pt(a, it, 1.0) })
        assertThat(repo.catchUp()).isEqualTo(100)
        assertThat(repo.catchUp()).isEqualTo(0)
        db.sampleDao().insertAll((100 until 130).map { pt(a, it, 7.0) } + pt(a, 200, 2.0, lat = 49.5, lon = 17.5))
        assertThat(repo.catchUp()).isEqualTo(31)
        val cells = repo.queryLevel(world, 21).cells.sortedBy { it.y }
        assertThat(cells).hasSize(2)
        val home = cells.first { it.n > 1 }
        assertThat(home.n).isEqualTo(130)
        assertThat(home.maxDose).isEqualTo(7.0)
        assertThat(home.sumDose).isWithin(1e-9).of(100 * 1.0 + 30 * 7.0)
        assertThat(db.heatDao().state()!!.lastRowId).isEqualTo(db.heatDao().maxSampleRowId())
    }

    @Test fun smallPagesGiveTheSameCacheAsOneBigPage() = runBlocking<Unit> {
        val a = session()
        db.sampleDao().insertAll((0 until 500).map { pt(a, it, 0.1 + it % 7, lat = 49.0 + (it % 13) * 0.0004, lon = 17.0 + (it % 5) * 0.0006) })
        repo.catchUp(pageSize = 37)
        val small = repo.queryLevel(world, 21).cells.sortedWith(compareBy({ it.x }, { it.y }))
        db.heatDao().setState(HeatState(1, 0, 0)) // force rebuild
        repo.catchUp(pageSize = 100_000)
        val big = repo.queryLevel(world, 21).cells.sortedWith(compareBy({ it.x }, { it.y }))
        assertThat(small).isEqualTo(big)
        assertThat(big.sumOf { it.n }).isEqualTo(500)
    }

    @Test fun everyLevelCountsEverySampleAndCoarseCellsAreFewer() = runBlocking<Unit> {
        val a = session()
        val rnd = Random(1)
        db.sampleDao().insertAll((0 until 2000).map { pt(a, it, rnd.nextDouble(), lat = 49.0 + rnd.nextDouble() * 0.02, lon = 17.0 + rnd.nextDouble() * 0.03) })
        repo.catchUp()
        var previous = Int.MAX_VALUE
        for (z in HeatTiles.LEVELS) {
            assertThat(total(z)).isEqualTo(2000)
            val cells = repo.queryLevel(world, z).cells.size
            assertThat(cells).isAtMost(previous)
            previous = cells
        }
    }

    @Test fun filtersByDateDetectorAndSessionSelection() = runBlocking<Unit> {
        val old = session(T0, T0 + 1000, serial = "A")
        val mid = session(T0 + 100_000, T0 + 200_000, serial = "B")
        val new = session(T0 + 500_000, null, serial = "A")
        db.sampleDao().insertAll(listOf(pt(old, 0, 1.0), pt(mid, 1, 2.0), pt(mid, 2, 2.0), pt(new, 3, 3.0), pt(new, 4, 3.0), pt(new, 5, 3.0)))
        repo.catchUp()
        assertThat(total(21)).isEqualTo(6)
        assertThat(total(21, HeatFilter(fromMs = T0 + 50_000))).isEqualTo(5)
        assertThat(total(21, HeatFilter(toMs = T0 + 150_000))).isEqualTo(3)
        assertThat(total(21, HeatFilter(fromMs = T0 + 150_000, toMs = T0 + 300_000))).isEqualTo(2) // overlaps mid only
        assertThat(total(21, HeatFilter(deviceKey = "A"))).isEqualTo(4)
        assertThat(total(21, HeatFilter(deviceKey = "B"))).isEqualTo(2)
        assertThat(total(21, HeatFilter(sessionIds = setOf(old, new)))).isEqualTo(4)
        assertThat(total(21, HeatFilter(sessionIds = setOf(old, new), deviceKey = "B"))).isEqualTo(0)
        assertThat(total(21, HeatFilter(sessionIds = setOf(mid, new), deviceKey = "B"))).isEqualTo(2)
        assertThat(total(21, HeatFilter(sessionIds = emptySet()))).isEqualTo(0)
        assertThat(repo.detectors().map { it.deviceKey }).containsExactly("A", "B")
    }

    @Test fun deletingASessionRemovesItsCells() = runBlocking<Unit> {
        val a = session()
        val b = session()
        db.sampleDao().insertAll(listOf(pt(a, 0, 1.0), pt(b, 1, 2.0)))
        repo.catchUp()
        assertThat(repo.cacheRows()).isEqualTo(2 * HeatTiles.LEVELS.size)
        db.sessionDao().delete(a)
        assertThat(total(21)).isEqualTo(1)
        assertThat(repo.cacheRows()).isEqualTo(HeatTiles.LEVELS.size)
    }

    @Test fun viewportOutsideTheDataIsEmptyAndLevelFollowsZoom() = runBlocking<Unit> {
        val a = session()
        db.sampleDao().insertAll(listOf(pt(a, 0, 1.0)))
        repo.catchUp()
        assertThat(repo.query(HeatBox(10.0, 10.0, 10.1, 10.1), 17.0).cells).isEmpty()
        assertThat(repo.query(HeatBox(48.99, 16.99, 49.01, 17.01), 19.0).z).isEqualTo(21)
        assertThat(repo.query(HeatBox(48.0, 16.0, 50.0, 18.0), 9.0).z).isEqualTo(13)
        assertThat(HeatTiles.levelFor(12.0)).isEqualTo(15)
        assertThat(HeatTiles.levelFor(14.5)).isEqualTo(17)
        assertThat(HeatTiles.levelFor(16.0)).isEqualTo(19)
    }

    @Test fun tileMathRoundTrips() {
        for ((lat, lon) in listOf(49.2 to 17.3, 50.9 to 12.9, 0.0 to 0.0, -33.9 to 151.2, 84.0 to -179.0)) {
            for (z in HeatTiles.LEVELS) {
                val x = HeatTiles.x(lon, z)
                val y = HeatTiles.y(lat, z)
                assertThat(lon).isAtLeast(HeatTiles.lonWest(x, z) - 1e-9)
                assertThat(lon).isAtMost(HeatTiles.lonWest(x + 1, z) + 1e-9)
                assertThat(lat).isAtMost(HeatTiles.latNorth(y, z) + 1e-9)
                assertThat(lat).isAtLeast(HeatTiles.latNorth(y + 1, z) - 1e-9)
            }
        }
        // ~12 m cells at 50 N on the finest level.
        assertThat(HeatTiles.cellMeters(21, 50.0)).isWithin(1.0).of(12.3)
    }

    /**
     * Synthetic-dataset benchmark. Default 200 000 samples; set env `FIELDTICK_HEAT_BENCH_SAMPLES=1000000`
     * for the 1 M run quoted in the docs. Prints `HEATBENCH` lines (timings in ms).
     */
    @Test fun benchmarkSyntheticSurveys() = runBlocking<Unit> {
        val target = System.getenv("FIELDTICK_HEAT_BENCH_SAMPLES")?.toIntOrNull() ?: 200_000
        val perSession = 5_000
        val sessions = (target + perSession - 1) / perSession
        val rnd = Random(42)
        val t0 = System.nanoTime()
        val sql = db.openHelper.writableDatabase
        val ids = ArrayList<Long>()
        db.runInTransaction {
            val ins = sql.compileStatement(
                "INSERT INTO samples (sessionId, wallMs, elapsedMs, cps, cpsErrPct, doseRateMicroSvH, doseRateErrPct, lat, lon, accuracyM, altitudeM) " +
                    "VALUES (?, ?, ?, ?, 5.0, ?, 0.0, ?, ?, ?, 300.0)",
            )
            for (s in 0 until sessions) {
                val sid = sql.compileStatement("INSERT INTO sessions (uuid, startWallMs, endWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate, deviceDriver, deviceKey) VALUES ('u$s', ${T0 + s * 86_400_000L}, ${T0 + s * 86_400_000L + 3_600_000}, 'RC-${s % 3}', 'RC-110', 'f', 'n$s', '', 0, 0, 0, 0, 0, 1, 'radiacode', 'RC-${s % 3}')").executeInsert()
                ids += sid
                // A walk started somewhere in a 60 x 40 km area, 2 Hz, ~1.4 m/s, with a few hot spots.
                var lat = 49.3 + rnd.nextDouble() * 0.36
                var lon = 16.8 + rnd.nextDouble() * 0.7
                var heading = rnd.nextDouble() * 6.28
                for (i in 0 until perSession) {
                    heading += (rnd.nextDouble() - 0.5) * 0.3
                    lat += Math.cos(heading) * 0.7 / 111_195.0
                    lon += Math.sin(heading) * 0.7 / (111_195.0 * Math.cos(Math.toRadians(lat)))
                    val hot = if (i % 997 < 6) 2.0 + rnd.nextDouble() * 5 else 0.0
                    val dose = 0.08 + rnd.nextDouble() * 0.1 + hot
                    val hasFix = rnd.nextInt(10) != 0
                    ins.clearBindings()
                    ins.bindLong(1, sid); ins.bindLong(2, T0 + s * 86_400_000L + i * 500L); ins.bindLong(3, i * 500L)
                    ins.bindDouble(4, dose * 100); ins.bindDouble(5, dose)
                    if (hasFix) { ins.bindDouble(6, lat); ins.bindDouble(7, lon); ins.bindDouble(8, 3.0 + rnd.nextDouble() * 30) } else { ins.bindNull(6); ins.bindNull(7); ins.bindNull(8) }
                    ins.executeInsert()
                }
            }
        }
        val insertMs = (System.nanoTime() - t0) / 1e6
        val total = sessions * perSession

        val t1 = System.nanoTime()
        val counted = repo.catchUp()
        val buildMs = (System.nanoTime() - t1) / 1e6
        val rows = repo.cacheRows()
        assertThat(counted).isGreaterThan(total / 2)

        // Incremental: 1 000 more samples in the last session.
        val last = ids.last()
        db.sampleDao().insertAll((0 until 1000).map { pt(last, 1_000_000 + it, 0.2, lat = 49.5 + it * 1e-6, lon = 17.0) })
        val t2 = System.nanoTime()
        val inc = repo.catchUp()
        val incMs = (System.nanoTime() - t2) / 1e6
        assertThat(inc).isEqualTo(1000)

        fun timed(box: HeatBox, zoom: Double, filter: HeatFilter = HeatFilter()): Triple<Double, Int, Int> {
            repeat(2) { runBlocking { repo.query(box, zoom, filter) } }
            val t = System.nanoTime()
            val h = runBlocking { repo.query(box, zoom, filter) }
            return Triple((System.nanoTime() - t) / 1e6, h.cells.size, h.z)
        }
        val country = timed(HeatBox(48.5, 12.0, 51.1, 18.9), 8.0)
        val region = timed(HeatBox(49.3, 16.8, 49.7, 17.5), 11.0)
        val town = timed(HeatBox(49.45, 17.0, 49.55, 17.2), 14.0)
        val street = timed(HeatBox(49.50, 17.00, 49.51, 17.02), 17.0)
        val screen = timed(HeatBox(49.500, 17.000, 49.502, 17.004), 19.0)
        val filtered = timed(HeatBox(49.3, 16.8, 49.7, 17.5), 11.0, HeatFilter(deviceKey = "RC-1", fromMs = T0 + 30 * 86_400_000L))
        // Reference: what any unindexed approach pays at least once, a scan of the samples table.
        val rawScanMs = run {
            val s = System.nanoTime()
            db.query("SELECT COUNT(*), MAX(doseRateMicroSvH) FROM samples WHERE lat IS NOT NULL", null).use { it.moveToFirst() }
            (System.nanoTime() - s) / 1e6
        }

        fun f(t: Triple<Double, Int, Int>) = "%.1f ms (%d cells, z%d)".format(t.first, t.second, t.third)
        println("HEATBENCH samples=$total sessions=$sessions insert=%.0f ms".format(insertMs))
        println("HEATBENCH full-build=%.0f ms (%.0f samples/s) cacheRows=$rows".format(buildMs, counted / buildMs * 1000))
        println("HEATBENCH incremental(1000)=%.1f ms".format(incMs))
        println("HEATBENCH query country=${f(country)} region=${f(region)} town=${f(town)} street=${f(street)} screen=${f(screen)} filtered=${f(filtered)}")
        println("HEATBENCH baseline full-table scan (COUNT+MAX over samples with GPS)=%.0f ms".format(rawScanMs))
        // Generous gates (JVM, shared CI): the point is "not a scan of the samples table".
        assertThat(country.first).isLessThan(2_000.0)
        assertThat(screen.first).isLessThan(500.0)
        assertThat(incMs).isLessThan(2_000.0)
    }
}
