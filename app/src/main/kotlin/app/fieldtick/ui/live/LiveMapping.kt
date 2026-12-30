package app.fieldtick.ui.live

import app.fieldtick.alarms.AlarmKind
import app.fieldtick.engine.AlarmItem
import app.fieldtick.engine.GpsStatus as EngineGps
import app.fieldtick.engine.HistoryPoint as EngineHistoryPoint
import app.fieldtick.engine.RockInfo
import app.fieldtick.engine.SurveyState
import app.fieldtick.live.LiveFormat
import app.fieldtick.live.AlarmUi
import app.fieldtick.live.AlarmsUiState
import app.fieldtick.live.AudioRoute
import app.fieldtick.live.AudioUiState
import app.fieldtick.live.BackgroundPhase
import app.fieldtick.live.BackgroundUiState
import app.fieldtick.live.ChartRange
import app.fieldtick.live.ChartUiState
import app.fieldtick.live.DetectorUiState
import app.fieldtick.live.FindDetectorUiState
import app.fieldtick.live.GpsStatus
import app.fieldtick.live.GpsUiState
import app.fieldtick.live.HistoryPoint
import app.fieldtick.live.LinkUiState
import app.fieldtick.live.LiveUiState
import app.fieldtick.live.LiveVisuals
import app.fieldtick.live.PeakEstimateUi
import app.fieldtick.live.PeakSideUi
import app.fieldtick.live.PeakUiState
import app.fieldtick.live.PeakUnavailableUi
import app.fieldtick.live.PinpointTrendUi
import app.fieldtick.live.PinpointUi
import app.fieldtick.live.ReadingUiState
import app.fieldtick.live.RecordingUiState
import app.fieldtick.live.RockPhase
import app.fieldtick.live.RockUiState
import app.fieldtick.live.Threshold
import app.fieldtick.live.WatchLinkUi
import app.fieldtick.location.Geo
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.GeoFix
import app.fieldtick.model.LinkState
import app.fieldtick.model.ValueDisplay
import app.fieldtick.session.Target
import app.fieldtick.session.isSimulated
import app.fieldtick.signal.RockPhase as SignalRockPhase

/** Localised texts the Live mapping needs (resources in the app; a fake in tests). */
interface LiveStrings {
    /** Short alarm headline for [kind] at [level]. */
    fun alarmTitle(kind: AlarmKind, level: AlarmLevel): String

    /** Optional detail line for an alarm, from the current state (current value, seconds without data …). */
    fun alarmDetail(item: AlarmItem, state: SurveyState, settings: AppSettings): String?

    fun rockRank(rank: Int, total: Int): String

    /** Device label while the built-in simulator is the target. */
    fun simulatorName(): String = "RC-110 (simulator)"
}

/** Inputs of the Live screen besides [SurveyState] that the ViewModel keeps. */
data class LiveExtras(
    val nowWallMs: Long,
    /** Monotonic now (SurveyState timestamps are elapsed-realtime based). */
    val nowElapsedMs: Long,
    val settings: AppSettings = AppSettings(),
    val chartRange: ChartRange = ChartRange.MIN_5,
    val chartLog: Boolean = false,
    val reduceMotion: Boolean = false,
    /** Phone position when the detector last delivered data (find-my-detector). */
    val lastGoodFix: GeoFix? = null,
    /** The user closed the rock result sheet for this measurement (keyed by its start time). */
    val dismissedRockStartWallMs: Long? = null,
    /** "2nd of 14" once the saved rock is ranked. */
    val rockRank: Pair<Int, Int>? = null,
    /** Alarm notifications are blocked (permission, app switch or channel). */
    val alarmNotificationsBlocked: Boolean = false,
    /** The user kept the unsteady background captured at this wall time ("Keep" on the prompt). */
    val dismissedUnsteadyBackgroundWallMs: Long? = null,
    /** Finds stored for the running recording (database); overrides the engine's in-memory counter when known. */
    val sessionFindsCount: Int? = null,
    /** The phone's compass heading while a peak estimate is shown (null = none; the direction of travel is used). */
    val compassHeadingDeg: Float? = null,
)

/**
 * Pure mapping SurveyState → [LiveUiState]. The safety-relevant part: the reading carries its own
 * receive time ([LiveUiState.reading]`.wallMs`) and [LiveUiState.nowWallMs] ticks independently, so a
 * frozen engine is shown as NO DATA after [LiveUiState.staleAfterMs] (≤ 5 s) even if nothing emits.
 */
object LiveMapping {
    /** Never show a reading as live for longer than this, whatever the no-data warning is set to. */
    const val MAX_STALE_MS = LiveVisuals.DEFAULT_STALE_MS

    fun map(s: SurveyState, x: LiveExtras, strings: LiveStrings, historyCache: HistoryCache? = null): LiveUiState {
        val settings = x.settings
        val running = s.isRunning
        val reading = s.reading?.takeIf { running }
        val linkState = when {
            !running -> LinkState.DISCONNECTED
            else -> s.link.state
        }
        val raw = settings.display.valueDisplay == ValueDisplay.DETECTOR
        val readingUi = reading?.let { r ->
            ReadingUiState(
                // Age from the monotonic clock: a wall-clock jump (network/GPS time fix) must not make a frozen
                // reading look fresh. Expressed on the wall timeline the screen measures against.
                wallMs = x.nowWallMs - (x.nowElapsedMs - r.elapsedMs).coerceAtLeast(0),
                // A value and its ± always come from the same source and the same metric: the cps hero gets the
                // count-rate error, the dose hero the dose-rate error (they differ for a RadiaCode: 4 % vs 15 %).
                cps = if (raw) r.cps else r.smoothedCps.finiteOr(r.cps),
                cpsErrPct = if (raw) r.cpsErrPct else r.smoothedCpsErrPct,
                doseRateMicroSvH = if (raw) r.doseRateMicroSvH else r.smoothedDoseRateMicroSvH.finiteOr(r.doseRateMicroSvH),
                doseRateErrPct = if (raw) r.doseRateErrPct else r.smoothedDoseRateErrPct,
                ratio = (if (raw) r.ratio else r.smoothedRatio ?: r.ratio)?.takeIf { it.isFinite() },
                sigma = r.sigma?.takeIf { it.isFinite() },
                trend = r.trend,
                intensity = r.intensity.takeIf { it.isFinite() }?.coerceIn(0f, 1f),
                hotspot = r.hotspotActive,
                doseRateEstimated = s.device?.doseRateDerived == true,
            )
        }
        val staleAfter = settings.alarm.noDataWarnMs.coerceIn(1_000L, MAX_STALE_MS)
        val dataStale = readingUi == null || x.nowWallMs - readingUi.wallMs > staleAfter
        // The engine keeps the session's target, device and chart history after a survey stops (the Detector
        // and Settings screens still read them to offer the released detector), but a stopped survey must not
        // leak into the Live screen: without a running survey it shows the standard disconnected look — no
        // simulator badge, no device label, no chart from the dead session — exactly like a fresh start.
        val chartHistory = if (running) historyCache?.map(s.history) ?: s.history.map(::historyPoint) else emptyList()
        return LiveUiState(
            nowWallMs = x.nowWallMs,
            link = LinkUiState(
                state = linkState,
                deviceName = if (running) deviceName(s, strings) else null,
                deviceShortName = if (running) s.device?.takeIf { it.serial.isNotBlank() }?.let { LiveFormat.shortDeviceName(it.model, it.serial) } else null,
                simulator = running && s.target?.isSimulated == true,
                reconnectAttempt = if (linkState == LinkState.RECONNECTING) s.link.attempt.coerceAtLeast(1) else 0,
                nextRetryInS = null,
                lastDataWallMs = readingUi?.wallMs,
                transport = s.link.transport.takeIf { running },
            ),
            reading = readingUi,
            level = if (running) s.alarms.level else AlarmLevel.NONE,
            alarms = if (running) alarms(s, x, strings) else AlarmsUiState(),
            background = if (running) background(s, x) else BackgroundUiState(),
            detector = if (running) {
                DetectorUiState(
                    batteryPct = s.device?.batteryPct,
                    charging = s.device?.charging == true,
                    temperatureC = s.device?.temperatureC,
                    batteryLow = s.device?.batteryPct?.let { it <= settings.alarm.detectorBatteryWarnPct } == true,
                )
            } else {
                DetectorUiState()
            },
            sessionDoseMicroSv = s.sessionDoseMicroSv.takeIf { running && it.isFinite() },
            surveying = running,
            recording = RecordingUiState(
                active = s.recording.active,
                durationMs = s.recording.startedAtWallMs?.let { (x.nowWallMs - it).coerceAtLeast(0) } ?: 0,
                distanceM = s.recording.distanceM,
                findsCount = x.sessionFindsCount ?: s.finds.count,
            ),
            rock = rock(s.rock, x, strings),
            audio = AudioUiState(
                muted = s.audio.muted,
                soundMode = s.audio.mode,
                route = route(s.audio.outputRoute),
                routeName = null,
                announcing = false,
                profiles = app.fieldtick.model.SoundProfiles.picker(settings.audio),
                profileId = app.fieldtick.model.SoundProfiles.resolve(settings.audio).id,
            ),
            gps = if (s.gps.fromDetector && running) {
                GpsUiState(GpsStatus.FIX, s.gps.detectorFix?.accuracyM, fromDetector = true)
            } else {
                GpsUiState(
                    status = when (s.gps.status) {
                        EngineGps.OK -> GpsStatus.FIX
                        EngineGps.WAITING_FOR_FIX -> GpsStatus.SEARCHING
                        else -> GpsStatus.OFF
                    },
                    accuracyM = s.gps.accuracyM,
                )
            },
            watch = when {
                s.watch.reachable -> WatchLinkUi.CONNECTED
                // An expected watch that stopped receiving (it may have dropped off the node list) is a problem.
                s.health.watch != null -> WatchLinkUi.PROBLEM
                // Nothing paired and none expected: the send "error" is just "no nodes" — neutral, not red.
                s.watch.nodes.isEmpty() -> WatchLinkUi.NONE
                s.watch.lastError != null || running -> WatchLinkUi.PROBLEM
                else -> WatchLinkUi.NOT_CONNECTED
            },
            findDetector = findDetector(s, x, linkState, dataStale, readingUi?.wallMs),
            chart = ChartUiState(
                history = chartHistory,
                range = x.chartRange,
                logScale = x.chartLog,
                doseRateThresholds = listOf(
                    Threshold(settings.alarm.doseRateNotice, AlarmLevel.NOTICE),
                    Threshold(settings.alarm.doseRateWarning, AlarmLevel.WARNING),
                    Threshold(settings.alarm.doseRateDanger, AlarmLevel.DANGER),
                ),
                ratioThresholds = if (settings.alarm.relativeEnabled) {
                    listOf(
                        Threshold(settings.alarm.relativeInteresting, AlarmLevel.NOTICE),
                        Threshold(settings.alarm.relativeHot, AlarmLevel.WARNING),
                    )
                } else {
                    emptyList()
                },
            ),
            display = settings.display,
            reduceMotion = x.reduceMotion,
            staleAfterMs = staleAfter,
            alarmNotificationsBlocked = x.alarmNotificationsBlocked,
            peak = if (running) peak(s, x) else PeakUiState(enabled = settings.alarm.peakLocatorAvailable && settings.alarm.peakLocatorEnabled, available = settings.alarm.peakLocatorAvailable),
        )
    }

    /** Peak locator state for the Live screen: the estimate seen from where the user stands now. */
    internal fun peak(s: SurveyState, x: LiveExtras): PeakUiState {
        val p = s.peak
        if (!p.enabled) return PeakUiState(enabled = false, available = p.available)
        val fix = s.gps.lastFix
        val e = p.estimate
        val estimate = if (e != null && fix != null) {
            val moving = (fix.speedMps ?: 0f) >= MOVING_MPS && fix.bearingDeg != null
            val heading = x.compassHeadingDeg?.toDouble() ?: fix.bearingDeg?.toDouble().takeIf { moving } ?: p.travelHeadingDeg
            val g = app.fieldtick.signal.peak.PeakGuidance.from(e, fix.lat, fix.lon, heading)
            PeakEstimateUi(
                distanceM = g.distanceM,
                side = when (g.side) {
                    app.fieldtick.signal.peak.PeakSide.AHEAD -> PeakSideUi.AHEAD
                    app.fieldtick.signal.peak.PeakSide.RIGHT -> PeakSideUi.RIGHT
                    app.fieldtick.signal.peak.PeakSide.BEHIND -> PeakSideUi.BEHIND
                    app.fieldtick.signal.peak.PeakSide.LEFT -> PeakSideUi.LEFT
                    null -> null
                },
                radiusM = e.radiusM, inside = g.inside, ageMs = (x.nowWallMs - p.estimatedAtWallMs).coerceAtLeast(0),
            )
        } else null
        val pin = if (p.pinpointActive) {
            val st = p.pinpoint
            val sens = s.device?.cpsPerMicroSvH?.takeIf { it > 0 }
            PinpointUi(
                percent = st?.percent ?: 0, holdPercent = st?.holdPercent ?: 0, barFill = st?.barFill ?: 0f,
                trend = when (st?.trend) {
                    app.fieldtick.signal.peak.PinpointTrend.HOTTER -> PinpointTrendUi.HOTTER
                    app.fieldtick.signal.peak.PinpointTrend.COLDER -> PinpointTrendUi.COLDER
                    else -> PinpointTrendUi.STEADY
                },
                atPeak = st?.atPeak == true,
                holdCps = st?.holdCps ?: 0.0,
                holdDoseRateMicroSvH = st?.let { h -> sens?.let { h.holdCps / it } },
                audio = p.pinpointAudio, waiting = st == null,
            )
        } else null
        return PeakUiState(
            enabled = true, estimate = estimate, pinpoint = pin,
            unavailable = p.unavailable?.let { u -> PeakUnavailableUi.valueOf(u.name) },
        )
    }

    private const val MOVING_MPS = 0.8f


    private fun deviceName(s: SurveyState, strings: LiveStrings): String? {
        val d = s.device
        return when {
            d != null && d.serial.isNotBlank() -> if (d.serial.startsWith(d.model)) d.serial else "${d.model} · ${d.serial}"
            s.target is Target.Ble -> (s.target as Target.Ble).name
            s.target is Target.Usb -> (s.target as Target.Usb).name
            s.target is Target.Spp -> (s.target as Target.Spp).name
            s.target is Target.Lan -> (s.target as Target.Lan).name
            s.target is Target.Audio -> (s.target as Target.Audio).label.ifBlank { (s.target as Target.Audio).inputName }
            s.target?.isSimulated == true -> strings.simulatorName()
            else -> null
        }
    }

    private fun alarms(s: SurveyState, x: LiveExtras, strings: LiveStrings): AlarmsUiState {
        // The engine holds a level for a short clear delay after the value dropped; "above background" must not
        // be claimed while the reading is already at or below the background.
        val ratio = s.reading?.let { it.smoothedRatio ?: it.ratio }?.takeIf { it.isFinite() }
        val active = s.alarms.active.filter {
            it.level != AlarmLevel.NONE && !(it.kind == AlarmKind.RELATIVE && ratio != null && ratio < 1.0)
        }
        return AlarmsUiState(
            active = active.map { a ->
                AlarmUi(
                    // Stable per kind: the banner animates level changes of the same alarm instead of re-entering.
                    id = a.kind.name,
                    level = a.level,
                    title = strings.alarmTitle(a.kind, a.level),
                    detail = strings.alarmDetail(a, s, x.settings),
                    sinceWallMs = (x.nowWallMs - (x.nowElapsedMs - a.sinceElapsedMs)).takeIf { a.sinceElapsedMs > 0 },
                )
            },
            acknowledged = active.isNotEmpty() && active.all { it.acknowledged },
        )
    }

    private fun background(s: SurveyState, x: LiveExtras): BackgroundUiState {
        val b = s.background
        return when {
            b.captureProgress != null -> BackgroundUiState(
                phase = BackgroundPhase.CAPTURING,
                cps = b.captureMeanCps,
                doseRateMicroSvH = null,
                progress = b.captureProgress.coerceIn(0f, 1f),
            )
            b.known -> BackgroundUiState(
                phase = BackgroundPhase.SET,
                cps = b.cps,
                doseRateMicroSvH = b.doseRateMicroSvH,
                capturedWallMs = b.capturedAtWallMs,
                unsteady = b.unsteady && b.capturedAtWallMs != x.dismissedUnsteadyBackgroundWallMs,
            )
            else -> BackgroundUiState()
        }
    }

    private fun rock(r: RockInfo, x: LiveExtras, strings: LiveStrings): RockUiState? {
        // A standard (protocol) measurement is shown by the wizard, not by the quick-measurement sheet.
        if (r.protocol != null) return null
        val result = r.result
        if (r.running) {
            return RockUiState(
                phase = RockPhase.MEASURING,
                elapsedMs = result?.durationMs ?: r.elapsedMs,
                progress = r.progress.coerceIn(0f, 1f),
                netCps = result?.netCps.finiteOr(0.0),
                netCpsSigma = result?.netCpsSigma.finiteOr(0.0),
                ratio = result?.ratio?.takeIf { it.isFinite() },
                doseRateMicroSvH = result?.grossMicroSvH?.takeIf { it.isFinite() },
            )
        }
        // Finished (the engine saves the rock and its find as soon as it settles or is stopped).
        if (result == null || r.phase != SignalRockPhase.SETTLED) return null
        if (x.dismissedRockStartWallMs == result.startedAtWallMs) return null
        return RockUiState(
            phase = RockPhase.RESULT,
            elapsedMs = result.durationMs,
            progress = 1f,
            netCps = result.netCps.finiteOr(0.0),
            netCpsSigma = result.netCpsSigma.finiteOr(0.0),
            ratio = result.ratio?.takeIf { it.isFinite() },
            doseRateMicroSvH = result.grossMicroSvH.takeIf { it.isFinite() },
            rankText = x.rockRank?.let { (rank, total) -> strings.rockRank(rank, total) },
        )
    }

    private fun findDetector(s: SurveyState, x: LiveExtras, link: LinkState, dataStale: Boolean, lastDataWallMs: Long?): FindDetectorUiState? {
        if (!s.isRunning || s.target == null) return null
        val troubled = link == LinkState.RECONNECTING || link == LinkState.NO_DATA || link == LinkState.CONNECTING || dataStale
        // Only after data has flowed once (a detector that never connected is not "lost").
        if (!troubled || lastDataWallMs == null) return null
        val last = x.lastGoodFix
        val here = s.gps.lastFix
        return FindDetectorUiState(
            lastDataWallMs = lastDataWallMs,
            lastLat = last?.lat,
            lastLon = last?.lon,
            lastAccuracyM = last?.accuracyM,
            distanceM = if (last != null && here != null) Geo.distanceM(last, here) else null,
            locatorAvailable = link == LinkState.CONNECTED || link == LinkState.NO_DATA,
        )
    }

    private fun route(name: String): AudioRoute = when (name) {
        "BLUETOOTH", "BLE_AUDIO", "HEARING_AID" -> AudioRoute.BLUETOOTH
        "WIRED", "USB" -> AudioRoute.WIRED
        "SPEAKER" -> AudioRoute.PHONE_SPEAKER
        else -> AudioRoute.NONE
    }

    fun historyPoint(p: EngineHistoryPoint): HistoryPoint {
        val rel = if (p.cps > 0 && p.cpsSigma.isFinite()) p.cpsSigma / p.cps * 100.0 else 0.0
        return HistoryPoint(p.wallMs, p.cps, rel, p.doseRateMicroSvH, rel)
    }

    private fun Double?.finiteOr(fallback: Double): Double = this?.takeIf { it.isFinite() } ?: fallback
}

/**
 * Reuses the mapped chart history while the engine's list is unchanged (the 1 Hz clock tick and
 * unrelated state changes would otherwise re-map up to 1800 points each time).
 */
class HistoryCache {
    private var source: List<EngineHistoryPoint>? = null
    private var mapped: List<HistoryPoint> = emptyList()

    @Synchronized
    fun map(history: List<EngineHistoryPoint>): List<HistoryPoint> {
        if (history !== source) {
            mapped = history.map(LiveMapping::historyPoint)
            source = history
        }
        return mapped
    }
}
