package app.fieldtick.car

import app.fieldtick.car.SyntheticDrive.LAT
import app.fieldtick.car.SyntheticDrive.T0
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CarSurveyControllerTest {
    private class FakePort : CarEnginePort {
        override val facts = MutableStateFlow(CarEngineFacts())
        override val settings = MutableStateFlow(CarSettings())
        var now = T0
        val spoken = ArrayList<CarCue>()
        val pins = ArrayList<RevisitPin>()
        val events = ArrayList<Triple<Long, String, String>>()
        var stopCalls = 0
        var startCalls = 0
        var startResult: Result<Long> = Result.success(7L)
        var openSession: Long? = null
        var storedSamples: List<DriveSample> = emptyList()
        var savePinFails = false

        override suspend fun saveSettings(settings: CarSettings) { this.settings.value = settings }
        val muteCalls = ArrayList<Boolean>()
        /** Like the engine: the app-wide mute comes back as a fact. */
        override fun setMuted(muted: Boolean) { muteCalls += muted; facts.value = facts.value.copy(muted = muted) }
        override fun nowWallMs() = now
        override suspend fun startDriveRecording(params: CarParams): Result<Long> { startCalls++; return startResult }
        override suspend fun stopRecording() { stopCalls++ }
        override suspend fun savePin(sessionId: Long?, pin: RevisitPin): Long? = if (savePinFails) null else { pins += pin; pins.size.toLong() }
        override suspend fun logDriveEvent(sessionId: Long, kind: String, payload: String, wallMs: Long) { events += Triple(sessionId, kind, payload) }
        override suspend fun openDriveSession() = openSession
        override suspend fun loadDriveSamples(sessionId: Long) = storedSamples
        override suspend fun revisitCount(sessionId: Long) = 2
        override fun speak(cue: CarCue) { spoken += cue }
    }

    private fun TestScope.setup(port: FakePort = FakePort()): Pair<FakePort, CarSurveyController> {
        // Eager collectors: a facts update is processed before the assignment returns.
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        return port to CarSurveyController(port, scope, restoreTimeoutMs = 1_000)
    }

    private fun FakePort.engineUp(recording: Boolean = false, session: Long? = null, gps: CarGpsStatus = CarGpsStatus.OK) {
        facts.value = facts.value.copy(engineRunning = true, recordingActive = recording, recordingSessionId = session, gps = gps)
    }

    private fun FakePort.reading(sec: Int, cps: Double = 10.0, x: Double = 0.0, speed: Float = 10f, fix: Boolean = true) {
        now = T0 + sec * 1000L
        facts.value = facts.value.copy(
            readingWallMs = now, cps = cps, doseRateMicroSvH = cps / 100, smoothedDoseRateMicroSvH = cps / 100,
            fix = if (fix) CarFix(now, LAT, SyntheticDrive.lonAt(x), 4f, null, speed) else null,
        )
    }

    private fun FakePort.drive(from: Int, seconds: Int, speed: Double, cps: (Int) -> Double = { SyntheticDrive.noisyBg(it) }) {
        for (i in from until from + seconds) reading(i, cps(i), x = speed * i, speed = speed.toFloat())
    }

    @Test fun idleReportsWhyStartIsBlocked() = runTest {
        val (port, c) = setup()
        assertThat(c.state.value.phase).isEqualTo(CarPhase.IDLE)
        assertThat(c.state.value.startBlock).isEqualTo(CarStartBlock.NO_DETECTOR)
        assertThat(c.start()).isEqualTo(CarStartResult.Blocked(CarStartBlock.NO_DETECTOR))
        port.engineUp(gps = CarGpsStatus.NO_PERMISSION)
        assertThat(c.state.value.startBlock).isEqualTo(CarStartBlock.NO_GPS_PERMISSION)
        port.engineUp(gps = CarGpsStatus.LOCATION_DISABLED)
        assertThat(c.state.value.startBlock).isEqualTo(CarStartBlock.LOCATION_OFF)
        port.engineUp()
        assertThat(c.state.value.startBlock).isNull()
        assertThat(port.startCalls).isEqualTo(0)
    }

    @Test fun startBeginsADriveAndSpeaksOnce() = runTest {
        val (port, c) = setup()
        port.engineUp()
        assertThat(c.start()).isEqualTo(CarStartResult.Started)
        assertThat(c.state.value.phase).isEqualTo(CarPhase.DRIVING)
        assertThat(c.state.value.startBlock).isNull()
        assertThat(port.startCalls).isEqualTo(1)
        assertThat(port.spoken).containsExactly(CarCue.DriveStarted)
        assertThat(c.start()).isEqualTo(CarStartResult.Started) // already driving: no second recording
        assertThat(port.startCalls).isEqualTo(1)
    }

    @Test fun aRunningWalkRecordingIsNeverSilentlyReplaced() = runTest {
        val (port, c) = setup()
        port.engineUp(recording = true, session = 3)
        assertThat(c.state.value.startBlock).isEqualTo(CarStartBlock.WALK_RECORDING_RUNNING)
        assertThat(c.start()).isEqualTo(CarStartResult.Blocked(CarStartBlock.WALK_RECORDING_RUNNING))
        assertThat(port.stopCalls).isEqualTo(0)
        assertThat(c.start(replaceRunningRecording = true)).isEqualTo(CarStartResult.Started)
        assertThat(port.stopCalls).isEqualTo(1)
        assertThat(port.startCalls).isEqualTo(1)
        assertThat(c.state.value.phase).isEqualTo(CarPhase.DRIVING)
    }

    @Test fun aFailedRecordingStartStaysIdleWithAReason() = runTest {
        val (port, c) = setup()
        port.engineUp()
        port.startResult = Result.failure(IllegalStateException("disk"))
        c.start()
        assertThat(c.state.value.phase).isEqualTo(CarPhase.IDLE)
        assertThat(c.state.value.startBlock).isEqualTo(CarStartBlock.RECORDING_FAILED)
        assertThat(port.spoken).isEmpty()
        port.startResult = Result.success(9)
        assertThat(c.start()).isEqualTo(CarStartResult.Started)
        assertThat(c.state.value.phase).isEqualTo(CarPhase.DRIVING)
    }

    @Test fun drivingTracksDistanceSpeedAndDose() = runTest {
        val (port, c) = setup()
        port.engineUp(); c.start(); port.engineUp(recording = true, session = 7)
        port.drive(0, 60, 14.0)
        val s = c.state.value
        assertThat(s.distanceM).isWithin(5.0).of(14.0 * 59)
        assertThat(s.speedKmh).isIn(listOf(50, 51))
        assertThat(s.doseRateMicroSvH).isNotNull()
        assertThat(s.tooFast).isTrue()
        assertThat(s.durationMs).isEqualTo(59_000)
    }

    @Test fun tooFastIsSpokenOnTheTransitionOnceTheStartConfirmationIsOver() = runTest {
        val (port, c) = setup()
        port.engineUp(); c.start(); port.engineUp(recording = true, session = 7)
        for (i in 0 until 40) {
            val x = if (i < 15) 5.0 * i else 70.0 + 20.0 * (i - 14)
            port.reading(i, x = x, speed = if (i < 15) 5f else 20f)
        }
        assertThat(port.spoken.filter { it == CarCue.TooFast }).hasSize(1)
        assertThat(c.state.value.tooFast).isTrue()
    }

    @Test fun aHotspotSpeaksOnceAndIsStoredWhenItEnds() = runTest {
        val (port, c) = setup()
        port.engineUp(); c.start(); port.engineUp(recording = true, session = 7)
        port.drive(0, 200, 10.0) { i -> if (i in 100..106) 90.0 else SyntheticDrive.noisyBg(i) }
        assertThat(port.spoken.filterIsInstance<CarCue.Hotspot>()).hasSize(1)
        assertThat(port.spoken.filterIsInstance<CarCue.Hotspot>().single().doseRateMicroSvH).isGreaterThan(0.3)
        assertThat(c.state.value.hotspotCount).isEqualTo(1)
        assertThat(c.state.value.lastHotspot).isNotNull()
        assertThat(port.events).hasSize(1)
        assertThat(port.events.single().second).isEqualTo("drive_hotspot")
        assertThat(port.events.single().third).contains("\"lat\":50.")
    }

    @Test fun markSpotSavesALagCorrectedPinAtAnySpeed() = runTest {
        val (port, c) = setup()
        port.engineUp(); c.start(); port.engineUp(recording = true, session = 7)
        port.drive(0, 40, 25.0)
        val r = c.markSpot()
        assertThat(r).isEqualTo(MarkSpotResult.Saved(1))
        val pin = port.pins.single()
        assertThat(SyntheticDrive.xOfLon(pin.lon)).isWithin(1.0).of(25.0 * 39 - 25.0 * 2)
        assertThat(pin.tooFast).isTrue()
        assertThat(c.state.value.revisitCount).isEqualTo(1)
        assertThat(port.spoken.last()).isEqualTo(CarCue.SpotMarked)
    }

    @Test fun markSpotWithoutAPositionSavesNothing() = runTest {
        val (port, c) = setup()
        port.engineUp(); c.start(); port.engineUp(recording = true, session = 7)
        port.reading(5, fix = false)
        assertThat(c.markSpot()).isEqualTo(MarkSpotResult.NoPosition)
        assertThat(port.pins).isEmpty()
        assertThat(port.spoken.last()).isEqualTo(CarCue.SpotNotMarked)
    }

    @Test fun markSpotOutsideADriveAndStorageFailure() = runTest {
        val (port, c) = setup()
        assertThat(c.markSpot()).isEqualTo(MarkSpotResult.NotDriving)
        port.engineUp(); c.start(); port.engineUp(recording = true, session = 7)
        port.drive(0, 10, 10.0)
        port.savePinFails = true
        assertThat(c.markSpot()).isEqualTo(MarkSpotResult.Failed)
        assertThat(c.state.value.revisitCount).isEqualTo(0)
    }

    @Test fun stopEndsTheDriveWithASummaryUntilDismissed() = runTest {
        val (port, c) = setup()
        port.engineUp(); c.start(); port.engineUp(recording = true, session = 7)
        port.drive(0, 100, 12.0)
        c.markSpot()
        port.now += 2_000
        c.stop()
        val s = c.state.value
        assertThat(s.phase).isEqualTo(CarPhase.SUMMARY)
        assertThat(s.summary).isNotNull()
        assertThat(s.summary!!.revisitCount).isEqualTo(1)
        assertThat(s.sessionId).isEqualTo(7L)
        assertThat(s.summary!!.distanceM).isWithin(5.0).of(12.0 * 99)
        assertThat(port.stopCalls).isEqualTo(1)
        assertThat(port.spoken.last()).isEqualTo(CarCue.DriveStopped)
        c.dismissSummary()
        assertThat(c.state.value.phase).isEqualTo(CarPhase.IDLE)
        assertThat(c.state.value.summary).isNull()
    }

    @Test fun theDriveEndsWhenTheEngineStopsRecording() = runTest {
        val (port, c) = setup()
        port.engineUp(); c.start(); port.engineUp(recording = true, session = 7)
        port.drive(0, 30, 12.0)
        port.facts.value = port.facts.value.copy(recordingActive = false)
        assertThat(c.state.value.phase).isEqualTo(CarPhase.SUMMARY)
    }

    @Test fun linkLossIsAFlagNotAnEndAndNeverShowsAStaleValue() = runTest {
        val (port, c) = setup()
        port.engineUp(); c.start(); port.engineUp(recording = true, session = 7)
        port.drive(0, 20, 12.0)
        port.now = T0 + 21_000
        port.facts.value = port.facts.value.copy(linkLost = true, readingStale = true)
        val s = c.state.value
        assertThat(s.phase).isEqualTo(CarPhase.DRIVING)
        assertThat(s.linkLost).isTrue()
        assertThat(s.doseRateMicroSvH).isNull()
        assertThat(port.spoken).contains(CarCue.LinkLost)
        port.now = T0 + 60_000
        port.facts.value = port.facts.value.copy(linkLost = false, readingStale = false)
        assertThat(c.state.value.linkLost).isFalse()
        assertThat(port.spoken.last()).isEqualTo(CarCue.LinkBack)
    }

    @Test fun lostGpsIsAFlagWithACue() = runTest {
        val (port, c) = setup()
        port.engineUp(); c.start(); port.engineUp(recording = true, session = 7)
        port.drive(0, 20, 12.0)
        port.reading(21, fix = false)
        port.facts.value = port.facts.value.copy(gps = CarGpsStatus.WAITING_FOR_FIX)
        assertThat(c.state.value.gpsLost).isTrue()
        assertThat(port.spoken).contains(CarCue.GpsLost)
    }

    @Test fun muteIsTheAppWideMuteAndSilencesCarCues() = runTest {
        val (port, c) = setup()
        port.engineUp(); c.setMuted(true)
        assertThat(port.muteCalls).containsExactly(true)
        assertThat(c.state.value.muted).isTrue()
        c.start(); port.engineUp(recording = true, session = 7)
        assertThat(c.state.value.muted).isTrue()
        assertThat(port.spoken).isEmpty()
        c.setMuted(false)
        assertThat(c.state.value.muted).isFalse()
        port.settings.value = port.settings.value.copy(voiceCues = false)
        port.drive(0, 60, 25.0)
        assertThat(port.spoken).isEmpty()
    }

    @Test fun muteSetElsewhereShowsInTheCarState() = runTest {
        val (port, c) = setup()
        port.engineUp()
        port.facts.value = port.facts.value.copy(muted = true)
        assertThat(c.state.value.muted).isTrue()
        c.setMuted(false)
        assertThat(c.state.value.muted).isFalse()
    }

    @Test fun motionLockFollowsSpeedAndPassengerModeLiftsIt() = runTest {
        val (port, c) = setup()
        port.engineUp(); c.start(); port.engineUp(recording = true, session = 7)
        port.drive(0, 20, 14.0)
        assertThat(c.state.value.locked).isTrue()
        c.setPassenger(true)
        assertThat(c.state.value.locked).isFalse()
        assertThat(c.state.value.passenger).isTrue()
        assertThat(port.settings.value.passenger).isTrue()
        c.setPassenger(false)
        assertThat(c.state.value.locked).isTrue()
        // Stand still for long enough: unlocked.
        for (i in 21..40) port.reading(i, x = 14.0 * 19, speed = 0f)
        assertThat(c.state.value.locked).isFalse()
    }

    @Test fun theEnginesAlarmLevelIsPassedThroughUnfiltered() = runTest {
        val (port, c) = setup()
        port.engineUp(); c.start(); port.engineUp(recording = true, session = 7)
        port.facts.value = port.facts.value.copy(alarmLevel = AlarmLevel.DANGER)
        assertThat(c.state.value.level).isEqualTo(AlarmLevel.DANGER)
    }

    @Test fun anOpenDriveSessionIsResumedAfterARestartAndReplayed() = runTest {
        val port = FakePort()
        port.openSession = 5
        port.storedSamples = SyntheticDrive.leg(0, 200, 10.0) { i -> if (i in 100..106) 90.0 else SyntheticDrive.noisyBg(i) }
        val (_, c) = setup(port)
        assertThat(c.state.value.phase).isEqualTo(CarPhase.IDLE)
        port.engineUp(recording = true, session = 5)
        assertThat(c.state.value.phase).isEqualTo(CarPhase.DRIVING)
        assertThat(c.state.value.revisitCount).isEqualTo(2)
        assertThat(c.state.value.distanceM).isWithin(5.0).of(10.0 * 199)
        assertThat(c.state.value.hotspotCount).isEqualTo(1)
    }

    @Test fun noResumeWhenTheEngineDoesNotRecordTheSession() = runTest {
        val port = FakePort()
        port.openSession = 5
        val (_, c) = setup(port)
        port.engineUp(recording = true, session = 99)
        assertThat(c.state.value.phase).isEqualTo(CarPhase.IDLE)
    }
}
