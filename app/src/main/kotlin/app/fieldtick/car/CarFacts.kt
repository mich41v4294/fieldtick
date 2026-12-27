package app.fieldtick.car

import app.fieldtick.engine.GpsStatus
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.LinkState
import app.fieldtick.prefs.UiPrefs

/** The engine's state reduced to what the car core needs (docs/design/CAR_MODE.md). */
fun SurveyState.toCarFacts(): CarEngineFacts {
    val r = reading
    val fix = (if (gps.fromDetector) gps.detectorFix else gps.lastFix) ?: gps.lastFix
    return CarEngineFacts(
        engineRunning = isRunning,
        linkLost = isRunning && link.state != LinkState.CONNECTED,
        readingWallMs = r?.wallMs,
        cps = r?.cps ?: 0.0,
        doseRateMicroSvH = r?.doseRateMicroSvH ?: 0.0,
        smoothedDoseRateMicroSvH = r?.smoothedDoseRateMicroSvH ?: 0.0,
        readingStale = link.readingStale,
        alarmLevel = alarms.level,
        // The fix time on the reading's clock (elapsed offset), so the car core's freshness test never depends on GPS time vs phone time.
        fix = fix?.let { CarFix(if (r != null) r.wallMs - (r.elapsedMs - it.elapsedMs) else it.wallMs, it.lat, it.lon, it.accuracyM, it.altitudeM, it.speedMps) },
        gps = when (gps.status) {
            GpsStatus.OK -> CarGpsStatus.OK
            GpsStatus.WAITING_FOR_FIX -> CarGpsStatus.WAITING_FOR_FIX
            GpsStatus.NO_PERMISSION -> CarGpsStatus.NO_PERMISSION
            GpsStatus.LOCATION_DISABLED -> CarGpsStatus.LOCATION_DISABLED
            GpsStatus.OFF -> CarGpsStatus.OFF
        },
        recordingActive = recording.active,
        recordingSessionId = recording.activeSessionId,
    )
}

fun UiPrefs.toCarSettings() = CarSettings(
    binDistanceM = carBinDistanceM,
    tooFastKmh = carTooFastKmh,
    voiceCues = carVoiceCues,
    suggestEnter = carSuggestEnter,
    passenger = carPassenger,
    muted = carMuted,
)

fun UiPrefs.withCarSettings(s: CarSettings) = copy(
    carBinDistanceM = s.binDistanceM,
    carTooFastKmh = s.tooFastKmh,
    carVoiceCues = s.voiceCues,
    carSuggestEnter = s.suggestEnter,
    carPassenger = s.passenger,
    carMuted = s.muted,
)

fun UiPrefs.carSuggestionMemory() = SuggestionMemory(
    never = carSuggestNever,
    dismissedAtMs = carSuggestDismissals.split(',').mapNotNull { it.trim().toLongOrNull() },
)

fun UiPrefs.withCarSuggestionMemory(m: SuggestionMemory) = copy(
    carSuggestNever = m.never,
    carSuggestDismissals = m.dismissedAtMs.joinToString(","),
)
