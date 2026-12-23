package app.fieldtick.ui.records

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.storage.FileStore
import app.fieldtick.sessions.photo.PhotoLoader
import app.fieldtick.sessions.model.PhotoRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Each route composes with fake deps (schematic map instead of MapLibre) and shows its data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RecordsRoutesSmokeTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val files by lazy { FileStore(ApplicationProvider.getApplicationContext(), tmp.newFolder("f"), tmp.newFolder("c"), null) }
    private val store by lazy { FakeRecordsStore(files) }
    private val device = FakeSpectrumDevice()
    private val deps by lazy {
        RecordsDeps(
            store, files, device, MemoryRecordsPrefs(),
            object : PhotoLoader {
                override fun peek(ref: PhotoRef, maxSidePx: Int) = null
                override suspend fun load(ref: PhotoRef, maxSidePx: Int) = null
            },
            scope, null,
        )
    }

    @After fun tearDown() = scope.cancel()

    private fun seed(): Pair<Long, Long> {
        val sid = store.addSession(
            Session(startWallMs = T0, endWallMs = T0 + 60_000, deviceSerial = "RC-110-000123", deviceModel = "RC-110", name = "Svornost walk", maxDoseRate = 2.0, backgroundMicroSvH = 0.12),
            List(30) { i -> SamplePoint(sessionId = 0, wallMs = T0 + i * 2000L, elapsedMs = i * 2000L, cps = 20.0 + i, cpsErrPct = 10.0, doseRateMicroSvH = 0.12 + i * 0.05, lat = 50.37 + i * 1e-5, lon = 12.91 + i * 1e-5, accuracyM = 4f) },
        )
        val fid = store.addFind(Find(sessionId = sid, wallMs = T0 + 30_000, lat = 50.3702, lon = 12.9102, name = "Torbernite crust", peakDoseRate = 2.0, peakCps = 160.0))
        return sid to fid
    }

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun host(content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalRecordsDeps provides deps, LocalRecordsMapEnabled provides false) { content() }
    }

    @Test fun sessionsListAndDetail() {
        val (sid, _) = seed()
        var opened: Long? = null
        host { SessionsRoute(onOpenSession = { opened = it }, onOpenFinds = {}, onOpenRocks = {}, onBack = null) }
        waitForText("Svornost walk")
        check(opened == null)
    }

    @Test fun sessionDetailWithMapPreview() {
        val (sid, _) = seed()
        host { SessionDetailRoute(sid, onBack = {}, onOpenFind = {}) }
        waitForText("Torbernite crust")
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithContentDescription("Map of the walk", substring = true).fetchSemanticsNode() }.isSuccess
        }
    }

    @Test fun findsLeaderboardDetailAndRocks() {
        val (_, fid) = seed()
        host { FindsRoute(onOpenFind = {}, onOpenRocks = {}, onOpenSessions = {}) }
        waitForText("Torbernite crust")
    }

    @Test fun findDetail() {
        val (_, fid) = seed()
        host { FindDetailRoute(fid, onBack = {}, onOpenSession = {}, onOpenSpectrum = {}, onNavigateTo = { _, _, _ -> }) }
        waitForText("Torbernite crust")
    }

    @Test fun rockRanking() {
        seed()
        host { RockRankingRoute(onBack = {}, onOpenFind = {}) }
        compose.waitForIdle()
    }

    @Test fun spectrumSnapshotAndList() {
        val id = store.addSpectrum(snapshot(name = "Monazite pebble"))
        host { SpectrumListRoute(onBack = {}, onOpenSnapshot = {}) }
        waitForText("Monazite pebble")
    }

    @Test fun spectrumSnapshotView() {
        val id = store.addSpectrum(snapshot(name = "Monazite pebble"))
        host { SpectrumRoute(snapshotId = id, onBack = {}, onOpenSnapshots = {}) }
        waitForText("RC-110")
    }
}
