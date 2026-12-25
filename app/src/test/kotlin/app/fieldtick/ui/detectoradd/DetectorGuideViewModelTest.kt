package app.fieldtick.ui.detectoradd

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.radiacode.RadiacodeDriver
import app.fieldtick.engine.SurveyClock
import app.fieldtick.model.LinkState
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.Target
import app.fieldtick.ui.device.FakeSurveyCommands
import app.fieldtick.ui.device.FakeText
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Picker/manual navigation state of the detector-addition assistant. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DetectorGuideViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val registry = DriverRegistry(listOf(RadiacodeDriver()))
    private val commands = FakeSurveyCommands()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm(scope: kotlinx.coroutines.CoroutineScope) = DetectorGuideViewModel(
        session = DeviceSession(
            ApplicationProvider.getApplicationContext(),
            scope,
            object : SurveyClock {
                override fun elapsedMs() = 0L
                override fun wallMs() = 1_700_000_000_000L
            },
            drivers = registry,
            captureDir = { null },
        ),
        commands = commands,
        registry = registry,
        developerMode = flowOf(false),
        configStore = null,
        reportStore = object : DetectorGuideReportStore {
            override suspend fun create(report: DetectorGuideReport): DetectorGuideSharedReport =
                throw AssertionError("report creation is not part of picker navigation")
        },
        appInfo = { "test app" },
        appSettingsSnapshot = { "{}" },
        text = FakeText,
        nowWallMs = { 0L },
    )

    @Test
    fun `the registered drivers are offered and selecting one prefills the manual configuration`() = runTest(dispatcher) {
        val vm = vm(backgroundScope)
        advanceUntilIdle()
        assertThat(vm.state.value.drivers.map { it.key }).contains("radiacode")
        assertThat(vm.state.value.manualSelected).isFalse()

        vm.selectDriver("radiacode")
        val state = vm.state.value
        assertThat(state.manual.driverId).isEqualTo("radiacode")
        assertThat(state.manualSelected).isFalse()
        assertThat(state.manualError).isNull()
    }

    @Test
    fun `the manual option returns to a brand-new detector selection even after a driver was picked`() = runTest(dispatcher) {
        val vm = vm(backgroundScope)
        advanceUntilIdle()
        vm.selectDriver("radiacode")
        vm.updateManual(vm.state.value.manual.copy(endpoint = "C4:4F:33:12:AB:9E"))

        vm.selectManual()
        val state = vm.state.value
        assertThat(state.manualSelected).isTrue()
        assertThat(state.manual).isEqualTo(DetectorGuideManualConfig())
        assertThat(state.manualError).isNull()
        // And a driver can still be picked afterwards.
        vm.selectDriver("radiacode")
        assertThat(vm.state.value.manualSelected).isFalse()
        assertThat(vm.state.value.manual.driverId).isEqualTo("radiacode")
    }

    @Test
    fun `an invalid manual configuration reports the error and both options clear it`() = runTest(dispatcher) {
        val vm = vm(backgroundScope)
        advanceUntilIdle()
        vm.selectManual()
        assertThat(vm.manualTarget()).isNull()
        assertThat(vm.state.value.manualError).contains("Unknown driver id")

        // Picking the manual option again starts clean.
        vm.selectManual()
        assertThat(vm.state.value.manualError).isNull()

        vm.updateManual(vm.state.value.manual.copy(driverId = "nope"))
        assertThat(vm.manualTarget()).isNull()
        assertThat(vm.state.value.manualError).isNotNull()
        vm.selectDriver("radiacode")
        assertThat(vm.state.value.manualError).isNull()
    }

    @Test
    fun `connecting manually advances to the connection step and clears stale errors`() = runTest(dispatcher) {
        val vm = vm(backgroundScope)
        advanceUntilIdle()
        vm.selectManual()
        vm.updateManual(
            vm.state.value.manual.copy(
                driverId = "radiacode",
                transport = DetectorGuideTransport.BLE,
                endpoint = "C4:4F:33:12:AB:9E",
            ),
        )
        val target = vm.manualTarget()
        assertThat(target).isNotNull()
        vm.connect(target!!)
        val state = vm.state.value
        assertThat(state.step).isEqualTo(DetectorGuideStep.CONNECTION)
        assertThat(state.link).isEqualTo(LinkState.CONNECTING)
        assertThat(state.manualError).isNull()
        assertThat(state.error).isNull()
        assertThat(commands.saved).isEqualTo(Target.Ble("C4:4F:33:12:AB:9E", "RadiaCode", "radiacode"))
    }

    @Test
    fun `restart returns to the driver picker without a manual selection`() = runTest(dispatcher) {
        val vm = vm(backgroundScope)
        advanceUntilIdle()
        vm.selectManual()
        assertThat(vm.state.value.manualSelected).isTrue()
        vm.restart()
        assertThat(vm.state.value.step).isEqualTo(DetectorGuideStep.DRIVER)
        assertThat(vm.state.value.manualSelected).isFalse()
    }
}