package app.fieldtick.ui.map

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.CoverageRepository
import app.fieldtick.data.coverage.GroupCoverage
import app.fieldtick.data.db.AreaKind
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.LocalProjection
import app.fieldtick.prefs.UiPrefs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The lanes walked through survive a restart with the sweep (a new controller reads them back) and go with the sweep. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PassedLanesPersistenceTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: FieldTickDatabase
    private lateinit var repo: CoverageRepository
    private val scope = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + SupervisorJob())
    private val proj = LocalProjection(50.0, 14.0)

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ctx, FieldTickDatabase::class.java).allowMainThreadQueries().build()
        repo = CoverageRepository(db, Dispatchers.IO) { 1_000L }
        PrefsPassedLanesStore(ctx).clear()
    }

    @After fun tearDown() { scope.cancel(); db.close(); PrefsPassedLanesStore(ctx).clear() }

    private fun controller(store: PassedLanesStore) = CoverageSweepController(
        scope = scope, repo = { repo }, prefs = flowOf(UiPrefs()), updatePrefs = {}, activeSessionId = { null },
        group = MutableStateFlow<GroupCoverage?>(null), speak = {}, tickMs = 3_600_000, terrain = NoTerrainSource, passedStore = store,
    )

    private fun waitFor(what: String, cond: () -> Boolean) = runBlocking {
        repeat(500) { if (cond()) return@runBlocking; delay(20) }
        error("timed out: $what")
    }

    private fun rect(w: Double, h: Double) = GeoPolygon(
        listOf(-w / 2 to -h / 2, w / 2 to -h / 2, w / 2 to h / 2, -w / 2 to h / 2).map { (x, y) -> proj.toGeo(LocalProjection.Pt(x, y)).let { GeoPoint(it.lat, it.lon) } },
    )

    @Test fun storeKeepsTheSetPerSweepAndForgetsOtherSweeps() {
        val store = PrefsPassedLanesStore(ctx)
        assertThat(store.load(7, 1_000L)).isEmpty()
        store.save(7, 1_000L, setOf(3, 1, 2))
        assertThat(PrefsPassedLanesStore(ctx).load(7, 1_000L)).containsExactly(1, 2, 3)
        assertThat(store.load(8, 1_000L)).isEmpty()
        assertThat(store.load(7, 2_000L)).isEmpty()
        store.clear()
        assertThat(store.load(7, 1_000L)).isEmpty()
    }

    @Test fun aRestartedControllerCountsTheStoredLanesAndEndingClearsThem() {
        val id = runBlocking { repo.saveAreaOf("Halda", rect(80.0, 40.0), AreaKind.DRAWN)!! }
        runBlocking { repo.startSweep(id, 4.0) }
        val store = PrefsPassedLanesStore(ctx)
        store.save(id, 1_000L, setOf(0))
        val c = controller(PrefsPassedLanesStore(ctx))
        try {
            c.start()
            waitFor("running") { c.ui.sweep != null }
            assertThat(c.ui.sweep!!.doneMine).isAtLeast(1)
            c.stopSweep()
            waitFor("stopped") { c.ui.sweep == null }
            assertThat(store.load(id, 1_000L)).isEmpty()
        } finally { c.stop() }
    }
}
