package app.fieldtick.detector

import app.fieldtick.model.Clock

/**
 * What a connection streams. Every event carries receive-side times stamped by the driver with the
 * [Clock] of its [DriverEnvironment]: `elapsedMs` (monotonic) and `nowMs` (epoch UTC).
 */
sealed interface DetectorEvent {
    val elapsedMs: Long
    val wallMs: Long

    /**
     * A live reading. Fields the device doesn't provide are null and must match [Capabilities]:
     * no [Capability.DOSE_RATE] → [doseRateMicroSvH] is null; no [Capability.INTERVAL_COUNTS] →
     * [counts] is null, and so on (checked by the conformance kit).
     *
     * Successive readings have strictly increasing [elapsedMs].
     */
    data class Reading(
        override val elapsedMs: Long,
        override val wallMs: Long,
        val cps: Double?,
        /** Relative 1σ error of [cps], percent; null = derive from counting statistics. */
        val cpsErrPct: Double? = null,
        val doseRateMicroSvH: Double? = null,
        val doseRateErrPct: Double? = null,
        /** Exact counts in the [intervalMs] ending at this reading. */
        val counts: Long? = null,
        val intervalMs: Long? = null,
        /** True if [cps] is smoothed by the device (RadiaCode CPS_FILTER). */
        val deviceFiltered: Boolean = false,
        /**
         * Where the *detector* says this reading was taken (its own GPS, e.g. Safecast bGeigie);
         * null for devices without GPS or without a valid fix. Requires [Capability.DEVICE_POSITION].
         * The phone's own location is attached by the app, not here.
         */
        val position: DevicePosition? = null,
        /**
         * Recorded by the detector while no app was reading it and replayed after a reconnect (RadiaCode DATA_BUF
         * history). Past data: it is recorded and counted into the session dose, but never treated as live (no
         * freshness, alarms or audio). [elapsedMs]/[wallMs] are when it was measured. Backfilled readings come first
         * in a stream, oldest first, all older than the stream's live readings.
         */
        val backfilled: Boolean = false,
    ) : DetectorEvent

    /** Raw pulses: offsets (ns) from the start of the [intervalMs] window ending at [elapsedMs]. */
    class Pulses(
        override val elapsedMs: Long,
        override val wallMs: Long,
        val intervalMs: Long,
        val offsetsNs: LongArray,
    ) : DetectorEvent

    /** Slowly changing device state (RadiaCode "rare data"). Null = not in this update. */
    data class Status(
        override val elapsedMs: Long,
        override val wallMs: Long,
        val batteryPct: Int? = null,
        val charging: Boolean? = null,
        val temperatureC: Double? = null,
        /** The device's own accumulated dose since its last dose reset, µSv. */
        val accumulatedDoseMicroSv: Double? = null,
    ) : DetectorEvent

    /** An alarm the detector raised itself. */
    data class DeviceAlarm(
        override val elapsedMs: Long,
        override val wallMs: Long,
        val kind: DeviceAlarmKind,
        /** 1 = first level, 2 = second, [OUT_OF_SCALE] = off scale; 0 for kinds without levels. */
        val level: Int,
        /** Triggering value in app units (µSv/h, µSv, cps), if carried. */
        val value: Double? = null,
        val vendorCode: Int,
    ) : DetectorEvent {
        companion object { const val OUT_OF_SCALE = 3 }
    }

    /** A non-alarm device event. */
    data class DeviceNotice(
        override val elapsedMs: Long,
        override val wallMs: Long,
        val kind: NoticeKind,
        val vendorCode: Int,
        val text: String? = null,
    ) : DetectorEvent

    /**
     * The user turned the detector off from the app ([DetectorCommand.PowerOff]). Emitted once, as
     * the last event: the stream then **completes normally** instead of failing with
     * [DetectorLinkLostException]. The session must disarm its no-data watchdog and "connection
     * lost" alarm for this link, must not auto-reconnect, and should disconnect the transport. The
     * detector can only be switched on again with its own button.
     */
    data class PoweredOffByUser(
        override val elapsedMs: Long,
        override val wallMs: Long,
        /** The detector acknowledged the command before the link dropped (false: it went silent first). */
        val acknowledged: Boolean,
    ) : DetectorEvent

    /** Link/decoder health, for diagnostics and the data watchdog; never an alarm by itself. */
    data class LinkDiagnostic(
        override val elapsedMs: Long,
        override val wallMs: Long,
        val kind: LinkDiagnosticKind,
        val message: String,
        /** Cumulative decoded record counts by record type (RadiaCode diagnostics). */
        val recordCounts: Map<String, Int> = emptyMap(),
    ) : DetectorEvent
}

/** A position fix reported by the detector itself (WGS-84). */
data class DevicePosition(
    val latitude: Double,
    val longitude: Double,
    /** Metres above sea level, if reported. */
    val altitudeM: Double? = null,
    /** Horizontal dilution of precision, as reported (unitless). */
    val hdop: Double? = null,
    val satellites: Int? = null,
    /** The device's own UTC time stamp of the fix/record, epoch ms, if reported. */
    val deviceTimeWallMs: Long? = null,
) {
    init {
        require(latitude.isFinite() && latitude in -90.0..90.0) { "latitude $latitude" }
        require(longitude.isFinite() && longitude in -180.0..180.0) { "longitude $longitude" }
    }
}

enum class DeviceAlarmKind { DOSE_RATE, DOSE, COUNT_RATE, TEMPERATURE_LOW, TEMPERATURE_HIGH, BATTERY, OTHER }

enum class NoticeKind {
    POWER_ON, POWER_OFF, LOW_BATTERY_SHUTDOWN, SETTINGS_CHANGED, DOSE_RESET, SPECTRUM_RESET,
    CHARGE_START, CHARGE_STOP, USER_EVENT, TEXT_MESSAGE, MEMORY_SNAPSHOT, OTHER,
}

enum class LinkDiagnosticKind {
    /** One poll/frame failed; the stream continues. */
    POLL_FAILED,
    /** A buffer was only partly decodable. */
    INCOMPLETE_BUFFER,
    /** Bytes were dropped by the framer. */
    FRAME_DISCARDED,
    /** A backlog was discarded (e.g. stale records after connecting). */
    BACKLOG_DISCARDED,
    INFO,
}
