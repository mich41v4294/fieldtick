package app.fieldtick.wearbridge

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import app.fieldtick.model.WatchSpeakerMode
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
    /**
     * Phone → watch settings the watch needs for its own speaker ([WatchSettingsMessage]): sent at survey start
     * and whenever they change. Older watch builds ignore unknown paths.
     */
    const val WATCH_SETTINGS = "$PREFIX/watch_settings"
    /**
     * Phone → watch pinpoint state of the peak locator ([PinpointMessage]): about once a second while the pinpoint mode
     * runs, then once more with `active = false`. A separate path rather than new [LiveFrame] bytes, so a watch that
     * predates it ignores it (unknown path) and a phone that predates it never sends it.
     */
    const val PINPOINT = "$PREFIX/pinpoint"
    /**
     * Phone → watch "send me your crash records" ([CrashRequest]). The watch answers on [CRASH_RESPONSE] with a
     * [WatchCrashReport]. Watch builds that predate this ignore the unknown path (the phone times out and says the
     * watch is not reachable). Used only when the user builds or opens a bug report; nothing is pushed automatically.
     */
    const val CRASH_REQUEST = "$PREFIX/diag/crash-request"
    /** Watch → phone reply to [CRASH_REQUEST]: [WatchCrashReport] bytes. */
    const val CRASH_RESPONSE = "$PREFIX/diag/crash-response"
    /** Phone → watch "delete your crash records" ([CrashRequest]); the watch confirms on [CRASH_DELETED]. */
    const val CRASH_DELETE = "$PREFIX/diag/crash-delete"
    /** Watch → phone confirmation of [CRASH_DELETE] ([CrashRequest] bytes echoing the request id). */
    const val CRASH_DELETED = "$PREFIX/diag/crash-deleted"
    /**
     * Phone → watch "Watch faces" row ([WatchFacesRequest]). The watch answers on [FACES_REPLY] with a [WatchFacesReply]
     * (whether it has the Watch faces page, and the installed FieldTick face). The phone then opens the page with
     * [OPEN_FACES_URI]. Watch builds that predate this ignore the unknown path.
     */
    const val FACES_REQUEST = "$PREFIX/faces/request"
    /** Watch → phone reply to [FACES_REQUEST]: [WatchFacesReply] bytes. */
    const val FACES_REPLY = "$PREFIX/faces/reply"
    /** Deep link that opens the watch app on its Watch faces page (same mechanism as [OPEN_APP_URI]). */
    const val OPEN_FACES_URI = "fieldtick://watch/faces"
    /** Deep link that opens the watch app (RemoteActivityHelper needs ACTION_VIEW + BROWSABLE + a data URI). */
    const val OPEN_APP_URI = "fieldtick://watch/open"
    /** Capability the phone app advertises (see res/values/wear.xml). */
    const val PHONE_CAPABILITY = "fieldtick_phone"
    const val WATCH_CAPABILITY = "fieldtick_watch"

    /**
     * Wear bridge tag of the phone's survey notification (`NotificationCompat.WearableExtender.setBridgeTag`). The
     * watch app excludes this tag from bridging (`BridgingConfig`), because its own guard notification already shows
     * the live value; without the watch app the phone's notification is bridged as before. Never put it on alarms.
     */
    const val SURVEY_NOTIFICATION_BRIDGE_TAG = "fieldtick_survey"
}

/**
 * Watch → phone actions. **Wire format = ordinal: append only, never reorder or remove.**
 * (Pinned by WearContractTest.)
 */
enum class WatchAction { ANNOUNCE, MUTE_TOGGLE, MARK_FIND, ACK_ALARM, SET_BACKGROUND, LOCATOR_BEEP, TOGGLE_RECORDING, START_ROCK_MEASUREMENT, EXIT_PINPOINT }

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
 * | 43 | (1) | flags bit2 = phone-audio state known, bit3 = the phone's audio plays on a headset (earbuds) | r4 |
 * | 44 | 4 | deviceDoseMicroSv (f32, NaN = unknown): the detector's own accumulated dose | r4 |
 * | 48 | 4 | sessionDoseAlarmMicroSv (f32, NaN = alarm off / unknown): the phone's session-dose threshold | r4 |
 * | 52 | 8 | surveyEpoch (i64, present only when known): identifies the survey that owns this frame | r5 |
 *
 * Revision 2 frames are [SIZE_R2] = 43 bytes, revision 3 frames [SIZE_R3] = 44 bytes, revision 4 frames
 * [SIZE] = 52 bytes (r4 also defines flag bits 2–3, which r3 decoders ignore). Revision 5 appends the
 * optional epoch, producing [SIZE_R5] = 60 bytes; older decoders ignore that tail.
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
    /**
     * r4: the phone's ticks/speech currently play on a headset (earbuds, wired, hearing aid) rather than the phone
     * speaker. false also while the phone's audio isn't running (nothing to duplicate); null = unknown (an older
     * phone build). The watch speaker then stays at alarms only,
     * so the user doesn't hear readings twice (see `WatchSpeakerRules` on the watch).
     */
    val phoneAudioOnHeadset: Boolean? = null,
    /** r5: the phone survey epoch; null for a legacy caller/frame without epoch information. */
    val surveyEpoch: Long? = null,
) {
    fun encode(): ByteArray = ByteBuffer.allocate(if (surveyEpoch == null) SIZE else SIZE_R5).order(ByteOrder.LITTLE_ENDIAN)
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
        .also { if (surveyEpoch != null) it.putLong(surveyEpoch) }
        .array()

    private fun flags(): Byte {
        var f = 0
        if (alarmAcknowledged != null) f = f or FLAG_ACK_KNOWN
        if (alarmAcknowledged == true) f = f or FLAG_ACKED
        if (phoneAudioOnHeadset != null) f = f or FLAG_AUDIO_KNOWN
        if (phoneAudioOnHeadset == true) f = f or FLAG_AUDIO_ON_HEADSET
        return f.toByte()
    }

    companion object {
        /** Major version (byte 0). Bump only for a layout change old decoders must reject. */
        const val VERSION: Byte = 2
        /** Newest revision this build writes (see the layout table). */
        const val REVISION = 5
        /** Revision-2 frame (the minimum a decoder accepts). */
        const val SIZE_R2 = 1 + 8 + 4 * 4 + 4 + 4 + 1 + 4 + 1 + 4
        /** Revision-3 frame (r2 + flags byte). */
        const val SIZE_R3 = SIZE_R2 + 1
        /** Revision-4 base frame: r3 + device dose + session-dose threshold. */
        const val SIZE = SIZE_R3 + 4 + 4
        /** Revision-5 frame with the optional survey epoch appended. */
        const val SIZE_R5 = SIZE + 8

        const val FLAG_ACK_KNOWN = 0x01
        const val FLAG_ACKED = 0x02
        const val FLAG_AUDIO_KNOWN = 0x04
        const val FLAG_AUDIO_ON_HEADSET = 0x08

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
            // r5 tail (absent in r2/r3/r4 frames): the survey epoch is optional for legacy callers.
            val surveyEpoch = if (b.remaining() >= 8) b.long else null
            val onHeadset = if (flags and FLAG_AUDIO_KNOWN != 0) flags and FLAG_AUDIO_ON_HEADSET != 0 else null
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
                phoneAudioOnHeadset = onHeadset,
                surveyEpoch = surveyEpoch,
            )
        }
    }
}

/** Hotter or colder than a moment ago, in a [PinpointMessage]. **Wire format = ordinal: append only.** */
enum class PinpointTrend { HOTTER, COLDER, STEADY }

/**
 * The peak locator's pinpoint mode as the watch shows it, phone → watch on [WearPaths.PINPOINT].
 *
 * ## Wire layout (little-endian), version 1
 * | offset | size | field |
 * |---|---|---|
 * | 0 | 1 | version = 1 |
 * | 1 | 8 | timestampMs (i64) |
 * | 9 | 1 | flags: bit0 active, bit1 waiting (no reading yet), bit2 at the peak, bit3 the phone plays the pitch |
 * | 10 | 2 | percent of the episode peak (u16, 0..999) |
 * | 12 | 2 | peak hold percent (u16, 0..999) |
 * | 14 | 1 | [PinpointTrend] ordinal |
 * | 15 | 4 | hold dose rate µSv/h (f32, NaN = unknown) |
 * | 19 | 8 | surveyEpoch (i64, -1 = unknown) |
 *
 * Fields are only ever appended; a decoder ignores extra trailing bytes and rejects another major version, and an
 * unknown trend ordinal reads as [PinpointTrend.STEADY].
 */
data class PinpointMessage(
    val timestampMs: Long,
    val active: Boolean,
    val waiting: Boolean = false,
    val atPeak: Boolean = false,
    val audio: Boolean = false,
    val percent: Int = 0,
    val holdPercent: Int = 0,
    val trend: PinpointTrend = PinpointTrend.STEADY,
    val holdDoseRateMicroSvH: Float = Float.NaN,
    val surveyEpoch: Long? = null,
) {
    fun encode(): ByteArray {
        var f = 0
        if (active) f = f or 1
        if (waiting) f = f or 2
        if (atPeak) f = f or 4
        if (audio) f = f or 8
        return ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .put(VERSION)
            .putLong(timestampMs)
            .put(f.toByte())
            .putShort(percent.coerceIn(0, 999).toShort())
            .putShort(holdPercent.coerceIn(0, 999).toShort())
            .put(trend.ordinal.toByte())
            .putFloat(holdDoseRateMicroSvH)
            .putLong(surveyEpoch ?: -1L)
            .array()
    }

    companion object {
        const val VERSION: Byte = 1
        const val SIZE = 27

        fun decode(bytes: ByteArray): PinpointMessage? {
            if (bytes.size < SIZE || bytes[0] != VERSION) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            b.get()
            val ts = b.long
            val f = b.get().toInt() and 0xFF
            val percent = b.short.toInt() and 0xFFFF
            val hold = b.short.toInt() and 0xFFFF
            val trend = PinpointTrend.entries.getOrElse(b.get().toInt()) { PinpointTrend.STEADY }
            val dose = b.float
            val epoch = b.long
            return PinpointMessage(
                timestampMs = ts, active = f and 1 != 0, waiting = f and 2 != 0, atPeak = f and 4 != 0, audio = f and 8 != 0,
                percent = percent.coerceAtMost(999), holdPercent = hold.coerceAtMost(999), trend = trend,
                holdDoseRateMicroSvH = dose, surveyEpoch = epoch.takeIf { it >= 0 },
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
 * What the watch speaker is doing, reported watch → phone inside [WatchStatus].
 * @property mode the mode set on the watch.
 * @property ticks the watch is rendering Geiger ticks now.
 * @property readings the watch speaks periodic readings now (it has a usable TTS voice).
 * @property alarms the watch sounds alarms (earcons, and speech if it has a voice).
 * @property tts the watch has a working TTS engine.
 */
data class WatchAudioStatus(
    val mode: WatchSpeakerMode,
    val ticks: Boolean,
    val readings: Boolean,
    val alarms: Boolean,
    val tts: Boolean,
)

/**
 * Watch → phone status.
 *
 * | offset | size | field | since |
 * |---|---|---|---|
 * | 0 | 1 | version = 1 | r1 |
 * | 1 | 1 | [GuardStatus] ordinal | r1 |
 * | 2 | 1 | audio flags: bit0 = audio status present, bit1 = ticks, bit2 = readings, bit3 = alarms, bit4 = TTS | r2 |
 * | 3 | 1 | [WatchSpeakerMode] ordinal (unknown → OFF) | r2 |
 *
 * Decoders ignore trailing bytes (append-only, like [LiveFrame]) and map an unknown status ordinal to null.
 * A revision-1 phone reads only the guard; a revision-1 watch sends no audio ([audio] = null).
 */
data class WatchStatus(val guard: GuardStatus, val audio: WatchAudioStatus? = null) {
    fun encode(): ByteArray {
        val a = audio ?: return byteArrayOf(VERSION, guard.ordinal.toByte())
        var flags = AUDIO_PRESENT
        if (a.ticks) flags = flags or AUDIO_TICKS
        if (a.readings) flags = flags or AUDIO_READINGS
        if (a.alarms) flags = flags or AUDIO_ALARMS
        if (a.tts) flags = flags or AUDIO_TTS
        return byteArrayOf(VERSION, guard.ordinal.toByte(), flags.toByte(), a.mode.ordinal.toByte())
    }

    companion object {
        const val VERSION: Byte = 1
        const val SIZE = 2
        const val SIZE_R2 = 4
        const val AUDIO_PRESENT = 0x01
        const val AUDIO_TICKS = 0x02
        const val AUDIO_READINGS = 0x04
        const val AUDIO_ALARMS = 0x08
        const val AUDIO_TTS = 0x10

        fun decode(bytes: ByteArray): WatchStatus? {
            if (bytes.size < SIZE || bytes[0] != VERSION) return null
            val guard = GuardStatus.entries.getOrNull(bytes[1].toInt() and 0xFF) ?: return null
            val audio = if (bytes.size >= SIZE_R2 && (bytes[2].toInt() and AUDIO_PRESENT) != 0) {
                val f = bytes[2].toInt() and 0xFF
                WatchAudioStatus(
                    mode = WatchSpeakerMode.entries.getOrElse(bytes[3].toInt() and 0xFF) { WatchSpeakerMode.OFF },
                    ticks = f and AUDIO_TICKS != 0,
                    readings = f and AUDIO_READINGS != 0,
                    alarms = f and AUDIO_ALARMS != 0,
                    tts = f and AUDIO_TTS != 0,
                )
            } else null
            return WatchStatus(guard, audio)
        }
    }
}

/**
 * Phone → watch settings for the watch's own speaker ([WearPaths.WATCH_SETTINGS]).
 *
 * | offset | size | field |
 * |---|---|---|
 * | 0 | 1 | version = 1 |
 * | 1 | 1 | [WatchSpeakerMode] ordinal (unknown → null: keep the watch's own) |
 * | 2 | 8 | speakerChangedAtMs (i64, wall clock; 0 = never changed on the phone) |
 * | 10 | 2 | announceIntervalS (u16) |
 * | 12 | 1 | announceMinChangePct (u8) |
 * | 13 | 1 | announce items: bit n = [AnnounceItem] ordinal n |
 * | 14 | 1 | [DoseRateUnit] ordinal (unknown → µSv/h) |
 *
 * Little-endian. Append-only: decoders ignore trailing bytes and default missing trailing fields.
 *
 * **Speaker mode, two editors:** the mode can be changed on the phone and on the watch. The watch applies
 * [speaker] only if [speakerChangedAtMs] is newer than its own last local change (last writer wins), so the
 * phone re-sending its settings at every survey start doesn't undo a change made on the wrist. The announce
 * fields always apply: they only shape what the watch says.
 */
data class WatchSettingsMessage(
    val speaker: WatchSpeakerMode?,
    val speakerChangedAtMs: Long,
    val announceIntervalS: Int = 60,
    val announceMinChangePct: Int = 20,
    val announceItems: Set<AnnounceItem> = setOf(AnnounceItem.DOSE_RATE, AnnounceItem.BACKGROUND_RATIO, AnnounceItem.TREND),
    val unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
    /**
     * What the phone's sound profile and mute allow the watch to play: ticks (speaker ticks and haptic Geiger), spoken
     * readings, and alarm sounds (speaker earcon and alarm buzz). Appended after the original 15 bytes (one byte:
     * bit 0 ticks, bit 1 voice, bits 2-3 [AlarmSounds.code]), so older watches ignore it and a message without it
     * (older phone) allows everything.
     */
    val ticks: Boolean = true,
    val voice: Boolean = true,
    val alarms: AlarmSounds = AlarmSounds.ALL,
) {
    fun encode(): ByteArray {
        var items = 0
        for (i in announceItems) items = items or (1 shl i.ordinal)
        return ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .put(VERSION)
            .put((speaker?.ordinal ?: UNKNOWN_SPEAKER_ORDINAL).toByte())
            .putLong(speakerChangedAtMs)
            .putShort(announceIntervalS.coerceIn(0, 0xFFFF).toShort())
            .put(announceMinChangePct.coerceIn(0, 255).toByte())
            .put(items.toByte())
            .put(unit.ordinal.toByte())
            .put(((if (ticks) 1 else 0) or (if (voice) 2 else 0) or (alarms.code.digitToInt() shl 2)).toByte())
            .array()
    }

    companion object {
        const val VERSION: Byte = 1
        const val SIZE = 16
        /** Version, mode and timestamp are required. */
        const val MIN_SIZE = 10
        /** Reserved ordinal for a nullable speaker; known enum ordinals remain unchanged. */
        const val UNKNOWN_SPEAKER_ORDINAL = 0xFF

        fun decode(bytes: ByteArray): WatchSettingsMessage? {
            if (bytes.size < MIN_SIZE || bytes[0] != VERSION) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            b.get()
            val speaker = WatchSpeakerMode.entries.getOrNull(b.get().toInt() and 0xFF)
            val changedAt = b.long
            val d = WatchSettingsMessage(speaker, changedAt)
            if (b.remaining() < 5) return d
            val interval = b.short.toInt() and 0xFFFF
            val minChange = b.get().toInt() and 0xFF
            val bits = b.get().toInt() and 0xFF
            val items = AnnounceItem.entries.filter { bits and (1 shl it.ordinal) != 0 }.toSet()
            val unit = DoseRateUnit.entries.getOrElse(b.get().toInt() and 0xFF) { DoseRateUnit.MICRO_SV_H }
            val full = d.copy(announceIntervalS = interval, announceMinChangePct = minChange, announceItems = items, unit = unit)
            if (!b.hasRemaining()) return full
            val sounds = b.get().toInt() and 0xFF
            return full.copy(
                ticks = sounds and 1 != 0, voice = sounds and 2 != 0,
                alarms = AlarmSounds.fromCode(((sounds shr 2) and 3).digitToChar()),
            )
        }
    }
}

/**
 * Alarm message phone → watch. The watch vibrates with a pattern per level.
 *
 * The legacy layout is `[AlarmLevel ordinal][UTF-8 text…]`. A message with a [surveyEpoch] uses an
 * append-compatible extended envelope: `0xFF, version, epoch (i64), level, text`. Revision-4 watches see
 * the unknown `0xFF` level and ignore the envelope; revision-5 watches decode the epoch and discard alarms
 * from an older survey. A message without an epoch keeps the exact legacy bytes.
 */
data class AlarmMessage(val level: AlarmLevel, val text: String, val surveyEpoch: Long? = null) {
    fun encode(): ByteArray {
        val textBytes = text.toByteArray(Charsets.UTF_8)
        if (surveyEpoch == null) return byteArrayOf(level.ordinal.toByte()) + textBytes
        val epoch = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(surveyEpoch).array()
        return byteArrayOf(EXTENDED_MARKER, EXTENDED_VERSION) + epoch +
            byteArrayOf(level.ordinal.toByte()) + textBytes
    }

    companion object {
        const val EXTENDED_MARKER: Byte = 0xFF.toByte()
        const val EXTENDED_VERSION: Byte = 1
        private const val EPOCH_OFFSET = 2
        private const val LEVEL_OFFSET = EPOCH_OFFSET + 8

        fun decode(bytes: ByteArray): AlarmMessage? {
            if (bytes.isEmpty()) return null
            if (bytes[0] == EXTENDED_MARKER) {
                if (bytes.size <= LEVEL_OFFSET || bytes[1] != EXTENDED_VERSION) return null
                val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                b.position(EPOCH_OFFSET)
                val epoch = b.long
                val level = AlarmLevel.entries.getOrNull(bytes[LEVEL_OFFSET].toInt()) ?: return null
                return AlarmMessage(level, bytes.copyOfRange(LEVEL_OFFSET + 1, bytes.size).toString(Charsets.UTF_8), epoch)
            }
            val level = AlarmLevel.entries.getOrNull(bytes[0].toInt()) ?: return null
            return AlarmMessage(level, bytes.copyOfRange(1, bytes.size).toString(Charsets.UTF_8))
        }
    }
}

/**
 * One distinct vibration signature per alarm level, recognisable without looking (phone and watch share it):
 *
 * - NOTICE: one short buzz.
 * - WARNING: two medium buzzes.
 * - DANGER (high alarm): long, short, long; the phone plays it [DANGER_REPEATS] times, the watch repeats it
 *   every 30 s until the alarm is acknowledged.
 * - CONNECTION_LOST: three quick taps.
 *
 * Timings are off/on milliseconds starting with a delay (the [android.os.VibrationEffect.createWaveform] format);
 * [amplitudes] has the same length (0 = off, 1..255 = strength) for devices with amplitude control, which
 * makes the more serious levels also feel stronger.
 */
object HapticPatterns {
    /** How many times the phone plays the high-alarm pattern back to back (the watch repeats on its own schedule). */
    const val DANGER_REPEATS = 3

    /** Pause between two plays of a repeated pattern (ms). */
    const val REPEAT_GAP_MS = 700L

    fun forLevel(level: AlarmLevel): LongArray = when (level) {
        AlarmLevel.NONE -> longArrayOf()
        AlarmLevel.NOTICE -> longArrayOf(0, 150)
        AlarmLevel.WARNING -> longArrayOf(0, 350, 250, 350)
        AlarmLevel.DANGER -> longArrayOf(0, 900, 200, 250, 200, 900)
        AlarmLevel.CONNECTION_LOST -> longArrayOf(0, 100, 120, 100, 120, 100)
    }

    /** Strength of each entry of [forLevel] (same length; 0 for the pauses). */
    fun amplitudes(level: AlarmLevel): IntArray = when (level) {
        AlarmLevel.NONE -> intArrayOf()
        AlarmLevel.NOTICE -> intArrayOf(0, 110)
        AlarmLevel.WARNING -> intArrayOf(0, 180, 0, 180)
        AlarmLevel.DANGER -> intArrayOf(0, 255, 0, 255, 0, 255)
        AlarmLevel.CONNECTION_LOST -> intArrayOf(0, 200, 0, 200, 0, 200)
    }

    /** How often the phone plays [level]'s pattern for one alert. */
    fun repeats(level: AlarmLevel): Int = if (level == AlarmLevel.DANGER) DANGER_REPEATS else 1

    /** [timings] and [amplitudes] played [times] times with [REPEAT_GAP_MS] between the plays (the first delay of the next play is replaced by the gap). */
    fun repeated(timings: LongArray, amplitudes: IntArray, times: Int): Pair<LongArray, IntArray> {
        if (times <= 1 || timings.isEmpty()) return timings to amplitudes
        val t = ArrayList<Long>(timings.size * times)
        val a = ArrayList<Int>(timings.size * times)
        repeat(times) { i ->
            for (k in timings.indices) {
                t += if (i > 0 && k == 0) REPEAT_GAP_MS else timings[k]
                a += amplitudes[k]
            }
        }
        return t.toLongArray() to a.toIntArray()
    }
}
