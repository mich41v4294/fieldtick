package app.fieldtick.car

import app.fieldtick.engine.AlarmInfo
import app.fieldtick.engine.GpsInfo
import app.fieldtick.engine.GpsStatus
import app.fieldtick.engine.LinkInfo
import app.fieldtick.engine.LiveReading
import app.fieldtick.engine.RecordingInfo
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.GeoFix
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import app.fieldtick.prefs.UiPrefs
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CarFactsTest {
    private fun reading(wall: Long = 1_000_000, elapsed: Long = 50_000) = LiveReading(
        elapsedMs = elapsed, wallMs = wall, cps = 12.0, cpsErrPct = 5.0, cpsSigma = 1.0, doseRateMicroSvH = 0.15,
        smoothedCps = 11.0, smoothedDoseRateMicroSvH = 0.14, ratio = null, smoothedRatio = null, sigma = null,
        trend = Trend.STEADY, intensity = 0f, hotspotActive = false, hotspotPeak = null,
    )

    private val running = SurveyState(
        phase = SurveyPhase.RUNNING,
        link = LinkInfo(state = LinkState.CONNECTED),
        reading = reading(),
        alarms = AlarmInfo(level = AlarmLevel.WARNING),
        recording = RecordingInfo(active = true, sessionId = 5),
        gps = GpsInfo(
            status = GpsStatus.OK,
            // Fix taken 2 s before the reading on the engine's elapsed clock.
            lastFix = GeoFix(wallMs = 5, elapsedMs = 48_000, lat = 50.1, lon = 14.2, accuracyM = 4f, altitudeM = 300.0, speedMps = 13f),
        ),
    )

    @Test fun aRunningSurveyMapsToFacts() {
        val f = running.toCarFacts()
        assertThat(f.engineRunning).isTrue()
        assertThat(f.linkLost).isFalse()
        assertThat(f.readingWallMs).isEqualTo(1_000_000)
        assertThat(f.cps).isEqualTo(12.0)
        assertThat(f.doseRateMicroSvH).isEqualTo(0.15)
        assertThat(f.smoothedDoseRateMicroSvH).isEqualTo(0.14)
        assertThat(f.alarmLevel).isEqualTo(AlarmLevel.WARNING)
        assertThat(f.recordingActive).isTrue()
        assertThat(f.recordingSessionId).isEqualTo(5)
        assertThat(f.gps).isEqualTo(CarGpsStatus.OK)
    }

    @Test fun theFixTimeIsOnTheReadingsClock() {
        val fix = running.toCarFacts().fix!!
        assertThat(fix.wallMs).isEqualTo(1_000_000 - 2_000)
        assertThat(fix.speedMps).isEqualTo(13f)
        assertThat(fix.lat).isEqualTo(50.1)
    }

    @Test fun aFinishedRecordingHasNoActiveSessionId() {
        val f = running.copy(recording = RecordingInfo(active = false, sessionId = 5)).toCarFacts()
        assertThat(f.recordingActive).isFalse()
        assertThat(f.recordingSessionId).isNull()
    }

    @Test fun anInterruptedLinkIsLostWhileTheSurveyRuns() {
        assertThat(running.copy(link = LinkInfo(state = LinkState.RECONNECTING)).toCarFacts().linkLost).isTrue()
        assertThat(SurveyState().toCarFacts().linkLost).isFalse() // nothing running: not a "lost" link
        assertThat(SurveyState().toCarFacts().engineRunning).isFalse()
    }

    @Test fun gpsStatesMap() {
        val m = mapOf(
            GpsStatus.OFF to CarGpsStatus.OFF, GpsStatus.NO_PERMISSION to CarGpsStatus.NO_PERMISSION,
            GpsStatus.LOCATION_DISABLED to CarGpsStatus.LOCATION_DISABLED, GpsStatus.WAITING_FOR_FIX to CarGpsStatus.WAITING_FOR_FIX,
        )
        for ((from, to) in m) assertThat(running.copy(gps = GpsInfo(status = from)).toCarFacts().gps).isEqualTo(to)
    }

    @Test fun theDetectorsOwnFixIsUsedWhenItIsTheSourceOfPositions() {
        val detector = GeoFix(wallMs = 1, elapsedMs = 49_000, lat = 1.0, lon = 2.0, accuracyM = 6f)
        val f = running.copy(gps = running.gps.copy(fromDetector = true, detectorFix = detector)).toCarFacts()
        assertThat(f.fix!!.lat).isEqualTo(1.0)
    }

    @Test fun theAppWideMuteIsAFact() {
        assertThat(running.toCarFacts().muted).isFalse()
        assertThat(running.copy(audio = running.audio.copy(muted = true)).toCarFacts().muted).isTrue()
    }

    @Test fun prefsRoundTripThroughCarSettings() {
        val s = CarSettings(binDistanceM = 50, tooFastKmh = 60, voiceCues = false, suggestEnter = false, passenger = true)
        assertThat(UiPrefs().withCarSettings(s).toCarSettings()).isEqualTo(s)
        assertThat(UiPrefs().toCarSettings()).isEqualTo(CarSettings())
    }

    @Test fun suggestionMemoryRoundTrips() {
        val m = SuggestionMemory(never = true, dismissedAtMs = listOf(10L, 20L))
        assertThat(UiPrefs().withCarSuggestionMemory(m).carSuggestionMemory()).isEqualTo(m)
        assertThat(UiPrefs().carSuggestionMemory()).isEqualTo(SuggestionMemory())
    }
}
