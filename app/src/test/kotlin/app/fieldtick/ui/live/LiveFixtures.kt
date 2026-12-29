package app.fieldtick.ui.live

import app.fieldtick.alarms.AlarmKind
import app.fieldtick.engine.AlarmInfo
import app.fieldtick.engine.AlarmItem
import app.fieldtick.engine.AudioInfo
import app.fieldtick.engine.BackgroundInfo
import app.fieldtick.engine.DeviceInfo
import app.fieldtick.engine.FindsInfo
import app.fieldtick.engine.GpsInfo
import app.fieldtick.engine.GpsStatus
import app.fieldtick.engine.HistoryPoint
import app.fieldtick.engine.LinkInfo
import app.fieldtick.engine.LiveReading
import app.fieldtick.engine.RecordingInfo
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.engine.WatchInfo
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.GeoFix
import app.fieldtick.model.LinkState
import app.fieldtick.model.SoundMode
import app.fieldtick.model.Trend
import app.fieldtick.session.Target
import app.fieldtick.signal.BackgroundSource
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Deterministic, simulator-like survey states (RC-110: ≈ 18 cps background ≈ 0.12 µSv/h). */
object LiveFixtures {
    const val NOW = 1_766_500_000_000L
    const val NOW_ELAPSED = 10_000_000L
    const val CPS_PER_USVH = 150.0

    fun reading(cps: Double, wallMs: Long = NOW - 400, now: Long = NOW, ratio: Double? = cps / 18.0, sigma: Double? = (cps - 18.0) / sqrt(18.0 / 2)) = LiveReading(
        elapsedMs = NOW_ELAPSED - (now - wallMs),
        wallMs = wallMs,
        cps = cps,
        cpsErrPct = 100.0 / sqrt(cps * 4),
        cpsSigma = sqrt(cps / 4),
        doseRateMicroSvH = cps / CPS_PER_USVH,
        smoothedCps = cps,
        smoothedDoseRateMicroSvH = cps / CPS_PER_USVH,
        ratio = ratio,
        smoothedRatio = ratio,
        sigma = sigma,
        trend = Trend.RISING,
        intensity = ((cps - 18.0) / 80.0).toFloat().coerceIn(0f, 1f),
        hotspotActive = (sigma ?: 0.0) >= 4,
        hotspotPeak = null,
        doseRateErrPct = 100.0 / sqrt(cps * 4) * 2,
        smoothedCpsErrPct = 100.0 / sqrt(cps * 4),
        smoothedDoseRateErrPct = 100.0 / sqrt(cps * 4) * 2,
    )

    fun history(seconds: Int = 600, peakCps: Double = 60.0, now: Long = NOW): List<HistoryPoint> = (0 until seconds).map { i ->
        val fromEnd = (seconds - 1 - i).toDouble()
        val bump = 14.0 * exp(-((fromEnd - 240) * (fromEnd - 240)) / 648.0) + peakCps * exp(-((fromEnd - 40) * (fromEnd - 40)) / 392.0)
        val cps = 18.0 + bump + 2.0 * sin(i * 1.7) + sin(i * 0.37)
        HistoryPoint(
            elapsedMs = NOW_ELAPSED - (fromEnd * 1000).toLong(),
            wallMs = now - (fromEnd * 1000).toLong(),
            cps = cps, cpsSigma = sqrt(cps / 4), maxCps = cps * 1.1,
            doseRateMicroSvH = cps / CPS_PER_USVH, ratio = cps / 18.0, sigma = null, alarm = AlarmLevel.NONE,
        )
    }

    val fix = fix()
    fun fix(now: Long = NOW) = GeoFix(now - 500, NOW_ELAPSED - 500, 50.2106, 12.8669, 4f)

    /** A running simulator survey over an interesting spot (NOTICE: 3.4 × background). */
    fun simulatorSurvey(cps: Double = 62.0, now: Long = NOW, readingWallMs: Long = now - 400) = SurveyState(
        phase = SurveyPhase.RUNNING,
        target = Target.Simulator,
        link = LinkInfo(state = LinkState.CONNECTED, dataAgeMs = 400),
        device = DeviceInfo(
            serial = "RC-110-000042", model = "RC-110", firmware = "4.15", firmwareBuild = "1",
            cpsPerMicroSvH = 77.0, batteryPct = 82, charging = false, temperatureC = 14.5, deviceDoseMicroSv = 3.2,
        ),
        reading = reading(cps, readingWallMs, now),
        background = BackgroundInfo(BackgroundSource.CAPTURED, cps = 18.0, doseRateMicroSvH = 0.12, capturedAtWallMs = now - 3_600_000),
        alarms = AlarmInfo(
            AlarmLevel.NOTICE,
            listOf(AlarmItem(AlarmKind.RELATIVE, AlarmLevel.NOTICE, "Relative 3.4 × background", acknowledged = false, sinceElapsedMs = NOW_ELAPSED - 12_000)),
        ),
        sessionDoseMicroSv = 0.42,
        recording = RecordingInfo(active = true, sessionId = 7, startedAtWallMs = now - 47 * 60_000, samples = 2800, distanceM = 2350.0),
        finds = FindsInfo(count = 3),
        audio = AudioInfo(mode = SoundMode.MIXED, running = true, outputRoute = "BLUETOOTH", headsetConnected = true, ttsReady = true),
        watch = WatchInfo(nodes = listOf("watch"), reachable = true),
        gps = GpsInfo(GpsStatus.OK, accuracyM = 4f, lastFix = fix(now)),
        history = history(now = now),
    )

    val settings = AppSettings()

    /** Plain-English strings without resources. */
    object Strings : LiveStrings {
        override fun alarmTitle(kind: AlarmKind, level: AlarmLevel) = "$kind/$level"
        override fun alarmDetail(item: AlarmItem, state: SurveyState, settings: AppSettings): String? = null
        override fun rockRank(rank: Int, total: Int) = "#$rank of $total"
    }
}
