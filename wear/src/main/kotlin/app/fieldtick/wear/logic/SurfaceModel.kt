package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import app.fieldtick.wearbridge.LiveFrame
import java.util.Base64

/**
 * What the tile and the complications may claim about the reading. Derived from [FreshnessRules] so the
 * watch app, the guard, the tile and the complications all agree on when a value stops being "live".
 */
enum class SurfaceStatus {
    /** Nothing received since the app was installed (or the snapshot was lost). */
    NO_DATA,
    /** Recent frame (≤ [FreshnessRules.LAG_MS]), detector connected. */
    LIVE,
    /** Frame 5–15 s old: still the latest reading, shown as such. */
    LAGGING,
    /** The phone is talking but the detector isn't connected: no current value. */
    DETECTOR_OFFLINE,
    /** No frame for more than [FreshnessRules.SILENT_MS] during a session: the last value is history. */
    STALE,
    /** The phone ended the session. */
    ENDED,
}

/**
 * The last frame received from the phone plus when the watch received it, on both clocks: elapsed time
 * survives clock changes, wall time survives reboots (see [ageMs]).
 */
data class FrameSnapshot(
    val frame: LiveFrame,
    val receivedWallMs: Long,
    val receivedElapsedMs: Long,
    /** Settings.Global.BOOT_COUNT when received (null = unknown): tells whether the elapsed clock is comparable. */
    val bootCount: Int? = null,
    /**
     * How long the frame's reading had already been unchanged when it arrived (frames keep coming while the
     * phone repeats a frozen reading): see [FreshnessRules.readingSince]. 0 = a new reading.
     */
    val readingAgeAtReceiptMs: Long = 0,
) {
    /** Age of the reading itself: the frame's age plus how old its reading already was on arrival. */
    fun readingAgeMs(nowWallMs: Long, nowElapsedMs: Long, nowBootCount: Int? = null): Long {
        val age = ageMs(nowWallMs, nowElapsedMs, nowBootCount)
        return if (age > Long.MAX_VALUE - readingAgeAtReceiptMs) Long.MAX_VALUE else age + readingAgeAtReceiptMs
    }

    /**
     * Age of the frame, erring towards "old" (a stale value must never look current):
     * - same boot (boot count matches, elapsed clock not reset): the larger of the elapsed and wall deltas;
     * - another or unknown boot: the wall delta, and "infinitely old" if the wall clock is behind the receipt
     *   time (clock not yet synced after boot, or set back), since nothing then proves the data is recent.
     */
    fun ageMs(nowWallMs: Long, nowElapsedMs: Long, nowBootCount: Int? = null): Long {
        val byWall = nowWallMs - receivedWallMs
        val byElapsed = nowElapsedMs - receivedElapsedMs
        val sameBoot = byElapsed >= 0 && (bootCount == null || nowBootCount == null || bootCount == nowBootCount)
        return when {
            sameBoot -> maxOf(byElapsed, byWall)
            byWall < 0 -> Long.MAX_VALUE
            else -> byWall
        }
    }

    /** Single-line text for SharedPreferences: `v3;wall;elapsed;boot;readingAge;base64(frame)` (boot may be empty). */
    fun encode(): String =
        "$CODEC_VERSION;$receivedWallMs;$receivedElapsedMs;${bootCount ?: ""};$readingAgeAtReceiptMs;" +
            Base64.getEncoder().encodeToString(frame.encode())

    companion object {
        private const val CODEC_VERSION = "v3"

        fun decode(s: String?): FrameSnapshot? {
            val parts = s?.split(';') ?: return null
            if (parts.size != 6 || parts[0] != CODEC_VERSION) return null
            val wall = parts[1].toLongOrNull() ?: return null
            val elapsed = parts[2].toLongOrNull() ?: return null
            val boot = parts[3].takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: return null }
            val readingAge = parts[4].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val bytes = runCatching { Base64.getDecoder().decode(parts[5]) }.getOrNull() ?: return null
            val frame = LiveFrame.decode(bytes) ?: return null
            return FrameSnapshot(frame, wall, elapsed, boot, readingAge)
        }
    }
}

/** Everything the tile and complications render, already judged for freshness. */
data class SurfaceModel(
    val status: SurfaceStatus,
    /** Colour/severity to show ([FreshnessRules.displayLevel]). */
    val level: AlarmLevel,
    /** The unit the wearer chose for the watch hero (cps instead of µSv/h). */
    val heroCps: Boolean,
    /** NaN unless [showsRate]. */
    val doseRate: Float = Float.NaN,
    val cps: Float = Float.NaN,
    val cpsErrPct: Float = Float.NaN,
    val ratio: Float = Float.NaN,
    /** Phone-integrated dose of the current (or, when [status] is ENDED/STALE, the last) session, µSv. */
    val sessionDose: Float = Float.NaN,
    /** The phone's session-dose alarm threshold, µSv (NaN = off / unknown). */
    val sessionDoseAlarm: Float = Float.NaN,
    /** The detector's own accumulated dose, µSv (NaN = unknown). */
    val deviceDose: Float = Float.NaN,
    /** Watch wall-clock time the frame arrived (null = never). */
    val receivedWallMs: Long? = null,
    /** Wall-clock time at which a LIVE/LAGGING model stops being current (null = already not live). */
    val staleAtWallMs: Long? = null,
    /** Age of what is shown: the older of the frame and its reading. */
    val ageMs: Long = Long.MAX_VALUE,
    /** Significance above background in σ (NaN unless [showsRate]). */
    val sigma: Float = Float.NaN,
    /** Rate trend ([Trend.STEADY] unless [showsRate]). */
    val trend: Trend = Trend.STEADY,
    /** Status row, as last reported (kept when stale, like the watch app's status row): detector battery %, -1 = unknown. */
    val batteryPct: Int = -1,
    val recording: Boolean = false,
    val muted: Boolean = false,
    /** The detector link as last reported (null = no frame). */
    val link: LinkState? = null,
    /** Data Layer reachability of the phone (null = unknown). */
    val phoneReachable: Boolean? = null,
) {
    /** The current dose rate / cps may be shown as the present reading. */
    val showsRate: Boolean get() = status == SurfaceStatus.LIVE || status == SurfaceStatus.LAGGING

    /** A session dose exists to show (live, or labelled as old/ended). */
    val hasSessionDose: Boolean get() = sessionDose.isFinite() && sessionDose >= 0f && status != SurfaceStatus.NO_DATA

    /** The session dose belongs to a running session (not stale, not ended). */
    val sessionDoseCurrent: Boolean
        get() = hasSessionDose && (showsRate || status == SurfaceStatus.DETECTOR_OFFLINE)

    /** What changing would warrant an immediate push (rather than waiting out the rate limit). */
    val pushKey: PushKey get() = PushKey(status, level, heroCps)

    /**
     * How this model will look once its data has gone stale without a newer frame: what a timeline switches to
     * at [staleAtWallMs]. Doses are kept (they are history, labelled with their age); the rate is not.
     */
    fun asStale(): SurfaceModel = if (status == SurfaceStatus.NO_DATA || status == SurfaceStatus.ENDED || status == SurfaceStatus.STALE) {
        this
    } else {
        copy(
            status = SurfaceStatus.STALE,
            level = FreshnessRules.displayLevel(Freshness.SILENT, null),
            doseRate = Float.NaN, cps = Float.NaN, cpsErrPct = Float.NaN, ratio = Float.NaN,
            sigma = Float.NaN, trend = Trend.STEADY,
            staleAtWallMs = null,
        )
    }
}

/** Changes of any of these are pushed to tile/complications immediately. */
data class PushKey(val status: SurfaceStatus, val level: AlarmLevel, val heroCps: Boolean)

object SurfaceRules {
    /** Dose-rate gauge: the watch app's own log scale (0.05 … 100 µSv/h). */
    val gauge: LogScale = LogScale.DOSE_RATE

    /**
     * @param phoneReachable from the Data Layer: when false the data counts as stale after LAG_MS already, the
     *   same rule the watch app and the guard use.
     */
    fun model(
        snapshot: FrameSnapshot?,
        nowWallMs: Long,
        nowElapsedMs: Long,
        heroCps: Boolean,
        nowBootCount: Int? = null,
        phoneReachable: Boolean? = null,
    ): SurfaceModel {
        if (snapshot == null) return SurfaceModel(SurfaceStatus.NO_DATA, AlarmLevel.NONE, heroCps)
        val f = snapshot.frame
        val age = snapshot.ageMs(nowWallMs, nowElapsedMs, nowBootCount)
        // A frozen reading (frames still arriving, reading unchanged) must not look live either.
        val readingAge = snapshot.readingAgeMs(nowWallMs, nowElapsedMs, nowBootCount)
        val freshness = FreshnessRules.classify(f.link, age, phoneReachable = phoneReachable, readingAgeMs = readingAge)
        val status = when (freshness) {
            Freshness.NO_DATA_YET -> SurfaceStatus.NO_DATA
            Freshness.LIVE -> SurfaceStatus.LIVE
            Freshness.LAGGING -> SurfaceStatus.LAGGING
            Freshness.DETECTOR_OFFLINE -> SurfaceStatus.DETECTOR_OFFLINE
            Freshness.SILENT -> SurfaceStatus.STALE
            Freshness.SESSION_ENDED -> SurfaceStatus.ENDED
        }
        val live = status == SurfaceStatus.LIVE || status == SurfaceStatus.LAGGING
        val stillTalking = live || status == SurfaceStatus.DETECTOR_OFFLINE
        return SurfaceModel(
            status = status,
            level = FreshnessRules.displayLevel(freshness, f.alarm),
            heroCps = heroCps,
            doseRate = if (live) f.doseRateMicroSvH else Float.NaN,
            cps = if (live) f.cps else Float.NaN,
            cpsErrPct = if (live) f.cpsErrPct else Float.NaN,
            ratio = if (live) f.backgroundRatio else Float.NaN,
            sessionDose = f.sessionDoseMicroSv,
            sessionDoseAlarm = f.sessionDoseAlarmMicroSv,
            deviceDose = f.deviceDoseMicroSv,
            receivedWallMs = snapshot.receivedWallMs,
            // While the phone is still sending, the displayed state turns into "no data" once the frame is
            // older than SILENT_MS (measured from now, so the remaining time shrinks with the age).
            staleAtWallMs = if (stillTalking) {
                val limit = if (phoneReachable == false) FreshnessRules.LAG_MS else FreshnessRules.SILENT_MS
                val frameLeft = (limit - age).coerceAtLeast(0)
                // A live rate also stops being current once the reading itself is SILENT_MS old.
                val readingLeft = if (live) (FreshnessRules.SILENT_MS - readingAge).coerceAtLeast(0) else Long.MAX_VALUE
                nowWallMs + minOf(frameLeft, readingLeft)
            } else {
                null
            },
            ageMs = maxOf(age, readingAge),
            sigma = if (live) f.sigma else Float.NaN,
            trend = if (live) f.trend else Trend.STEADY,
            batteryPct = f.deviceBatteryPct,
            recording = f.recording,
            muted = f.muted,
            link = f.link,
            phoneReachable = phoneReachable,
        )
    }

    /** 0..1 position of [doseRate] on the log gauge (0 for unknown). */
    fun gaugeFraction(doseRate: Float): Float = if (doseRate.isFinite()) gauge.fraction(doseRate) else 0f

    /**
     * Session dose against the session-dose alarm threshold, 0..1 (clamped; 0 for unknown).
     * null when there is no threshold to compare with.
     */
    fun doseFraction(dose: Float, alarm: Float): Float? {
        if (!alarm.isFinite() || alarm <= 0f) return null
        if (!dose.isFinite() || dose <= 0f) return 0f
        return (dose / alarm).coerceIn(0f, 1f)
    }
}

/**
 * Rate limit for pushing updates to the tile/complications: at most one push per [minIntervalMs] unless the
 * [PushKey] changed (status, level or unit), which is pushed at once. Not thread-safe; callers synchronise.
 */
class PushLimiter(private val minIntervalMs: Long) {
    private var lastKey: PushKey? = null
    private var lastPushMs = Long.MIN_VALUE / 2

    fun offer(key: PushKey, nowMs: Long, minIntervalMs: Long = this.minIntervalMs): Boolean {
        val due = key != lastKey || nowMs - lastPushMs >= minIntervalMs
        if (due) {
            lastKey = key
            lastPushMs = nowMs
        }
        return due
    }

    /** Forget the last push, so the next offer goes through (e.g. the unit preference changed). */
    fun reset() {
        lastKey = null
        lastPushMs = Long.MIN_VALUE / 2
    }
}

/** When the snapshot must be written to disk: on state changes at once, otherwise at most every [minIntervalMs]. */
class PersistPolicy(private val minIntervalMs: Long = 5_000) {
    private var lastKey: Any? = null
    private var lastWriteMs = Long.MIN_VALUE / 2

    /** @return null = skip, false = write asynchronously, true = write synchronously (state change). */
    fun offer(frame: LiveFrame, nowMs: Long): Boolean? {
        val key = Triple(frame.link, frame.alarm, frame.alarmAcknowledged)
        val changed = key != lastKey
        if (!changed && nowMs - lastWriteMs < minIntervalMs) return null
        lastKey = key
        lastWriteMs = nowMs
        return changed
    }
}
