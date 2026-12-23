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
    const val PING = "$PREFIX/ping"
    const val PONG = "$PREFIX/pong"
    /** Watch → phone actions, payload = [WatchAction] ordinal. */
    const val ACTION = "$PREFIX/action"
    /** Capability the phone app advertises (see res/values/wear.xml). */
    const val PHONE_CAPABILITY = "fieldtick_phone"
    const val WATCH_CAPABILITY = "fieldtick_watch"
}

enum class WatchAction { ANNOUNCE, MUTE_TOGGLE, MARK_FIND, ACK_ALARM, SET_BACKGROUND, LOCATOR_BEEP, TOGGLE_RECORDING, START_ROCK_MEASUREMENT }

/**
 * Compact live frame sent phone → watch about once per second.
 * Fixed little-endian layout with a version byte so both sides can evolve independently.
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
        .array()

    companion object {
        const val VERSION: Byte = 2
        const val SIZE = 1 + 8 + 4 * 4 + 4 + 4 + 1 + 4 + 1 + 4

        fun decode(bytes: ByteArray): LiveFrame? {
            if (bytes.size < SIZE || bytes[0] != VERSION) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            b.get()
            return LiveFrame(
                timestampMs = b.long,
                doseRateMicroSvH = b.float,
                cps = b.float,
                cpsErrPct = b.float,
                backgroundRatio = b.float,
                link = LinkState.entries.getOrElse(b.get().toInt()) { LinkState.DISCONNECTED },
                alarm = AlarmLevel.entries.getOrElse(b.get().toInt()) { AlarmLevel.NONE },
                deviceBatteryPct = b.get().toInt(),
                muted = b.get().toInt() != 0,
                sigma = b.float,
                trend = Trend.entries.getOrElse(b.get().toInt()) { Trend.STEADY },
                sessionDoseMicroSv = b.float,
                recording = b.get().toInt() != 0,
                rockProgress = b.float,
            )
        }
    }
}

/** Alarm message phone → watch. The watch vibrates with a pattern per level. */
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
