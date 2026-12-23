package app.fieldtick.ui.records

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.storage.FileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Document
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Robolectric + a single test dispatcher for Main, IO and compute; real [FileStore] on temp dirs. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
abstract class RecordsTestBase {
    @get:Rule val tmp = TemporaryFolder()

    protected val dispatcher = StandardTestDispatcher()
    protected val dispatchers = RecordsDispatchers(io = dispatcher, compute = dispatcher)
    protected lateinit var files: FileStore
    protected lateinit var store: FakeRecordsStore
    protected val effects = mutableListOf<RecordsEffect>()
    private val viewModels = mutableListOf<ViewModel>()

    /**
     * Stands in for the app scope. Not `backgroundScope`: `advanceUntilIdle` does not run background-only
     * work, and the ViewModels do real work there (deletes, exports).
     */
    protected val testAppScope = CoroutineScope(SupervisorJob() + dispatcher)

    @Before fun setUpBase() {
        Dispatchers.setMain(dispatcher)
        files = FileStore(ApplicationProvider.getApplicationContext(), tmp.newFolder("files"), tmp.newFolder("cache"), null)
        store = FakeRecordsStore(files)
    }

    @After fun tearDownBase() {
        viewModels.forEach { it.viewModelScope.cancel() }
        testAppScope.cancel()
        Dispatchers.resetMain()
    }

    protected fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) { block() }

    /** Registers [vm] for cleanup and collects its effects + a state flow (keeps `WhileSubscribed` flows hot). */
    protected fun <VM : RecordsViewModel> TestScope.track(vm: VM, vararg flows: Flow<*>): VM {
        viewModels += vm
        testAppScope.launch { vm.effects.collect { effects += it } }
        flows.forEach { f -> testAppScope.launch { f.collect { } } }
        return vm
    }

    @Suppress("UnusedReceiverParameter")
    protected val TestScope.app: CoroutineScope get() = testAppScope

    protected inline fun <reified E : RecordsEffect> lastEffect(): E = effects.filterIsInstance<E>().last()

    protected fun xml(file: File): Document =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)

    // ---- fixtures -------------------------------------------------------------------------------

    protected val lat0 = 50.372012345
    protected val lon0 = 12.915034567

    /** 50 samples walking north-east, hottest at index 25. */
    protected fun walk(n: Int = 50, withGps: Boolean = true): List<SamplePoint> = List(n) { i ->
        SamplePoint(
            sessionId = 0, wallMs = T0 + i * 1000L, elapsedMs = 1_000_000L + i * 1000L,
            cps = if (i == 25) 900.0 else 20.0 + i % 3, cpsErrPct = 10.0,
            doseRateMicroSvH = if (i == 25) 11.7 else 0.13 + (i % 3) * 0.01, doseRateErrPct = 12.0,
            lat = if (withGps) lat0 + i * 0.000013 else null,
            lon = if (withGps) lon0 + i * 0.000021 else null,
            accuracyM = if (withGps) 4f else null,
            altitudeM = if (withGps) 812.0 else null,
        )
    }

    protected fun session(name: String = "Svornost dump") = Session(
        startWallMs = T0, endWallMs = T0 + 49_000, deviceSerial = "RC-110-000123", deviceModel = "RadiaCode-110",
        firmware = "4.15", name = name, note = "private note", backgroundCps = 15.0, backgroundMicroSvH = 0.13,
        maxDoseRate = 11.7, maxCps = 900.0, sessionDoseMicroSv = 0.01, distanceM = 140.0,
    )

    protected fun find(sessionId: Long?, name: String = "Uraninite?") = Find(
        sessionId = sessionId, wallMs = T0 + 25_000, lat = lat0 + 25 * 0.000013, lon = lon0 + 25 * 0.000021, accuracyM = 4f,
        name = name, note = "on the dump", peakDoseRate = 11.7, peakCps = 900.0, ratio = 90.0,
    )
}
