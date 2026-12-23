package app.fieldtick.detector

import java.time.LocalDateTime

/**
 * A typed command. [requires] lists the capabilities that must all be advertised; otherwise
 * [DetectorConnection.execute] throws [UnsupportedCapabilityException] without touching the link.
 * [bulk] commands hold the link for seconds (spectrum, directory reads): polling pauses meanwhile, so
 * the session excludes their duration from the no-data watchdog (today's `DeviceSession.pausedMsSince`).
 */
sealed class DetectorCommand<R>(val requires: Set<Capability>, val bulk: Boolean = false) {
    val name: String get() = javaClass.simpleName

    data object LocatorBeep : DetectorCommand<Unit>(setOf(Capability.LOCATOR_BEEP))
    data class SyncTime(val localTime: LocalDateTime) : DetectorCommand<Unit>(setOf(Capability.TIME_SYNC))
    data object ResetDose : DetectorCommand<Unit>(setOf(Capability.DOSE_RESET))
    data object ResetSpectrum : DetectorCommand<Unit>(setOf(Capability.SPECTRUM_RESET))
    data class ReadSpectrum(val accumulated: Boolean = false) : DetectorCommand<DetectorSpectrum>(
        if (accumulated) setOf(Capability.SPECTRUM, Capability.SPECTRUM_ACCUMULATED) else setOf(Capability.SPECTRUM),
        bulk = true,
    )
    data class SetSoundEnabled(val on: Boolean) : DetectorCommand<Unit>(setOf(Capability.SOUND_CONTROL))
    data class SetVibrationEnabled(val on: Boolean) : DetectorCommand<Unit>(setOf(Capability.VIBRATION_CONTROL))
    data class SetAlertSources(val sound: Set<AlertSource>?, val vibration: Set<AlertSource>?) :
        DetectorCommand<Unit>(setOf(Capability.ALERT_SOURCES))
    data class SetDisplay(val brightness: Int? = null, val autoOffS: Int? = null) : DetectorCommand<Unit>(setOf(Capability.DISPLAY_CONTROL))
    data object ReadDeviceAlarms : DetectorCommand<DeviceAlarmSettings>(setOf(Capability.DEVICE_ALARM_LEVELS))
    /** Writes the non-null fields; returns the settings as read back. */
    data class WriteDeviceAlarms(val settings: DeviceAlarmSettings) : DetectorCommand<DeviceAlarmSettings>(setOf(Capability.DEVICE_ALARM_LEVELS))

    /** Everything for the "Detector details" screen. [experimental] adds undocumented raw reads. */
    data class ReadDiagnostics(val experimental: Boolean = false) : DetectorCommand<DetectorDiagnostics>(
        if (experimental) setOf(Capability.DIAGNOSTICS, Capability.EXPERIMENTAL_READS) else setOf(Capability.DIAGNOSTICS),
        bulk = true,
    )
    data object ReadFirmwareInfo : DetectorCommand<FirmwareInfo>(setOf(Capability.FIRMWARE_INFO))
    data object ReadRegisters : DetectorCommand<RegisterDirectory>(setOf(Capability.REGISTER_BROWSER), bulk = true)
    data object ReadConfigurationText : DetectorCommand<String>(setOf(Capability.RAW_CONFIG_TEXT), bulk = true)
    /** Calibration, thresholds and settings, for the before/after-firmware-update snapshot. */
    data object ReadSettingsSnapshot : DetectorCommand<DeviceSettingsSnapshot>(setOf(Capability.DIAGNOSTICS), bulk = true)

    /**
     * Writes the [keys] of [snapshot] back to the device (only values that differ from the device's
     * current ones; the driver owns the key format and write order). Keys in
     * [DeviceSettingsSnapshot.calibrationKeys] also need [Capability.CALIBRATION_WRITE]. Unknown or
     * non-restorable keys are reported in [RestoreReport.skipped], never thrown.
     */
    class RestoreSettings(val snapshot: DeviceSettingsSnapshot, val keys: Set<String>) : DetectorCommand<RestoreReport>(
        if (keys.any { it in snapshot.calibrationKeys }) setOf(Capability.SETTINGS_RESTORE, Capability.CALIBRATION_WRITE)
        else setOf(Capability.SETTINGS_RESTORE),
        bulk = true,
    ) {
        override fun toString() = "RestoreSettings(${keys.size} keys)"
    }

    companion object {
        /** One instance of every command, for the conformance kit's capability-honesty check. */
        fun samples(now: LocalDateTime = LocalDateTime.of(2026, 12, 23, 12, 0)): List<DetectorCommand<*>> = listOf(
            LocatorBeep, SyncTime(now), ResetDose, ResetSpectrum, ReadSpectrum(false), ReadSpectrum(true),
            SetSoundEnabled(false), SetVibrationEnabled(true),
            SetAlertSources(setOf(AlertSource.DOSE_RATE_ALARM_1), setOf(AlertSource.DOSE_RATE_ALARM_1)),
            SetDisplay(brightness = 5), ReadDeviceAlarms, WriteDeviceAlarms(DeviceAlarmSettings(doseRateLevelsMicroSvH = listOf(1.0, 10.0))),
            ReadDiagnostics(false), ReadDiagnostics(true), ReadFirmwareInfo, ReadRegisters, ReadConfigurationText,
            ReadSettingsSnapshot,
            RestoreSettings(SAMPLE_SNAPSHOT, setOf("sample.setting")),
            RestoreSettings(SAMPLE_SNAPSHOT, setOf("sample.calibration")),
        )

        private val SAMPLE_SNAPSHOT = DeviceSettingsSnapshot(
            DetectorIdentity("sample", "Sample", "S-1", "S-1", emptyList(), storageKey = "sample:S-1"), 0L,
            mapOf("sample.setting" to "1", "sample.calibration" to "0"),
            restorableKeys = setOf("sample.setting"), calibrationKeys = setOf("sample.calibration"),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Errors. Drivers translate their protocol exceptions into these; nothing else may escape.
// ---------------------------------------------------------------------------------------------

open class DetectorException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** The command needs a capability this detector doesn't advertise. The link is untouched. */
class UnsupportedCapabilityException(val command: String, val missing: Set<Capability>) :
    DetectorException("$command needs ${missing.joinToString()}")

/** Used before the handshake or after close. */
class DetectorStateException(message: String) : DetectorException(message)

/** The link is gone; discard the connection and reconnect. */
class DetectorLinkLostException(message: String, cause: Throwable? = null) : DetectorException(message, cause)

/** No (complete) reply in time. The connection may recover; repeated timeouts → reconnect. */
class DetectorTimeoutException(message: String, cause: Throwable? = null) : DetectorException(message, cause)

/** The device answered "no" (bad retcode, unsupported on this firmware). */
open class DetectorRejectedException(message: String, cause: Throwable? = null) : DetectorException(message, cause)

/**
 * The negotiated ATT MTU is below what the device needs ([GattProfile.minimumMtu]); the device
 * would stay silent, so the connection fails at once with this instead of timing out. Not worth
 * retrying on the same phone: the UI should say the phone's Bluetooth stack can't do it.
 */
class MtuTooSmallException(val profileName: String, val required: Int, val actual: Int) :
    DetectorRejectedException("$profileName needs an MTU of at least $required, the link negotiated $actual")

/** Malformed/unexpected data. Resynchronise; reconnect if it repeats. */
class DetectorProtocolException(message: String, cause: Throwable? = null) : DetectorException(message, cause)

/** Firmware too old/new for this driver. */
class UnsupportedFirmwareException(message: String) : DetectorException(message)
