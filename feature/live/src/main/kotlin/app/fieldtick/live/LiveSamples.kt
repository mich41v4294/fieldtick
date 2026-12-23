package app.fieldtick.live

import android.content.res.Resources
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Deterministic sample states for previews and screenshot tests. RC-110 numbers: background
 * ≈ 18 cps ≈ 0.12 µSv/h (≈ 77 cps per µSv/h at Cs-137 – the dose figure uses ~150 cps/µSv/h at
 * natural-background energies, close to what the device reports).
 *
 * States that carry texts (alarm banners, rock rank, simulator name) take [Resources], so the fixtures
 * are localised like the real screen (`strings_samples.xml` mirrors what the app shows for those alarms).
 */
object LiveSamples {
    const val NOW = 1_766_500_000_000L // fixed wall clock for screenshots
    private const val CPS_PER_USVH = 150.0
    private const val BG_CPS = 18.0

    private val ladder = listOf(
        Threshold(1.0, AlarmLevel.NOTICE),
        Threshold(10.0, AlarmLevel.WARNING),
        Threshold(100.0, AlarmLevel.DANGER),
    )
    private val ratioLadder = listOf(Threshold(3.0, AlarmLevel.NOTICE), Threshold(10.0, AlarmLevel.WARNING))

    /** Synthetic walk: background with sweeps over a small anomaly and a hot spot near the end. */
    fun history(
        seconds: Int = 600,
        hz: Double = 1.0,
        peakCps: Double = 60.0,
        peakAtFromEnd: Int = 40,
        gapFromEnd: IntRange? = null,
        seed: Int = 7,
    ): List<HistoryPoint> {
        val rnd = Random(seed)
        val n = (seconds * hz).toInt()
        val out = ArrayList<HistoryPoint>(n)
        for (i in 0 until n) {
            val t = NOW - ((n - 1 - i) / hz * 1000).toLong()
            val sFromEnd = (n - 1 - i) / hz
            if (gapFromEnd != null && sFromEnd.toInt() in gapFromEnd) continue
            // Small anomaly 4 min ago, main one near the end.
            val bump = 14.0 * gauss(sFromEnd, 240.0, 18.0) + peakCps * gauss(sFromEnd, peakAtFromEnd.toDouble(), 14.0)
            val mean = BG_CPS + bump
            // Device-filtered cps: Gaussian approx of Poisson with ~4 s effective integration.
            val cps = (mean + rnd.nextGaussian() * sqrt(mean / 4.0)).coerceAtLeast(0.5)
            val errPct = 100.0 / sqrt(cps * 4.0)
            out.add(HistoryPoint(t, cps, errPct, cps / CPS_PER_USVH, errPct * 1.1))
        }
        return out
    }

    private fun gauss(x: Double, mu: Double, sigma: Double) = exp(-((x - mu) * (x - mu)) / (2 * sigma * sigma))
    private fun Random.nextGaussian(): Double {
        // Box–Muller, deterministic.
        val u1 = nextDouble().coerceAtLeast(1e-12)
        val u2 = nextDouble()
        return sqrt(-2.0 * kotlin.math.ln(u1)) * kotlin.math.cos(2 * Math.PI * u2)
    }

    private fun reading(cps: Double, trend: Trend = Trend.STEADY, hotspot: Boolean = false, bg: Boolean = true): ReadingUiState {
        val err = 100.0 / sqrt(cps * 4.0)
        val ratio = if (bg) cps / BG_CPS else null
        val sigma = if (bg) (cps - BG_CPS) / sqrt(BG_CPS / 4.0 + cps / 4.0) else null
        return ReadingUiState(
            wallMs = NOW,
            cps = cps,
            cpsErrPct = err,
            doseRateMicroSvH = cps / CPS_PER_USVH,
            doseRateErrPct = err * 1.1,
            ratio = ratio,
            sigma = sigma,
            trend = trend,
            hotspot = hotspot,
        )
    }

    private fun base(
        cps: Double,
        level: AlarmLevel,
        trend: Trend = Trend.STEADY,
        hotspot: Boolean = false,
        peakCps: Double = 20.0,
        display: DisplayConfig = DisplayConfig(),
    ) = LiveUiState(
        nowWallMs = NOW,
        link = LinkUiState(LinkState.CONNECTED, deviceName = "RC-110 · 001234", deviceShortName = LiveFormat.shortDeviceName("RC-110", "001234"), lastDataWallMs = NOW),
        reading = reading(cps, trend, hotspot),
        level = level,
        background = BackgroundUiState(BackgroundPhase.SET, BG_CPS, BG_CPS / CPS_PER_USVH, capturedWallMs = NOW - 14 * 60_000),
        detector = DetectorUiState(batteryPct = 78, temperatureC = 14.0),
        sessionDoseMicroSv = 0.42,
        recording = RecordingUiState(active = true, durationMs = 47 * 60_000 + 12_000, distanceM = 2_340.0, findsCount = 3),
        audio = AudioUiState(route = AudioRoute.BLUETOOTH, routeName = "Bluetooth earbuds"),
        gps = GpsUiState(GpsStatus.FIX, 4f),
        watch = WatchLinkUi.CONNECTED,
        chart = ChartUiState(
            history = history(peakCps = peakCps),
            range = ChartRange.MIN_5,
            doseRateThresholds = ladder,
            ratioThresholds = ratioLadder,
        ),
        display = display,
        reduceMotion = true,
    )

    fun calm(display: DisplayConfig = DisplayConfig()) = base(cps = 19.4, level = AlarmLevel.NONE, display = display)

    private fun Resources.locale() = configuration.locales[0] ?: java.util.Locale.getDefault()

    private fun hotspotState(display: DisplayConfig) = base(
        cps = 74.0, level = AlarmLevel.NOTICE, trend = Trend.RISING, hotspot = true, peakCps = 58.0, display = display,
    )

    fun notice(res: Resources, display: DisplayConfig = DisplayConfig()) = hotspotState(display).let { s ->
        val sigma = LiveFormat.sigma(s.reading!!.sigma!!, res.locale())
        s.copy(
            alarms = AlarmsUiState(
                listOf(
                    AlarmUi(
                        "HOTSPOT", AlarmLevel.NOTICE, res.getString(R.string.live_sample_alarm_hotspot),
                        res.getString(R.string.live_sample_detail_sigma, sigma), NOW - 4_000,
                    ),
                ),
            ),
        )
    }

    private fun doseAlarm(res: Resources, s: LiveUiState, level: AlarmLevel, limit: Double, title: Int, since: Long): AlarmUi {
        val unit = s.display.doseRateUnit
        val l = res.locale()
        return AlarmUi(
            "DOSE_RATE", level, res.getString(title),
            res.getString(
                R.string.live_sample_detail_dose_rate,
                LiveFormat.doseRate(s.reading!!.doseRateMicroSvH, unit, l), LiveFormat.doseRate(limit, unit, l), unit.label,
            ),
            since,
        )
    }

    fun danger(res: Resources, display: DisplayConfig = DisplayConfig()) = base(
        cps = 2_280.0, level = AlarmLevel.WARNING, trend = Trend.RISING, hotspot = true, peakCps = 2_200.0, display = display,
    ).let { s ->
        s.copy(
            alarms = AlarmsUiState(
                listOf(
                    doseAlarm(res, s, AlarmLevel.WARNING, 10.0, R.string.live_sample_alarm_dose_rate_warning, NOW - 9_000),
                    AlarmUi(
                        "RELATIVE", AlarmLevel.WARNING, res.getString(R.string.live_sample_alarm_relative_hot),
                        res.getString(R.string.live_sample_detail_ratio, LiveFormat.ratio(s.reading!!.ratio!!, res.locale())), NOW - 12_000,
                    ),
                ),
            ),
            chart = s.chart.copy(logScale = true),
        )
    }

    /** True DANGER: above the 100 µSv/h rung (e.g. right on top of a rich uraninite specimen). */
    fun extreme(res: Resources, display: DisplayConfig = DisplayConfig()) = base(
        cps = 19_800.0, level = AlarmLevel.DANGER, trend = Trend.RISING, hotspot = true, peakCps = 19_000.0, display = display,
    ).let { s ->
        s.copy(
            alarms = AlarmsUiState(listOf(doseAlarm(res, s, AlarmLevel.DANGER, 100.0, R.string.live_sample_alarm_dose_rate_danger, NOW - 3_000))),
            chart = s.chart.copy(logScale = true),
        )
    }

    fun connectionLost(res: Resources, display: DisplayConfig = DisplayConfig()) = calm(display).let { s ->
        val last = NOW - 23_000
        s.copy(
            link = s.link.copy(state = LinkState.NO_DATA, lastDataWallMs = last),
            level = AlarmLevel.CONNECTION_LOST,
            reading = s.reading!!.copy(wallMs = last),
            alarms = AlarmsUiState(
                listOf(
                    AlarmUi(
                        "CONNECTION", AlarmLevel.CONNECTION_LOST, res.getString(R.string.live_sample_alarm_connection_lost),
                        res.getString(R.string.live_sample_detail_no_data, 23), last,
                    ),
                ),
            ),
            findDetector = FindDetectorUiState(last, 49.19532, 16.60831, 6f, distanceM = 35.0, locatorAvailable = false),
            chart = s.chart.copy(history = history(peakCps = 20.0).filter { it.wallMs <= last }),
        )
    }

    fun reconnecting(display: DisplayConfig = DisplayConfig()) = calm(display).let { s ->
        s.copy(
            link = s.link.copy(state = LinkState.RECONNECTING, reconnectAttempt = 3, nextRetryInS = 4, lastDataWallMs = NOW - 6_000),
            reading = s.reading!!.copy(wallMs = NOW - 6_000),
            findDetector = FindDetectorUiState(NOW - 6_000, 49.19532, 16.60831, 5f, distanceM = 3.0, locatorAvailable = true),
        )
    }

    fun backgroundCapture(display: DisplayConfig = DisplayConfig()) = calm(display).let { s ->
        s.copy(
            background = BackgroundUiState(BackgroundPhase.CAPTURING, cps = 17.8, progress = 0.62f),
            reading = s.reading!!.copy(ratio = null, sigma = null),
        )
    }

    /** A background captured over a hotspot: kept (robustly), with the re-capture prompt. */
    fun unsteadyBackground(display: DisplayConfig = DisplayConfig()) = calm(display).let { s ->
        s.copy(background = s.background.copy(phase = BackgroundPhase.SET, unsteady = true))
    }

    fun noBackground(display: DisplayConfig = DisplayConfig()) = calm(display).let { s ->
        s.copy(
            background = BackgroundUiState(),
            reading = s.reading!!.copy(ratio = null, sigma = null),
            recording = RecordingUiState(),
            chart = s.chart.copy(ratioThresholds = emptyList()),
        )
    }

    fun rockMeasuring(display: DisplayConfig = DisplayConfig()) = hotspotState(display).copy(
        rock = RockUiState(RockPhase.MEASURING, elapsedMs = 23_000, progress = 0.58f, netCps = 412.0, netCpsSigma = 21.0, ratio = 23.9, doseRateMicroSvH = 2.86),
        alarms = AlarmsUiState(),
    )

    fun rockResult(res: Resources, display: DisplayConfig = DisplayConfig()) = hotspotState(display).copy(
        rock = RockUiState(
            RockPhase.RESULT, elapsedMs = 64_000, progress = 1f, netCps = 418.6, netCpsSigma = 9.8, ratio = 24.3,
            doseRateMicroSvH = 2.91, rankText = res.getString(R.string.live_sample_rock_rank, 2, 14),
        ),
        alarms = AlarmsUiState(),
    )

    fun connecting() = LiveUiState(
        nowWallMs = NOW,
        link = LinkUiState(LinkState.CONNECTING, deviceName = "RC-110 · 001234"),
        detector = DetectorUiState(),
        reduceMotion = true,
    )

    fun disconnected() = LiveUiState(nowWallMs = NOW, reduceMotion = true)

    fun simulator(res: Resources) = calm().let {
        it.copy(link = it.link.copy(simulator = true, deviceName = res.getString(R.string.live_sample_simulator), deviceShortName = null))
    }
}
