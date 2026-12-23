package app.fieldtick.detector

/** One firmware component as the device reports it (application, boot loader, radio …). */
data class FirmwareComponent(
    /** Stable key: "application", "bootloader", "ble", … */
    val id: String,
    val version: String,
    /** Build date/time or hash as reported, verbatim. */
    val build: String? = null,
)

/**
 * Who the connected detector is. Produced by the handshake; persisted (Phase 2) as the "last
 * device" and attached to sessions, spectra, rock measurements and exports.
 */
data class DetectorIdentity(
    val driverId: String,
    val vendor: String,
    /** Marketing model, e.g. "RC-110". */
    val model: String,
    /** Vendor serial, e.g. "RC-110-000001". */
    val serial: String,
    val firmware: List<FirmwareComponent>,
    val hardwareRevision: String? = null,
    /** True for simulators/demo devices: never mix their data with a real unit's. */
    val simulated: Boolean = false,
    /**
     * Key for per-device persisted data (background, background spectra, device memory).
     * Unique across drivers; see [DetectorDriver.storageKey].
     */
    val storageKey: String,
    /** Vendor extras worth showing (e.g. "hardware serial"). Keys are stable ids. */
    val extra: Map<String, String> = emptyMap(),
) {
    /** The application firmware (or the first component). */
    val applicationFirmware: FirmwareComponent? get() = firmware.firstOrNull { it.id == FW_APPLICATION } ?: firmware.firstOrNull()

    companion object {
        const val FW_APPLICATION = "application"
        const val FW_BOOTLOADER = "bootloader"
    }
}

/** Detector physics relevant to signal processing, thresholds and spectrum display. */
data class DetectorProfile(
    /** Cs-137 sensitivity, cps per µSv/h. Used for σ statistics, derived dose rate and comparisons. */
    val cpsPerMicroSvH: Double,
    /** Scintillator / tube, e.g. "CsI(Tl)", "GAGG(Ce)", "SBM-20". */
    val sensor: String? = null,
    val sensorVolumeCm3: Double? = null,
    /** Spectrum channels; null when the device has no spectrometer. */
    val channels: Int? = null,
    /** Usable energy range, keV. */
    val energyRangeKeV: ClosedFloatingPointRange<Double>? = null,
    /** Relative FWHM at 662 keV (0.084 = 8.4 %), for peak windows; null = unknown. */
    val resolutionAt662: Double? = null,
    /** Where these numbers come from (datasheet, measured, guessed). */
    val source: String = "",
) {
    init { require(cpsPerMicroSvH.isFinite() && cpsPerMicroSvH > 0) { "sensitivity must be > 0" } }

    /** The engine's existing profile type ([app.fieldtick.model.DetectorProfile]). */
    fun toModelProfile(identity: DetectorIdentity): app.fieldtick.model.DetectorProfile =
        app.fieldtick.model.DetectorProfile(identity.model, identity.storageKey, cpsPerMicroSvH)
}

/** Everything a driver may support. UI and engine gate features on these, never on the driver id. */
enum class Capability {
    // --- streamed data
    /** Count rate in [DetectorEvent.Reading.cps]. */
    LIVE_COUNT_RATE,
    /** Device-computed dose rate in [DetectorEvent.Reading.doseRateMicroSvH] (else the app derives it). */
    DOSE_RATE,
    /** The device reports its own relative errors (else the app derives Poisson errors). */
    DEVICE_UNCERTAINTY,
    /** Exact counts per interval ([DetectorEvent.Reading.counts]); enables exact ticks. */
    INTERVAL_COUNTS,
    /** Individual pulse timestamps ([DetectorEvent.Pulses]). */
    PULSE_EVENTS,
    ACCUMULATED_DOSE,
    BATTERY,
    CHARGING_STATE,
    TEMPERATURE,
    /** The device raises its own alarms ([DetectorEvent.DeviceAlarm]). */
    DEVICE_ALARM_EVENTS,

    // --- commands
    SPECTRUM,
    SPECTRUM_ACCUMULATED,
    SPECTRUM_RESET,
    DOSE_RESET,
    /** Read/write the detector's own alarm thresholds. */
    DEVICE_ALARM_LEVELS,
    SOUND_CONTROL,
    VIBRATION_CONTROL,
    /** Per-event sound/vibration sources (e.g. clicks off, alarms on). */
    ALERT_SOURCES,
    DISPLAY_CONTROL,
    LOCATOR_BEEP,
    TIME_SYNC,

    // --- information
    DIAGNOSTICS,
    FIRMWARE_INFO,
    /** In-app firmware update ([DetectorConnection.firmwareManager]). No driver implements it yet. */
    FIRMWARE_UPDATE,
    REGISTER_BROWSER,
    RAW_CONFIG_TEXT,
    /** Undocumented raw reads, only on explicit user request. */
    EXPERIMENTAL_READS,
    RSSI,
}

data class SpectrumInfo(
    val channels: Int,
    /** Polynomial degree of the energy calibration (RadiaCode: 2). */
    val calibrationDegree: Int = 2,
)

data class DisplaySpec(
    val brightnessLevels: IntRange? = null,
    val autoOffChoicesS: List<Int> = emptyList(),
)

/** Which [Capability]s a connected detector offers, plus their parameters. */
data class Capabilities(
    val supported: Set<Capability>,
    /** Typical interval between [DetectorEvent.Reading]s, ms (RadiaCode 500). */
    val nominalReadingIntervalMs: Long,
    val spectrum: SpectrumInfo? = null,
    val display: DisplaySpec? = null,
    /** Number of device alarm levels per quantity (RadiaCode 2). */
    val deviceAlarmLevels: Int = 0,
    /** Alert sources the device can switch, for [DetectorCommand.SetAlertSources]. */
    val alertSources: Set<AlertSource> = emptySet(),
    /**
     * The subset of [supported] that rests on unconfirmed protocol knowledge. Only offered after the
     * user opted in ([DriverEnvironment.experimentalFeatures]); the UI shows an "experimental" badge.
     */
    val experimental: Set<Capability> = emptySet(),
) {
    operator fun contains(c: Capability): Boolean = c in supported
    fun supports(command: DetectorCommand<*>): Boolean = supported.containsAll(command.requires)
    fun isExperimental(c: Capability): Boolean = c in experimental
    /** True if [command] needs an experimental capability. */
    fun isExperimental(command: DetectorCommand<*>): Boolean = command.requires.any { it in experimental }

    init {
        require(nominalReadingIntervalMs > 0) { "nominal interval must be > 0" }
        require((Capability.SPECTRUM in supported) == (spectrum != null)) { "SPECTRUM capability and spectrum info must agree" }
        require(supported.containsAll(experimental)) { "experimental capabilities must be supported: ${experimental - supported}" }
    }
}

/** Device events that can beep/vibrate on the detector itself. */
enum class AlertSource { BUTTONS, CLICKS, DOSE_RATE_ALARM_1, DOSE_RATE_ALARM_2, DOSE_RATE_OUT_OF_SCALE, DOSE_ALARM_1, DOSE_ALARM_2, DOSE_OUT_OF_SCALE }

/**
 * A spectrum with a polynomial energy calibration `E(ch) = Σ cᵢ·chⁱ` keV. Devices whose energy
 * axis is not polynomial may add [energyTableKeV], the energy of every channel; [energyKeV] then
 * interpolates it, and [calibration] remains the best polynomial approximation.
 */
class DetectorSpectrum(
    val counts: LongArray,
    val durationS: Long,
    val calibration: List<Double>,
    val accumulated: Boolean,
    val energyTableKeV: DoubleArray? = null,
) {
    init { require(energyTableKeV == null || energyTableKeV.size == counts.size) { "energy table must have one entry per channel" } }

    val channels: Int get() = counts.size
    val totalCounts: Long get() = counts.sum()
    fun energyKeV(channel: Double): Double {
        val t = energyTableKeV
        if (t != null && t.size >= 2) {
            val i = channel.toInt().coerceIn(0, t.size - 2)
            return t[i] + (t[i + 1] - t[i]) * (channel - i)
        }
        var e = 0.0
        var p = 1.0
        for (c in calibration) { e += c * p; p *= channel }
        return e
    }
}

/**
 * The detector's own alarm configuration. Null fields = unknown (read) / leave unchanged (write).
 * A level of [DEVICE_CHOSEN_LEVEL] means the device derives the threshold itself (Raysid "Dynamic").
 */
data class DeviceAlarmSettings(
    val doseRateLevelsMicroSvH: List<Double>? = null,
    val countRateLevelsCps: List<Double>? = null,
    val doseLevelsMicroSv: List<Double>? = null,
    val soundOn: Boolean? = null,
    val vibrationOn: Boolean? = null,
    val soundSources: Set<AlertSource>? = null,
    val vibrationSources: Set<AlertSource>? = null,
    /** Count-rate alarm switched on, for devices with a separate on/off per quantity. */
    val countRateAlarmOn: Boolean? = null,
    /** Dose-rate alarm switched on, for devices with a separate on/off per quantity. */
    val doseRateAlarmOn: Boolean? = null,
) {
    companion object {
        const val DEVICE_CHOSEN_LEVEL = 0.0
    }
}
