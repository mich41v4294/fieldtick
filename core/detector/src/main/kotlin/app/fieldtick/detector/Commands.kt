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

    // ---- settings writes. Every write is read back; a value the device didn't keep throws
    // ---- [SettingVerifyException], a "no" from the device [DetectorRejectedException], an invalid
    // ---- argument [IllegalArgumentException] (then nothing was sent).

    data class SetSoundEnabled(val on: Boolean) : DetectorCommand<Unit>(setOf(Capability.SOUND_CONTROL))
    data class SetVibrationEnabled(val on: Boolean) : DetectorCommand<Unit>(setOf(Capability.VIBRATION_CONTROL))
    /** Which events beep / vibrate (BUTTONS = button sounds, CLICKS = per-particle clicks). Null = unchanged. */
    data class SetAlertSources(val sound: Set<AlertSource>?, val vibration: Set<AlertSource>?) :
        DetectorCommand<Unit>(setOf(Capability.ALERT_SOURCES))

    /**
     * Display settings; null = unchanged. Values must be in [Capabilities.display]: [brightness] in
     * `brightnessLevels`, [autoOffS] in `autoOffChoicesS`, [orientation] in `orientations`.
     * [on] / [backlightOn] switch the screen / backlight *now* (live state, not stored settings;
     * the device's own auto-off still applies), only when `screenSwitch` / `backlightSwitch`.
     */
    data class SetDisplay(
        val brightness: Int? = null,
        val autoOffS: Int? = null,
        val on: Boolean? = null,
        val backlightOn: Boolean? = null,
        val orientation: DisplayOrientation? = null,
    ) : DetectorCommand<Unit>(setOf(Capability.DISPLAY_CONTROL))

    data object ReadDeviceAlarms : DetectorCommand<DeviceAlarmSettings>(setOf(Capability.DEVICE_ALARM_LEVELS))

    /**
     * Writes the non-null fields (only registers that differ); returns the settings as read back.
     * Levels are validated against [Capabilities.deviceAlarms] and level 1 ≤ level 2 (checked on the
     * merged result, so editing one level can't cross the other).
     */
    data class WriteDeviceAlarms(val settings: DeviceAlarmSettings) : DetectorCommand<DeviceAlarmSettings>(setOf(Capability.DEVICE_ALARM_LEVELS))

    /** Units on the detector's own screen; null = unchanged. Alarm levels are not rescaled. */
    data class SetDeviceUnits(val dose: DoseUnit? = null, val countRate: CountRateUnit? = null) :
        DetectorCommand<Unit>(setOf(Capability.DEVICE_UNITS))

    /** Menu language, one of [Capabilities.deviceLanguages] (BCP-47, e.g. "en"). */
    data class SetDeviceLanguage(val language: String) : DetectorCommand<Unit>(setOf(Capability.DEVICE_LANGUAGE))

    // ---- settings backup ------------------------------------------------------------------------

    /** Every setting the driver understands, typed, plus read-only vendor values. */
    data object ReadDeviceSettings : DetectorCommand<DetectorSettings>(setOf(Capability.SETTINGS_BACKUP))

    /**
     * Writes [snapshot]'s values of the [include]d groups back, **only the ones that differ**, in a
     * safe order (alarm levels → alert sources → enables → display → units), reads everything back
     * and reports per field. A field that can't be written (invalid in the snapshot, unsupported,
     * rejected) is reported, not thrown; only link loss/timeouts abort the restore.
     *
     * The energy calibration is **never** restored unless [includeCalibration] *and*
     * [confirmCalibration] are set, the detector advertises [Capability.ENERGY_CALIBRATION_WRITE],
     * and the snapshot was taken on the same unit (model + serial). A wrong calibration silently
     * shifts every peak and isotope identification until the detector is recalibrated, which is why
     * the UI must explain this before setting the flag.
     */
    data class RestoreSettings(
        val snapshot: DeviceSettingsSnapshot,
        val include: Set<SettingGroup> = SettingGroup.RESTORABLE,
        val includeCalibration: Boolean = false,
        val confirmCalibration: Boolean = false,
    ) : DetectorCommand<RestoreReport>(
        if (includeCalibration) setOf(Capability.SETTINGS_BACKUP, Capability.ENERGY_CALIBRATION_WRITE) else setOf(Capability.SETTINGS_BACKUP),
        bulk = true,
    ), ConfirmableCommand {
        override val needsConfirmation: Boolean get() = includeCalibration
        override val confirmed: Boolean get() = confirmCalibration
        /** The groups actually restored. */
        val effectiveGroups: Set<SettingGroup> get() = (include - SettingGroup.CALIBRATION - SettingGroup.STATE - SettingGroup.VENDOR) +
            (if (includeCalibration) setOf(SettingGroup.CALIBRATION) else emptySet())
    }

    // ---- power & developer ------------------------------------------------------------------------

    /**
     * Turns the detector **off**. Needs [confirm] = true (else [ConfirmationRequiredException],
     * nothing sent). The link drops right after; the driver treats that as success, emits
     * [DetectorEvent.PoweredOffByUser] and completes the event stream normally, and every later
     * command fails with [DetectorStateException]. Turning a detector *on* remotely is not possible
     * (its radio is off), so the UI must say so before confirming.
     */
    data class PowerOff(val confirm: Boolean = false) : DetectorCommand<PowerOffResult>(setOf(Capability.POWER_OFF)), ConfirmableCommand {
        override val needsConfirmation: Boolean get() = true
        override val confirmed: Boolean get() = confirm
    }

    /**
     * Developer tool: writes one raw register and reads it back. Needs [confirm] = true. The driver
     * refuses (IllegalArgumentException, nothing sent) anything outside its allow-list: action and
     * system registers, measurement outputs, calibration, link-critical registers, addresses the
     * device's own register directory doesn't list, and values that don't fit the register.
     */
    data class WriteRegister(val address: Long, val value: Long, val confirm: Boolean = false) :
        DetectorCommand<RegisterWriteResult>(setOf(Capability.REGISTER_WRITE), bulk = true), ConfirmableCommand {
        override val needsConfirmation: Boolean get() = true
        override val confirmed: Boolean get() = confirm
    }

    // ---- information ------------------------------------------------------------------------------

    /** Everything for the "Detector details" screen. [experimental] adds undocumented raw reads. */
    data class ReadDiagnostics(val experimental: Boolean = false) : DetectorCommand<DetectorDiagnostics>(
        if (experimental) setOf(Capability.DIAGNOSTICS, Capability.EXPERIMENTAL_READS) else setOf(Capability.DIAGNOSTICS),
        bulk = true,
    )
    data object ReadFirmwareInfo : DetectorCommand<FirmwareInfo>(setOf(Capability.FIRMWARE_INFO))
    data object ReadRegisters : DetectorCommand<RegisterDirectory>(setOf(Capability.REGISTER_BROWSER), bulk = true)
    data object ReadConfigurationText : DetectorCommand<String>(setOf(Capability.RAW_CONFIG_TEXT), bulk = true)
    /**
     * The settings as a [DeviceSettingsSnapshot] (identity + canonical [SettingKeys] values), for the
     * before/after-firmware-update comparison and backup files. Drivers without [Capability.SETTINGS_BACKUP]
     * return what they can read (possibly nothing); with it, `values == ReadDeviceSettings.toValues()`.
     */
    data object ReadSettingsSnapshot : DetectorCommand<DeviceSettingsSnapshot>(setOf(Capability.DIAGNOSTICS), bulk = true)

    companion object {
        private val SAMPLE_IDENTITY = DetectorIdentity("sample", "", "", "", emptyList(), storageKey = "sample")

        /**
         * One harmless instance of every command, for the conformance kit's capability-honesty check
         * (all must succeed when advertised). Destructive ones are in [destructiveSamples].
         */
        fun samples(now: LocalDateTime = LocalDateTime.of(2026, 12, 23, 12, 0)): List<DetectorCommand<*>> = listOf(
            LocatorBeep, SyncTime(now), ResetDose, ResetSpectrum, ReadSpectrum(false), ReadSpectrum(true),
            SetSoundEnabled(false), SetVibrationEnabled(true),
            SetAlertSources(setOf(AlertSource.DOSE_RATE_ALARM_1), setOf(AlertSource.DOSE_RATE_ALARM_1)),
            SetDisplay(brightness = 5), ReadDeviceAlarms, WriteDeviceAlarms(DeviceAlarmSettings(doseRateLevelsMicroSvH = listOf(1.0, 10.0))),
            SetDeviceUnits(dose = DoseUnit.SIEVERT), ReadDeviceSettings,
            RestoreSettings(DeviceSettingsSnapshot(SAMPLE_IDENTITY, 0, emptyMap())),
            ReadDiagnostics(false), ReadDiagnostics(true), ReadFirmwareInfo, ReadRegisters, ReadConfigurationText,
            ReadSettingsSnapshot,
        )

        /**
         * Commands that switch the detector off or write raw/calibration data, *unconfirmed*: when
         * advertised they must fail with [ConfirmationRequiredException] without touching the link,
         * otherwise with [UnsupportedCapabilityException].
         */
        fun destructiveSamples(): List<DetectorCommand<*>> = listOf(
            PowerOff(confirm = false),
            WriteRegister(0x0511, 5, confirm = false),
            RestoreSettings(DeviceSettingsSnapshot(SAMPLE_IDENTITY, 0, emptyMap()), includeCalibration = true, confirmCalibration = false),
        )
    }
}

/** A command that must be explicitly confirmed by the user; checked before anything is sent. */
interface ConfirmableCommand {
    val needsConfirmation: Boolean
    val confirmed: Boolean
}

/** Result of [DetectorCommand.PowerOff]. */
data class PowerOffResult(
    /** The detector replied before going silent (some units drop the link before replying). */
    val acknowledged: Boolean,
)

/** Result of [DetectorCommand.WriteRegister]. Raw values are the u32 as on the wire. */
data class RegisterWriteResult(
    val address: Long,
    val name: String,
    val sizeBytes: Int,
    val before: Long?,
    val written: Long,
    val readBack: Long?,
    /** Read-back equals the written value (compared on the register's declared size). */
    val verified: Boolean,
)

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

/** A setting was accepted but reads back differently: the device didn't keep it. */
class SettingVerifyException(val setting: String, val expected: String, val actual: String?) :
    DetectorRejectedException("$setting: wrote $expected, reads back ${actual ?: "nothing"}")

/** A [ConfirmableCommand] without confirmation. Nothing was sent. */
class ConfirmationRequiredException(command: String) : DetectorException("$command needs explicit confirmation")

/** Malformed/unexpected data. Resynchronise; reconnect if it repeats. */
class DetectorProtocolException(message: String, cause: Throwable? = null) : DetectorException(message, cause)

/** Firmware too old/new for this driver. */
class UnsupportedFirmwareException(message: String) : DetectorException(message)
