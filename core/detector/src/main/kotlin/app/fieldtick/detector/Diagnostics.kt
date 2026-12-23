package app.fieldtick.detector

/** Sections of the "Detector details" screen, in display order. */
enum class DiagnosticSectionId { IDENTITY, FIRMWARE, HARDWARE, LIVE, LINK, DATA_BUFFER, EXPERIMENTAL, OTHER }

/**
 * One row. [key] is a stable id the UI maps to a localised label (fallback: [label], English).
 * [raw] is the undecoded form (hex) when it differs from [value].
 */
data class DiagnosticEntry(
    val key: String,
    val label: String,
    val value: String,
    val raw: String? = null,
    val unit: String? = null,
    val note: String? = null,
    /** Personal/unique data (serials): left out of shared exports unless the user opts in. */
    val sensitive: Boolean = false,
    /** Stable id of a recurring [note] ([NoteKeys]) so the UI can localise it. */
    val noteKey: String? = null,
)

/** Recurring diagnostic notes the UI localises (fallback: the English note). */
object NoteKeys {
    const val MEANING_UNVERIFIED = "meaning_unverified"
    const val ENCODING_UNVERIFIED = "encoding_unverified"
    const val MANUFACTURER_SPEC = "manufacturer_spec"
    const val RAW_INDEX = "raw_index"
}

data class DiagnosticSection(val id: DiagnosticSectionId, val entries: List<DiagnosticEntry>)

/** A register as shown in the browser: address, type, raw hex and decoded value. */
data class RegisterRow(
    val address: String,
    val name: String,
    val type: String,
    val sizeBytes: Int,
    val rawHex: String?,
    val decoded: String,
    val valid: Boolean,
    val note: String? = null,
)

data class RegisterDirectory(
    /** "device" (from the detector's own directory) or "catalog" (built-in fallback). */
    val source: String,
    val rows: List<RegisterRow>,
    /** Directory lines the parser couldn't understand, verbatim. */
    val unparsedLines: List<String> = emptyList(),
)

/** Everything collected for the details screen. Failed reads end up in [errors], never thrown. */
data class DetectorDiagnostics(
    val identity: DetectorIdentity,
    val sections: List<DiagnosticSection>,
    val firmware: FirmwareInfo?,
    val registers: RegisterDirectory?,
    val configurationText: String?,
    val collectedAtWallMs: Long,
    /** "what: message" per failed read. */
    val errors: List<String> = emptyList(),
) {
    fun section(id: DiagnosticSectionId): DiagnosticSection? = sections.firstOrNull { it.id == id }
}

/**
 * Detector-side settings worth keeping across a firmware update (the vendor warns calibration and
 * thresholds may reset) and as a "backup detector settings" file: display, sound/vibration, alarm
 * levels, units, language, energy calibration and read-only vendor values. Values are canonical
 * strings under [SettingKeys] so any driver can fill it; [settings] is the typed view.
 * Restore with [DetectorCommand.RestoreSettings]; store/share with [toJson] / [fromJson].
 */
data class DeviceSettingsSnapshot(
    val identity: DetectorIdentity,
    val takenAtWallMs: Long,
    /** id → value, in display order. */
    val values: Map<String, String>,
) {
    /** Changes from this snapshot to [after] (id → old/new; null = absent). */
    fun diff(after: DeviceSettingsSnapshot): Map<String, Pair<String?, String?>> =
        (values.keys + after.values.keys).filter { values[it] != after.values[it] }
            .associateWith { values[it] to after.values[it] }

    val settings: DetectorSettings get() = DetectorSettings.fromValues(values)

    /** JSON backup file ([SettingsJson]). Leave the serial out when sharing publicly. */
    fun toJson(includeSerial: Boolean = true): String = SettingsJson.encode(this, includeSerial)

    /** Plain-text export (stored locally / shared before an update). */
    fun toText(includeSerial: Boolean = true): String = buildString {
        appendLine("FieldTick detector settings snapshot")
        appendLine("driver=${identity.driverId}")
        appendLine("model=${identity.model}")
        if (includeSerial) appendLine("serial=${identity.serial}")
        identity.firmware.forEach { appendLine("firmware.${it.id}=${it.version}${it.build?.let { b -> " ($b)" } ?: ""}") }
        appendLine("takenAtWallMs=$takenAtWallMs")
        values.forEach { (k, v) -> appendLine("$k=$v") }
    }

    companion object {
        /** Parses [toJson] output; IllegalArgumentException if it isn't a settings file. */
        fun fromJson(text: String): DeviceSettingsSnapshot = SettingsJson.decode(text)
    }
}

/** Stable keys of [DiagnosticEntry]s shared by drivers, so the UI can localise their labels. */
object DiagnosticKeys {
    const val VENDOR = "vendor"
    const val MODEL = "model"
    const val SERIAL = "serial"
    const val HARDWARE_SERIAL = "hardware_serial"
    const val DRIVER = "driver"
    const val SIMULATED = "simulated"
    const val FW_APPLICATION = "fw.application"
    const val FW_BOOTLOADER = "fw.bootloader"
    const val FW_OTA_POSSIBLE = "fw.ota_possible"
    const val FW_SIGNATURE = "fw.signature"
    const val FW_FILE = "fw.file"
    const val FW_ID_STRING = "fw.id_string"
    const val FW_BLUETOOTH = "fw.bluetooth"
    const val FW_IMAGE_INFO = "fw.image_info"
    const val FW_LATEST_KNOWN = "fw.latest_known"
    const val HW_PRODUCT_NAME = "hw.product_name"
    const val HW_TARGET_FILE = "hw.target_file"
    const val HW_USB_IDS = "hw.usb_ids"
    const val HW_MANUFACTURER = "hw.manufacturer"
    const val HW_TARGET_ID = "hw.target_id"
    const val HW_BOOT_SIGNATURE = "hw.boot_signature"
    const val HW_FLASH_SERIAL = "hw.flash_serial"
    const val HW_CONFIG_RAW = "hw.config_raw"
    const val HW_SENSOR = "hw.sensor"
    const val HW_SENSITIVITY = "hw.sensitivity"
    const val LIVE_TEMPERATURE = "live.temperature"
    const val LIVE_MCU_TEMPERATURE = "live.mcu_temperature"
    const val LIVE_MCU_VREF = "live.mcu_vref"
    const val LIVE_SIPM_BIAS = "live.sipm_bias"
    const val LIVE_BLE_TX_POWER = "live.ble_tx_power"
    const val LIVE_RSSI = "live.rssi"
    const val LIVE_STATUS_FLAGS = "live.status_flags"
    const val LIVE_TEXT_MESSAGE = "live.text_message"
    const val LINK_MTU = "link.mtu"
    const val LINK_EXCHANGE = "link.exchange"
    const val LINK_LAYOUTS = "link.layouts"
    const val LINK_SPEC_FORMAT = "link.spec_format"
    const val BUF_POLLS = "buf.polls"
    const val BUF_RECORDS = "buf.records"
    const val BUF_INCOMPLETE = "buf.incomplete"
    const val BUF_LAST_STOP = "buf.last_stop"
    const val EXP_FW_DESCRIPTOR = "exp.fw_descriptor"
}
