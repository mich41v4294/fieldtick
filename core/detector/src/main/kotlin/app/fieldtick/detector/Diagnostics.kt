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
 * Restore with [DetectorCommand.RestoreSettings]; store/share with [toJson] / [fromJson] (the only
 * file format; [parse] also reads the pre-v1 text snapshots of early hand-off builds).
 */
data class DeviceSettingsSnapshot(
    val identity: DetectorIdentity,
    val takenAtWallMs: Long,
    /** id → value, in display order. */
    val values: Map<String, String>,
) {
    /** Changes from this snapshot to [after] (id → old/new; null = absent). */
    fun diff(after: DeviceSettingsSnapshot): Map<String, Pair<String?, String?>> =
        (values.keys + after.values.keys).filter { !SettingsRestore.sameValue(it, values[it], after.values[it]) }
            .associateWith { values[it] to after.values[it] }

    val settings: DetectorSettings get() = DetectorSettings.fromValues(values)

    /** Keys a plain [DetectorCommand.RestoreSettings] writes back (groups in [SettingGroup.RESTORABLE]). */
    val restorableKeys: Set<String> get() = values.keys.filterTo(LinkedHashSet()) { SettingKeys.groupOf(it) in SettingGroup.RESTORABLE }

    /** Energy-calibration keys: restored only with `includeCalibration` + confirmation, same unit only. */
    val calibrationKeys: Set<String> get() = values.keys.filterTo(LinkedHashSet()) { SettingKeys.groupOf(it) == SettingGroup.CALIBRATION }

    /** JSON backup file ([SettingsJson]). Leave the serial out when sharing publicly. */
    fun toJson(includeSerial: Boolean = true): String = SettingsJson.encode(this, includeSerial)

    companion object {
        /** Parses [toJson] output; IllegalArgumentException if it isn't a settings file. */
        fun fromJson(text: String): DeviceSettingsSnapshot = SettingsJson.decode(text)

        /**
         * A settings file in any format FieldTick ever wrote: JSON v1, or the plain-text snapshot of the first
         * hand-off builds (`FieldTick detector settings snapshot`, `reg.<REGISTER>` keys). Text snapshots only
         * carry vendor (`reg.`) values, which are compared but never restored. Null when it is neither.
         */
        fun parse(text: String): DeviceSettingsSnapshot? =
            runCatching { fromJson(text) }.getOrNull() ?: LegacySnapshotText.parse(text)
    }
}

/**
 * Reader of the pre-v1 text snapshots (written only by the first vendor-app hand-off builds into
 * `files/device-snapshots/` as `.txt`). Kept for pending hand-offs and backups that still hold one.
 */
internal object LegacySnapshotText {
    const val HEADER = "FieldTick detector settings snapshot"
    private const val RAW = "raw:"
    private val META = setOf("driver", "vendor", "model", "serial", "storageKey", "takenAtWallMs", "restorable", "calibration")

    fun parse(text: String): DeviceSettingsSnapshot? {
        val lines = text.lineSequence().map { it.trimEnd() }.filter { it.isNotEmpty() }.toList()
        if (lines.firstOrNull() != HEADER) return null
        val meta = HashMap<String, String>()
        val values = LinkedHashMap<String, String>()
        val firmware = ArrayList<FirmwareComponent>()
        for (l in lines.drop(1)) {
            val i = l.indexOf('=')
            if (i <= 0) continue
            val k = l.substring(0, i)
            val v = l.substring(i + 1)
            when {
                k.startsWith(RAW) -> Unit
                k.startsWith("firmware.") -> {
                    val m = Regex("^(.*?)(?: \\((.*)\\))?$").find(v)
                    firmware += FirmwareComponent(k.removePrefix("firmware."), m?.groupValues?.get(1) ?: v, m?.groupValues?.get(2)?.ifEmpty { null })
                }
                k in META -> meta[k] = v
                // Old keys were register names; keep them as read-only vendor values.
                else -> values[if (k.startsWith(SettingKeys.VENDOR_PREFIX)) k else SettingKeys.VENDOR_PREFIX + k] = v
            }
        }
        val driver = meta["driver"] ?: return null
        val serial = meta["serial"] ?: return null
        val identity = DetectorIdentity(
            driverId = driver, vendor = meta["vendor"] ?: driver, model = meta["model"] ?: "", serial = serial,
            firmware = firmware, storageKey = meta["storageKey"] ?: serial,
        )
        return DeviceSettingsSnapshot(identity, meta["takenAtWallMs"]?.toLongOrNull() ?: 0L, values)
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

    // Audio-input diagnostics use the same key-based localization contract as other drivers.
    const val AUDIO_INPUT = "audio.input"
    const val AUDIO_PROFILE_KEY = "audio.profile_key"
    const val AUDIO_TUBE = "audio.tube"
    const val AUDIO_SAMPLE_RATE = "audio.sample_rate"
    const val AUDIO_THRESHOLD = "audio.threshold"
    const val AUDIO_NOISE = "audio.noise"
    const val AUDIO_POLARITY = "audio.polarity"
    const val AUDIO_DEAD_TIME = "audio.dead_time"
    const val AUDIO_LEVEL_PEAK = "audio.level_peak"
    const val AUDIO_LEVEL_RMS = "audio.level_rms"
    const val AUDIO_CLIPPED = "audio.clipped"
    const val AUDIO_FEEDBACK = "audio.feedback"
    const val AUDIO_REJECTS = "audio.rejects"
    const val AUDIO_TOTAL = "audio.total"
    const val AUDIO_BLOCKS = "audio.blocks"
    const val AUDIO_LOST_FRAMES = "audio.lost_frames"
    // Keep the historical doubled prefix: existing diagnostics and exports use this key.
    const val AUDIO_SOURCE = "audio.audio_source"
    const val AUDIO_REQUESTED_RATE = "audio.requested_rate"
    const val AUDIO_ACTUAL_RATE = "audio.actual_rate"
    const val AUDIO_DEVICE_RATES = "audio.device_rates"
    const val AUDIO_ENCODING = "audio.encoding"
}
