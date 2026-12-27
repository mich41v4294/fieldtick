package app.fieldtick.ui.map

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.CoverageRepository
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.group.Group
import app.fieldtick.group.Outing
import app.fieldtick.group.Scenario
import app.fieldtick.group.SimNetwork
import app.fieldtick.group.SimNode
import app.fieldtick.model.coverage.AreaCoverage
import app.fieldtick.data.CoverageBox
import app.fieldtick.model.coverage.CoverageGrid
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.LocalProjection
import app.fieldtick.prefs.UiPrefs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Group outings and the coverage layer with the REAL engine (simulated network, three phones), the real
 * [GroupCoverageAdapter] and [CoverageSweepController], and a real (Room, in-memory) [CoverageRepository]:
 * the union of three members, healing after a partition (twice, idempotent) and what stays after the outing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GroupCoverageRealCoreTest {
    private val db = FieldTickDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val repo = CoverageRepository(db, Dispatchers.IO) { 5_000_000L }
    private val ui = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val proj = LocalProjection(50.0, 14.0)
    private val grid = CoverageGrid.GRID_ID

    private val area = GeoPolygon(listOf(
        proj.toGeo(LocalProjection.Pt(0.0, 0.0)), proj.toGeo(LocalProjection.Pt(60.0, 0.0)),
        proj.toGeo(LocalProjection.Pt(60.0, 30.0)), proj.toGeo(LocalProjection.Pt(0.0, 30.0)),
    ))
    private val world = CoverageBox(49.0, 13.0, 51.0, 15.0)
    private val areaCells = AreaCoverage.cellsIn(area).cells
    private val partB = areaCells.take(areaCells.size * 4 / 10).toLongArray()
    private val partC = areaCells.drop(areaCells.size * 6 / 10).toLongArray()

    private lateinit var net: SimNetwork
    private lateinit var a: SimNode
    private lateinit var b: SimNode
    private lateinit var c: SimNode
    private lateinit var group: Group
    private lateinit var outing: Outing
    private lateinit var adapter: GroupCoverageAdapter
    private var controller: CoverageSweepController? = null
    private var sessionId: Long? = null

    @Before fun setUp() {
        net = SimNetwork(11)
        a = net.node("a"); b = net.node("b"); c = net.node("c")
        Scenario.linkAll(net, listOf(a, b, c))
        group = Scenario.formGroup(net, a, listOf(b, c))
        outing = Scenario.outing(net, a, group.id, listOf(b, c))
        adapter = GroupCoverageAdapter(a.repo, net.scopeFor()) { net.wallNow() }
        net.advance(2_000)
    }

    @After fun tearDown() {
        controller?.stop(); ui.cancel(); db.close()
    }

    private fun startController(): CoverageSweepController = CoverageSweepController(
        scope = ui, repo = { repo }, prefs = flowOf(UiPrefs()), updatePrefs = { }, activeSessionId = { sessionId },
        group = adapter.active, speak = { }, tickMs = 50,
    ).also { it.start(); controller = it }

    /** My own walk: a real session with samples (the coverage layer derives my cells from them). */
    private fun walkMine(): Int = runBlocking {
        val sid = db.sessionDao().insert(Session(startWallMs = 1_000_000L, endWallMs = null, deviceSerial = "RC-110-1"))
        sessionId = sid
        db.sampleDao().insertAll((0 until 15).map { s ->
            val p = proj.toGeo(LocalProjection.Pt(1.4 * s + 20, 15.0))
            SamplePoint(sessionId = sid, wallMs = 1_000_000L + s * 1000L, elapsedMs = s * 1000L, cps = 20.0, cpsErrPct = 5.0,
                doseRateMicroSvH = 0.1, lat = p.lat, lon = p.lon, accuracyM = 4f)
        })
        repo.catchUp()
        repo.cellCount(sid)
    }

    private fun until(maxMs: Long = 20_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + maxMs
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(40) }
        return cond()
    }

    private fun remoteCount() = runBlocking { repo.remoteCellCount() }
    private fun percent() = runBlocking { repo.measure(area, extra = null).percent }
    private fun remoteByMember() = runBlocking { repo.remoteCells(world) }

    private fun expectedRemote() = (partB.toSet() + partC.toSet()).size

    @Test fun threeMembersUnionFillsTheLayerLiveAndMyCellsReachTheOthers() {
        val mine = walkMine()
        assertThat(mine).isGreaterThan(10)
        val ctl = startController()
        assertThat(until { ctl.ui.inOuting }).isTrue()
        b.exec { b.feed.onCoverage(grid, partB) }
        c.exec { c.feed.onCoverage(grid, partC) }
        net.advance(90_000)

        assertThat(until { remoteCount() == expectedRemote() }).isTrue()
        // Per member, never filed under me
        val by = remoteByMember()
        assertThat(by.keys).containsExactly(b.id.hex, c.id.hex)
        assertThat(by.getValue(b.id.hex).toSet()).isEqualTo(partB.toSet())
        assertThat(by.getValue(c.id.hex).toSet()).isEqualTo(partC.toSet())

        // The layer ("all surveys") shows my cells and both friends'; the percent counts the union
        val shown = runBlocking { repo.cells(world, includeRemote = true).cells.toSet() }
        val mineOnly = runBlocking { repo.cells(world, includeRemote = false).cells.toSet() }
        assertThat(mineOnly).isNotEmpty()
        assertThat(shown).containsAtLeastElementsIn(partB.toSet() + partC.toSet() + mineOnly)
        val expected = (areaCells.toSet().intersect(shown)).size * 100.0 / areaCells.size
        assertThat(percent()).isWithin(0.5).of(expected)
        assertThat(percent()).isGreaterThan((partB.size + partC.size) * 100.0 / areaCells.size - 0.5)

        // My own cells were published while the outing ran (even with the layer off): a friend can read them
        net.advance(90_000)
        val seenByB = b.exec { b.repo.coverage.union(grid) }
        assertThat(seenByB.filterValues { it == a.id }.keys).containsAtLeastElementsIn(mineOnly)
    }

    @Test fun healingAPartitionFillsTheGapsIdempotently() {
        val ctl = startController()
        assertThat(until { ctl.ui.inOuting }).isTrue()
        net.partition(setOf(a), setOf(b, c))
        net.advance(15_000)
        b.exec { b.feed.onCoverage(grid, partB) }
        c.exec { c.feed.onCoverage(grid, partC) }
        net.advance(120_000)
        assertThat(remoteCount()).isEqualTo(0)

        net.healAll()
        net.advance(180_000)
        assertThat(until { remoteCount() == expectedRemote() }).isTrue()
        val percentAfterFirstHeal = percent()
        val rowsAfterFirstHeal = remoteCount()
        assertThat(percentAfterFirstHeal).isGreaterThan(0.0)

        // a second partition and heal changes nothing (no duplicate rows, same percent)
        net.partition(setOf(a), setOf(b, c))
        net.advance(60_000)
        net.healAll()
        net.advance(180_000)
        Thread.sleep(500)
        assertThat(remoteCount()).isEqualTo(rowsAfterFirstHeal)
        assertThat(percent()).isEqualTo(percentAfterFirstHeal)

        // a fresh controller (screen reopened) seeds from the stored union: still the same rows
        controller?.stop()
        val again = startController()
        assertThat(until { again.ui.inOuting }).isTrue()
        Thread.sleep(500)
        assertThat(remoteCount()).isEqualTo(rowsAfterFirstHeal)
        assertThat(remoteByMember().keys).containsExactly(b.id.hex, c.id.hex)
    }

    @Test fun cellsThatArrivedWhileTheLayerWasNotWatchingAreSeededAndSurviveTheOutingsEnd() {
        b.exec { b.feed.onCoverage(grid, partB) }
        net.advance(90_000)
        // nobody collected remoteCells yet: the store has them, the controller seeds from it
        val ctl = startController()
        assertThat(until { remoteCount() == partB.toSet().size }).isTrue()
        val before = percent()
        assertThat(before).isGreaterThan(0.0)

        // my outing ends: the group is no longer active, the cells stay in the layer and the percent
        a.exec { a.repo.leaveOuting(outing.id) }
        net.advance(5_000)
        assertThat(until { ctl.ui.inOuting.not() }).isTrue()
        assertThat(remoteCount()).isEqualTo(partB.toSet().size)
        assertThat(percent()).isEqualTo(before)
        assertThat(runBlocking { repo.cells(world, includeRemote = true).cells.toSet() }).containsAtLeastElementsIn(partB.toSet())
    }
}
