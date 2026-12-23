package app.fieldtick.wearbridge

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Data Layer message paths shared by the phone and the watch. */
object WearPaths {
    const val PREFIX = "/fieldtick"
    const val LIVE = "$PREFIX/live"
    const val ALARM = "$PREFIX/alarm"
    /**
     * Phone → watch "test alarm" (Settings › Alarms › Test): payload = [AlarmMessage] bytes. The watch plays the
     * level's haptic pattern and shows a short-lived notification **without** touching its alarm state
     * (no alarm screen, nothing to acknowledge, no guard). A separate path rather than a flag because
     * [AlarmMessage] can't be extended; watch builds that predate it ignore unknown paths (no vibration, no harm).
     */
    const val ALARM_TEST = "$PREFIX/alarm_test"
    const val PING = "$PREFIX/ping"
    const val PONG = "$PREFIX/pong"
    /** Watch → phone actions, payload = [WatchAction] ordinal. */
    const val ACTION = "$PREFIX/action"
    /** Watch → phone guard status ([WatchStatus]), sent whenever the watch guard's state changes. */
    const val GUARD = "$PREFIX/guard"
    /**
     * Phone → watch "please arm the guard": fallback when RemoteActivityHelper can't open the watch app.
     * Empty payload. The watch tries to start the guard and, if Android refuses, asks the wearer to open the app.
     */
    const val OPEN = "$PREFIX/open"
    /** Deep link that opens the watch app (RemoteActivityHelper needs ACTION_VIEW + BROWSABLE + a data URI). */
    const val OPEN_APP_URI = "fieldtick://watch/open"
    /** Capability the phone app advertises (see res/values/wear.xml). */
    const val PHONE_CAPABILITY = "fieldtick_phone"
    const val WATCH_CAPABILITY = "fieldtick_watch"
}

/**
 * Watch → phone actions. **Wire format = ordinal: append only, never reorder or remove.**
 * (Pinned by WearContractTest.)
 */
enum class WatchAction { ANNOUNCE, MUTE_TOGGLE, MARK_FIND, ACK_ALARM, SET_BACKGROUND, LOCATOR_BEEP, TOGGLE_RECORDING, START_ROCK_MEASUREMENT }

/**
 * Compact live frame sent phone → watch once per second (SurveyEngine tuning.watchRelayMs = 1000).
 *
 * ## Wire layout (little-endian)
 * Byte 0 is the **major** version. A decoder rejects any major it doesn't know. Within a major, fields are
 * only ever **appended**: a decoder reads the fields it knows, treats missing trailing fields as "unknown"
 * (defaults / null) and ignores extra trailing bytes. That keeps both directions working when the phone and
 * watch builds differ (watch builds from before revision 3/4 accept newer frames unchanged, because they only
 * check `byte0 == 2 && size >= 43`).
 *
 * | offset | size | field | since |
 * |---|---|---|---|
 * | 0 | 1 | major version = 2 | r2 |
 * | 1 | 8 | timestampMs (i64) | r2 |
 * | 9 | 4 | doseRateMicroSvH (f32) | r2 |
 * | 13 | 4 | cps (f32) | r2 |
 * | 17 | 4 | cpsErrPct (f32) | r2 |
 * | 21 | 4 | backgroundRatio (f32) | r2 |
 * | 25 | 1 | link ([LinkState] ordinal) | r2 |
 * | 26 | 1 | alarm ([AlarmLevel] ordinal) | r2 |
 * | 27 | 1 | deviceBatteryPct (i8, -1 = unknown) | r2 |
 * | 28 | 1 | muted (0/1) | r2 |
 * | 29 | 4 | sigma (f32) | r2 |
 * | 33 | 1 | trend ([Trend] ordinal) | r2 |
 * | 34 | 4 | sessionDoseMicroSv (f32) | r2 |
 * | 38 | 1 | recording (0/1) | r2 |
 * | 39 | 4 | rockProgress (f32) | r2 |
 * | 43 | 1 | flags: bit0 = alarm-ack known, bit1 = alarm acknowledged; other bits reserved (write 0, ignore) | r3 |
 * | 44 | 4 | deviceDoseMicroSv (f32, NaN = unknown): the detector's own accumulated dose | r4 |
 * | 48 | 4 | sessionDoseAlarmMicroSv (f32, NaN = alarm off / unknown): the phone's session-dose threshold | r4 |
 *
 * Revision 2 frames are [SIZE_R2] = 43 bytes, revision 3 frames [SIZE_R3] = 44 bytes, revision 4 frames
 * [SIZE] = 52 bytes.
 */
data class LiveFrame(
    val timestampMs: Long,
    val doseRateMicroSvH: Float,
    val cps: Float,
    val cpsErrPct: Float,
    /** Current rate / captured background (NaN = no background yet). */
    val backgroundRatio: Float,
    val link: LinkState,
    val alarm: AlarmLevel,
    val deviceBatteryPct: Int,
    val muted: Boolean,
    /** Significance above background in σ (NaN = unknown). */
    val sigma: Float = Float.NaN,
    val trend: Trend = Trend.STEADY,
    val sessionDoseMicroSv: Float = Float.NaN,
    val recording: Boolean = false,
    /** Progress of a running rock measurement 0..1, or -1 when none. */
    val rockProgress: Float = -1f,
    /**
     * r3: the user acknowledged the phone's current [alarm] (every active alarm at that level), on the phone,
     * the earbuds or the watch. null = unknown (a revision-2 phone). The watch stops re-alerting and closes its
     * alarm screen when this turns true; escalations arrive as a new [AlarmMessage] and alert again.
     */
    val alarmAcknowledged: Boolean? = null,
    /** r4: dose accumulated by the detector itself (its "total dose" counter), µSv. NaN = unknown / older phone. */
    val deviceDoseMicroSv: Float = Float.NaN,
    /** r4: the phone's session-dose alarm threshold, µSv. NaN = that alarm is off, or an older phone. */
    val sessionDoseAlarmMicroSv: Float = Float.NaN,
) {
    fun encode(): ByteArray = ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN)
        .put(VERSION)
        .putLong(timestampMs)
        .putFloat(doseRateMicroSvH)
        .putFloat(cps)
        .putFloat(cpsErrPct)
        .putFloat(backgroundRatio)
        .put(link.ordinal.toByte())
        .put(alarm.ordinal.toByte())
        .put(deviceBatteryPct.coerceIn(-1, 100).toByte())
        .put(if (muted) 1 else 0)
        .putFloat(sigma)
        .put(trend.ordinal.toByte())
        .putFloat(sessionDoseMicroSv)
        .put(if (recording) 1 else 0)
        .putFloat(rockProgress)
        .put(flags())
        .putFloat(deviceDoseMicroSv)
        .putFloat(sessionDoseAlarmMicroSv)
        .array()

    private fun flags(): Byte {
        var f = 0
        if (alarmAcknowledged != null) f = f or FLAG_ACK_KNOWN
        if (alarmAcknowledged == true) f = f or FLAG_ACKED
        return f.toByte()
    }

    companion object {
        /** Major version (byte 0). Bump only for a layout change old decoders must reject. */
        const val VERSION: Byte = 2
        /** Newest revision this build writes (see the layout table). */
        const val REVISION = 4
        /** Revision-2 frame (the minimum a decoder accepts). */
        const val SIZE_R2 = 1 + 8 + 4 * 4 + 4 + 4 + 1 + 4 + 1 + 4
        /** Revision-3 frame (r2 + flags byte). */
        const val SIZE_R3 = SIZE_R2 + 1
        /** Revision-4 frame (what [encode] writes): r3 + device dose + session-dose threshold. */
        const val SIZE = SIZE_R3 + 4 + 4

        const val FLAG_ACK_KNOWN = 0x01
        const val FLAG_ACKED = 0x02

        fun decode(bytes: ByteArray): LiveFrame? {
            if (bytes.size < SIZE_R2 || bytes[0] != VERSION) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            b.get()
            val timestampMs = b.long
            val doseRate = b.float
            val cps = b.float
            val cpsErr = b.float
            val ratio = b.float
            val link = LinkState.entries.getOrElse(b.get().toInt()) { LinkState.DISCONNECTED }
            val alarm = AlarmLevel.entries.getOrElse(b.get().toInt()) { AlarmLevel.NONE }
            val battery = b.get().toInt()
            val muted = b.get().toInt() != 0
            val sigma = b.float
            val trend = Trend.entries.getOrElse(b.get().toInt()) { Trend.STEADY }
            val sessionDose = b.float
            val recording = b.get().toInt() != 0
            val rock = b.float
            // r3 tail (absent in r2 frames). Unknown flag bits and any later bytes are ignored.
            val flags = if (b.remaining() >= 1) b.get().toInt() and 0xFF else 0
            val acked = if (flags and FLAG_ACK_KNOWN != 0) flags and FLAG_ACKED != 0 else null
            // r4 tail (absent in r2/r3 frames): each float only if it is complete.
            val deviceDose = if (b.remaining() >= 4) b.float else Float.NaN
            val sessionDoseAlarm = if (b.remaining() >= 4) b.float else Float.NaN
            return LiveFrame(
                timestampMs = timestampMs,
                doseRateMicroSvH = doseRate,
                cps = cps,
                cpsErrPct = cpsErr,
                backgroundRatio = ratio,
                link = link,
                alarm = alarm,
                deviceBatteryPct = battery,
                muted = muted,
                sigma = sigma,
                trend = trend,
                sessionDoseMicroSv = sessionDose,
                recording = recording,
                rockProgress = rock,
                alarmAcknowledged = acked,
                deviceDoseMicroSv = deviceDose,
                sessionDoseAlarmMicroSv = sessionDoseAlarm,
            )
        }
    }
}

/**
 * State of the watch-side guard service, reported watch → phone on [WearPaths.GUARD].
 * **Wire format = ordinal: append only, never reorder or remove.**
 */
enum class GuardStatus {
    /** Not running (no active session seen yet, or the session ended). */
    IDLE,
    RUNNING,
    /** Android refused to start the guard from the background: the watch app must be opened. */
    REFUSED,
    STOPPED_BY_USER,
    AUTO_STOPPED,
}

/**
 * Watch → phone status. Layout: `[version = 1][GuardStatus ordinal]`; decoders ignore trailing bytes
 * (append-only, like [LiveFrame]) and map an unknown status ordinal to null.
 */
data class WatchStatus(val guard: GuardStatus) {
    fun encode(): ByteArray = byteArrayOf(VERSION, guard.ordinal.toByte())

    companion object {
        const val VERSION: Byte = 1
        const val SIZE = 2

        fun decode(bytes: ByteArray): WatchStatus? {
            if (bytes.size < SIZE || bytes[0] != VERSION) return null
            val guard = GuardStatus.entries.getOrNull(bytes[1].toInt() and 0xFF) ?: return null
            return WatchStatus(guard)
        }
    }
}

/**
 * Alarm message phone → watch. The watch vibrates with a pattern per level.
 * Layout: `[AlarmLevel ordinal][UTF-8 text…]`. It has no version byte and its text runs to the end, so it
 * **can't be extended**; new alarm state goes into [LiveFrame] (e.g. [LiveFrame.alarmAcknowledged]).
 */
data class AlarmMessage(val level: AlarmLevel, val text: String) {
    fun encode(): ByteArray = byteArrayOf(level.ordinal.toByte()) + text.toByteArray(Charsets.UTF_8)

    companion object {
        fun decode(bytes: ByteArray): AlarmMessage? {
            if (bytes.isEmpty()) return null
            val level = AlarmLevel.entries.getOrNull(bytes[0].toInt()) ?: return null
            return AlarmMessage(level, bytes.copyOfRange(1, bytes.size).toString(Charsets.UTF_8))
        }
    }
}

/** Distinct, blind-recognisable vibration patterns (off/on milliseconds, starting with a delay). */
object HapticPatterns {
    fun forLevel(level: AlarmLevel): LongArray = when (level) {
        AlarmLevel.NONE -> longArrayOf()
        AlarmLevel.NOTICE -> longArrayOf(0, 120, 120, 120)
        AlarmLevel.WARNING -> longArrayOf(0, 400, 200, 400, 200, 400)
        AlarmLevel.DANGER -> longArrayOf(0, 800, 150, 800, 150, 800, 150, 800)
        AlarmLevel.CONNECTION_LOST -> longArrayOf(0, 700, 200, 150, 200, 700)
    }
}
