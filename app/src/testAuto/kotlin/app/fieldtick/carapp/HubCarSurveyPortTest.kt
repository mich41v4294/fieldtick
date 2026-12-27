package app.fieldtick.carapp

import app.fieldtick.car.CarPhase
import app.fieldtick.car.CarSessionHub
import app.fieldtick.car.CarStartBlock
import app.fieldtick.car.CarSurveyState
import app.fieldtick.car.MarkSpotResult
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Test
import app.fieldtick.car.CarStartResult as HubStart

private class FakeHub(initial: CarSurveyState = CarSurveyState()) : CarSessionHub {
    override val state: StateFlow<CarSurveyState> get() = flow
    val flow = MutableStateFlow(initial)
    var startResult: HubStart = HubStart.Started
    var markResult: MarkSpotResult = MarkSpotResult.Saved(1)
    val startArgs = mutableListOf<Boolean>()
    var stops = 0
    override fun start(replaceRunningRecording: Boolean): HubStart { startArgs += replaceRunningRecording; return startResult }
    override fun stop() { stops++ }
    override suspend fun markSpot(): MarkSpotResult = markResult
    override fun setMuted(muted: Boolean) {}
    override fun setPassenger(passenger: Boolean) {}
    override fun dismissSummary() {}
}

class HubCarSurveyPortTest {
    private val fmt: (Double) -> Pair<String, String> = { "%.2f".format(java.util.Locale.ROOT, it) to "µSv/h" }
    private val driving = CarSurveyState(
        phase = CarPhase.DRIVING, startBlock = null, doseRateMicroSvH = 0.31, level = AlarmLevel.WARNING, durationMs = 7 * 60_000L,
    )

    @Test fun idleWithoutBlockCanStart() {
        val v = HubCarSurveyPort.fromState(CarSurveyState(startBlock = null), fmt)
        assertThat(v.running).isFalse()
        assertThat(v.canStart).isTrue()
    }

    @Test fun idleWithABlockCannotStartWithoutThePhone() {
        assertThat(HubCarSurveyPort.fromState(CarSurveyState(), fmt).canStart).isFalse()
    }

    @Test fun summaryLooksIdleInTheCar() {
        val v = HubCarSurveyPort.fromState(CarSurveyState(phase = CarPhase.SUMMARY, startBlock = null), fmt)
        assertThat(v.running).isFalse()
        assertThat(v.value).isNull()
    }

    @Test fun drivingShowsFormattedDoseLevelAndMinutes() {
        val v = HubCarSurveyPort.fromState(driving, fmt)
        assertThat(v.running).isTrue()
        assertThat(v.value).isEqualTo("0.31")
        assertThat(v.unit).isEqualTo("µSv/h")
        assertThat(v.level).isEqualTo(AlarmLevel.WARNING)
        assertThat(v.elapsedMinutes).isEqualTo(7L)
        assertThat(v.link).isEqualTo(CarLink.LIVE)
        assertThat(v.canMark).isTrue()
    }

    @Test fun linkLostNeverShowsTheLastValueAsLive() {
        val v = HubCarSurveyPort.fromState(driving.copy(linkLost = true, doseRateMicroSvH = null), fmt)
        assertThat(v.link).isEqualTo(CarLink.NO_DATA)
        assertThat(v.value).isNull()
        assertThat(HubCarSurveyPort.fromState(driving.copy(level = AlarmLevel.CONNECTION_LOST, doseRateMicroSvH = null), fmt).link)
            .isEqualTo(CarLink.LOST)
    }

    @Test fun waitingForTheFirstReadingIsConnecting() {
        assertThat(HubCarSurveyPort.fromState(driving.copy(doseRateMicroSvH = null), fmt).link).isEqualTo(CarLink.CONNECTING)
    }

    @Test fun noGpsMeansNoMarking() {
        assertThat(HubCarSurveyPort.fromState(driving.copy(gpsLost = true), fmt).canMark).isFalse()
    }

    @Test fun startNeverReplacesARunningRecordingAndMapsBlocksToPhoneReasons() {
        val hub = FakeHub()
        val port = HubCarSurveyPort(hub, fmt)
        assertThat(port.start()).isEqualTo(CarStartResult.Started)
        val expected = mapOf(
            CarStartBlock.NO_DETECTOR to CarNeedsPhone.NO_DETECTOR,
            CarStartBlock.WALK_RECORDING_RUNNING to CarNeedsPhone.RECORDING_RUNNING,
            CarStartBlock.NO_GPS_PERMISSION to CarNeedsPhone.LOCATION,
            CarStartBlock.LOCATION_OFF to CarNeedsPhone.LOCATION,
            CarStartBlock.RECORDING_FAILED to CarNeedsPhone.OTHER,
        )
        assertThat(expected.keys).containsExactlyElementsIn(CarStartBlock.values().toList())
        expected.forEach { (block, why) ->
            hub.startResult = HubStart.Blocked(block)
            assertThat(port.start()).isEqualTo(CarStartResult.NeedsPhone(why))
        }
        assertThat(hub.startArgs.toSet()).containsExactly(false)
    }

    @Test fun stopAndMarkGoThroughTheHub() = runBlocking {
        val hub = FakeHub(driving)
        val port = HubCarSurveyPort(hub, fmt)
        port.stop()
        assertThat(hub.stops).isEqualTo(1)
        assertThat(port.markSpot()).isEqualTo(CarMarkResult.SAVED)
        hub.markResult = MarkSpotResult.NoPosition
        assertThat(port.markSpot()).isEqualTo(CarMarkResult.NO_POSITION)
        hub.markResult = MarkSpotResult.NotDriving
        assertThat(port.markSpot()).isEqualTo(CarMarkResult.FAILED)
    }

    @Test fun observingFollowsHubStateAndStopsOnClose() {
        val hub = FakeHub()
        val port = HubCarSurveyPort(hub, fmt, scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
        var calls = 0
        val sub = port.observe { calls++ }
        val afterSubscribe = calls
        hub.flow.value = driving
        assertThat(calls).isGreaterThan(afterSubscribe)
        sub.close()
        val closed = calls
        hub.flow.value = driving.copy(doseRateMicroSvH = 0.5)
        assertThat(calls).isEqualTo(closed)
    }
}
