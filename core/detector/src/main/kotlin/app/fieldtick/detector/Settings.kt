package app.fieldtick.detector

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.math.BigDecimal

/**
 * Detector-side settings, vendor-neutral. A [DeviceSettingsSnapshot] stores them as canonical
 * strings under [SettingKeys]; [DetectorSettings] is the typed view. Drivers read and write the
 * keys they understand and ignore the rest.
 */
enum class SettingGroup {
    DISPLAY, SOUND, ALARMS, UNITS,
    /** Energy calibration: restored only on explicit, confirmed request (see [DetectorCommand.RestoreSettings]). */
    CALIBRATION,
    /** Live state (screen/backlight on now): shown and backed up, never restored. */
    STATE,
    /** Values with undocumented encodings (raw registers): shown, never written by restore. */
    VENDOR;

    companion object {
        /** What a plain "restore detector settings" writes. */
        val RESTORABLE: Set<SettingGroup> = setOf(DISPLAY, SOUND, ALARMS, UNITS)
    }
}

/** Stable snapshot keys and their canonical string forms. */
object SettingKeys {
    const val DISPLAY_BRIGHTNESS = "display.brightness"
    const val DISPLAY_AUTO_OFF_S = "display.auto_off_s"
    const val DISPLAY_ORIENTATION = "display.orientation"
    const val DISPLAY_ON = "display.on"
    const val DISPLAY_BACKLIGHT = "display.backlight"
    const val SOUND_ON = "sound.on"
    const val VIBRATION_ON = "vibration.on"
    const val SOUND_SOURCES = "sound.sources"
    const val VIBRATION_SOURCES = "vibration.sources"
    const val UNITS_DOSE = "units.dose"
    const val UNITS_COUNT_RATE = "units.count_rate"
    const val LANGUAGE = "device.language"
    /** Raw vendor values: `reg.<REGISTER_NAME>`. */
    const val VENDOR_PREFIX = "reg."

    /** Dose-rate alarm level [level] (1-based), µSv/h. */
    fun doseRateAlarm(level: Int) = "alarm.dose_rate.$level"
    /** Accumulated-dose alarm level [level], µSv. */
    fun doseAlarm(level: Int) = "alarm.dose.$level"
    /** Count-rate alarm level [level], cps. */
    fun countRateAlarm(level: Int) = "alarm.count_rate.$level"
    /** Energy calibration coefficient aᵢ of `E(ch) = Σ aᵢ·chⁱ` keV. */
    fun calibration(i: Int) = "calibration.a$i"

    fun groupOf(key: String): SettingGroup? = when {
        key.startsWith("display.") -> if (key == DISPLAY_ON || key == DISPLAY_BACKLIGHT) SettingGroup.STATE else SettingGroup.DISPLAY
        key.startsWith("sound.") || key.startsWith("vibration.") -> SettingGroup.SOUND
        key.startsWith("alarm.") -> SettingGroup.ALARMS
        key.startsWith("units.") || key == LANGUAGE -> SettingGroup.UNITS
        key.startsWith("calibration.") -> SettingGroup.CALIBRATION
        key.startsWith(VENDOR_PREFIX) -> SettingGroup.VENDOR
        else -> null
    }

    // ---- canonical forms ----------------------------------------------------------------------

    fun fmt(v: Double): String = BigDecimal(v.toString()).stripTrailingZeros().toPlainString()
    fun fmt(v: Boolean): String = v.toString()
    fun fmt(s: Set<AlertSource>): String = s.sortedBy { it.ordinal }.joinToString(",") { it.name }

    fun bool(s: String?): Boolean? = when (s?.trim()?.lowercase()) { "true", "1", "on" -> true; "false", "0", "off" -> false; else -> null }
    fun int(s: String?): Int? = s?.trim()?.toIntOrNull()
    fun double(s: String?): Double? = s?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
    fun sources(s: String?): Set<AlertSource>? {
        if (s == null) return null
        if (s.isBlank()) return emptySet()
        val out = LinkedHashSet<AlertSource>()
        for (t in s.split(',')) out += AlertSource.entries.firstOrNull { it.name == t.trim() } ?: return null
        return out
    }
    inline fun <reified E : Enum<E>> enum(s: String?): E? = enumValues<E>().firstOrNull { it.name == s?.trim() }

    /** True when [value] is a well-formed canonical value for [key] (range checks are the driver's). */
    fun isWellFormed(key: String, value: String): Boolean = when {
        key == DISPLAY_BRIGHTNESS || key == DISPLAY_AUTO_OFF_S -> int(value) != null
        key == DISPLAY_ORIENTATION -> enum<DisplayOrientation>(value) != null
        key == DISPLAY_ON || key == DISPLAY_BACKLIGHT || key == SOUND_ON || key == VIBRATION_ON -> bool(value) != null
        key == SOUND_SOURCES || key == VIBRATION_SOURCES -> sources(value) != null
        key == UNITS_DOSE -> enum<DoseUnit>(value) != null
        key == UNITS_COUNT_RATE -> enum<CountRateUnit>(value) != null
        key == LANGUAGE -> value.isNotBlank()
        key.startsWith("alarm.") || key.startsWith("calibration.") -> double(value) != null
        else -> true
    }
}

/**
 * Typed view of the detector's settings. Null = unknown / not supported (read) or unchanged
 * (patch). Alarm levels in app units (µSv/h, µSv, cps), index 0 = level 1.
 */
data class DetectorSettings(
    val displayBrightness: Int? = null,
    val displayAutoOffS: Int? = null,
    val displayOrientation: DisplayOrientation? = null,
    /** Live state: the screen is on now. */
    val displayOn: Boolean? = null,
    /** Live state: the backlight is on now. */
    val backlightOn: Boolean? = null,
    val soundOn: Boolean? = null,
    val vibrationOn: Boolean? = null,
    val soundSources: Set<AlertSource>? = null,
    val vibrationSources: Set<AlertSource>? = null,
    val doseRateAlarmsMicroSvH: List<Double>? = null,
    val doseAlarmsMicroSv: List<Double>? = null,
    val countRateAlarmsCps: List<Double>? = null,
    val doseUnit: DoseUnit? = null,
    val countRateUnit: CountRateUnit? = null,
    /** BCP-47 tag, e.g. "en". */
    val language: String? = null,
    /** a0, a1, a2 … of `E(ch) = Σ aᵢ·chⁱ` keV. */
    val energyCalibration: List<Double>? = null,
    /** Read-only values with undocumented encodings, `reg.<NAME>` → display text. */
    val vendorValues: Map<String, String> = emptyMap(),
) {
    /** Canonical snapshot values, in display order. */
    fun toValues(): LinkedHashMap<String, String> {
        val m = LinkedHashMap<String, String>()
        fun put(k: String, v: String?) { if (v != null) m[k] = v }
        put(SettingKeys.DISPLAY_BRIGHTNESS, displayBrightness?.toString())
        put(SettingKeys.DISPLAY_AUTO_OFF_S, displayAutoOffS?.toString())
        put(SettingKeys.DISPLAY_ORIENTATION, displayOrientation?.name)
        put(SettingKeys.DISPLAY_ON, displayOn?.let(SettingKeys::fmt))
        put(SettingKeys.DISPLAY_BACKLIGHT, backlightOn?.let(SettingKeys::fmt))
        put(SettingKeys.SOUND_ON, soundOn?.let(SettingKeys::fmt))
        put(SettingKeys.VIBRATION_ON, vibrationOn?.let(SettingKeys::fmt))
        put(SettingKeys.SOUND_SOURCES, soundSources?.let(SettingKeys::fmt))
        put(SettingKeys.VIBRATION_SOURCES, vibrationSources?.let(SettingKeys::fmt))
        doseRateAlarmsMicroSvH?.forEachIndexed { i, v -> put(SettingKeys.doseRateAlarm(i + 1), SettingKeys.fmt(v)) }
        doseAlarmsMicroSv?.forEachIndexed { i, v -> put(SettingKeys.doseAlarm(i + 1), SettingKeys.fmt(v)) }
        countRateAlarmsCps?.forEachIndexed { i, v -> put(SettingKeys.countRateAlarm(i + 1), SettingKeys.fmt(v)) }
        put(SettingKeys.UNITS_DOSE, doseUnit?.name)
        put(SettingKeys.UNITS_COUNT_RATE, countRateUnit?.name)
        put(SettingKeys.LANGUAGE, language)
        energyCalibration?.forEachIndexed { i, v -> put(SettingKeys.calibration(i), SettingKeys.fmt(v)) }
        vendorValues.forEach { (k, v) -> m[if (k.startsWith(SettingKeys.VENDOR_PREFIX)) k else SettingKeys.VENDOR_PREFIX + k] = v }
        return m
    }

    /** Device alarm settings part, for [DetectorCommand.ReadDeviceAlarms] callers. */
    fun alarms(): DeviceAlarmSettings = DeviceAlarmSettings(
        doseRateLevelsMicroSvH = doseRateAlarmsMicroSvH, countRateLevelsCps = countRateAlarmsCps, doseLevelsMicroSv = doseAlarmsMicroSv,
        soundOn = soundOn, vibrationOn = vibrationOn, soundSources = soundSources, vibrationSources = vibrationSources,
    )

    companion object {
        fun fromValues(v: Map<String, String>): DetectorSettings {
            fun levels(key: (Int) -> String): List<Double>? {
                val out = ArrayList<Double>()
                var i = 1
                while (true) { out += SettingKeys.double(v[key(i)]) ?: break; i++ }
                return out.takeIf { it.isNotEmpty() }
            }
            val cal = ArrayList<Double>()
            while (true) { cal += SettingKeys.double(v[SettingKeys.calibration(cal.size)]) ?: break }
            return DetectorSettings(
                displayBrightness = SettingKeys.int(v[SettingKeys.DISPLAY_BRIGHTNESS]),
                displayAutoOffS = SettingKeys.int(v[SettingKeys.DISPLAY_AUTO_OFF_S]),
                displayOrientation = SettingKeys.enum<DisplayOrientation>(v[SettingKeys.DISPLAY_ORIENTATION]),
                displayOn = SettingKeys.bool(v[SettingKeys.DISPLAY_ON]),
                backlightOn = SettingKeys.bool(v[SettingKeys.DISPLAY_BACKLIGHT]),
                soundOn = SettingKeys.bool(v[SettingKeys.SOUND_ON]),
                vibrationOn = SettingKeys.bool(v[SettingKeys.VIBRATION_ON]),
                soundSources = SettingKeys.sources(v[SettingKeys.SOUND_SOURCES]),
                vibrationSources = SettingKeys.sources(v[SettingKeys.VIBRATION_SOURCES]),
                doseRateAlarmsMicroSvH = levels(SettingKeys::doseRateAlarm),
                doseAlarmsMicroSv = levels(SettingKeys::doseAlarm),
                countRateAlarmsCps = levels(SettingKeys::countRateAlarm),
                doseUnit = SettingKeys.enum<DoseUnit>(v[SettingKeys.UNITS_DOSE]),
                countRateUnit = SettingKeys.enum<CountRateUnit>(v[SettingKeys.UNITS_COUNT_RATE]),
                language = v[SettingKeys.LANGUAGE]?.trim()?.ifEmpty { null },
                energyCalibration = cal.takeIf { it.isNotEmpty() },
                vendorValues = v.filterKeys { it.startsWith(SettingKeys.VENDOR_PREFIX) },
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Restore
// ---------------------------------------------------------------------------------------------

enum class RestoreAction { WRITE, UNCHANGED, SKIP }

/** One field of a restore preview: what is on the detector now and what the snapshot holds. */
data class PlannedField(
    val key: String,
    val group: SettingGroup,
    val current: String?,
    val target: String,
    val action: RestoreAction,
    /** Why a field is skipped (malformed, not supported by this detector, other unit's calibration). */
    val note: String? = null,
)

object SettingsRestore {
    /**
     * Per-field preview of restoring [snapshot] onto a detector whose settings are [current]
     * (from [DetectorCommand.ReadDeviceSettings]). Only keys of [groups] are considered; keys the
     * detector doesn't report are skipped as unsupported. Numbers compare numerically.
     */
    fun plan(current: Map<String, String>, snapshot: Map<String, String>, groups: Set<SettingGroup>): List<PlannedField> =
        snapshot.mapNotNull { (key, target) ->
            val group = SettingKeys.groupOf(key) ?: return@mapNotNull null
            if (group !in groups || group == SettingGroup.STATE || group == SettingGroup.VENDOR) return@mapNotNull null
            val now = current[key]
            when {
                !SettingKeys.isWellFormed(key, target) -> PlannedField(key, group, now, target, RestoreAction.SKIP, "malformed value")
                now == null -> PlannedField(key, group, null, target, RestoreAction.SKIP, "not supported by this detector")
                sameValue(key, now, target) -> PlannedField(key, group, now, target, RestoreAction.UNCHANGED)
                else -> PlannedField(key, group, now, target, RestoreAction.WRITE)
            }
        }

    /** Canonical equality: numbers numerically (to the 6th significant digit for floats), sets order-free. */
    fun sameValue(key: String, a: String?, b: String?): Boolean {
        if (a == null || b == null) return a == b
        if (a == b) return true
        if (key == SettingKeys.SOUND_SOURCES || key == SettingKeys.VIBRATION_SOURCES) return SettingKeys.sources(a) == SettingKeys.sources(b)
        val x = SettingKeys.double(a)
        val y = SettingKeys.double(b)
        if (x != null && y != null) {
            if (x == y) return true
            return kotlin.math.abs(x - y) <= 1e-6 * maxOf(kotlin.math.abs(x), kotlin.math.abs(y))
        }
        return SettingKeys.bool(a)?.let { it == SettingKeys.bool(b) } ?: false
    }
}

enum class RestoreStatus {
    /** Already equal: nothing written. */
    UNCHANGED,
    /** Written and read back equal. */
    WRITTEN,
    /** Written, but reads back differently. */
    MISMATCH,
    /** The device rejected the write (or it failed). */
    FAILED,
    /** Not attempted: malformed, out of range, unsupported, excluded or other unit's calibration. */
    SKIPPED,
}

data class RestoreFieldResult(
    val key: String,
    val group: SettingGroup,
    val before: String?,
    val target: String,
    val after: String?,
    val status: RestoreStatus,
    val message: String? = null,
)

/** Result of [DetectorCommand.RestoreSettings], one entry per considered field. */
data class RestoreReport(val results: List<RestoreFieldResult>) {
    val written: Int get() = results.count { it.status == RestoreStatus.WRITTEN }
    val problems: List<RestoreFieldResult> get() = results.filter { it.status == RestoreStatus.MISMATCH || it.status == RestoreStatus.FAILED }
    /** Nothing failed or mismatched (skipped fields are listed but don't count as failure). */
    val ok: Boolean get() = problems.isEmpty()
}

// ---------------------------------------------------------------------------------------------
// JSON (backup files)
// ---------------------------------------------------------------------------------------------

/**
 * `fieldtick.detector-settings` v1:
 * `{"format","version","driver","vendor","model","serial"?,"storageKey"?,"simulated","firmware":[{id,version,build?}],"takenAtWallMs","values":{key: value}}`.
 * `serial` and `storageKey` (the per-device key, e.g. "kc761:ABC" — not always the serial) are left
 * out of anonymous exports; without them the calibration is never restored (unit unknown).
 */
object SettingsJson {
    const val FORMAT = "fieldtick.detector-settings"
    const val VERSION = 1
    private val json = Json { prettyPrint = true }

    fun encode(s: DeviceSettingsSnapshot, includeSerial: Boolean = true): String = json.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put("format", FORMAT)
            put("version", VERSION)
            put("driver", s.identity.driverId)
            put("vendor", s.identity.vendor)
            put("model", s.identity.model)
            if (includeSerial) {
                put("serial", s.identity.serial)
                put("storageKey", s.identity.storageKey)
            }
            put("simulated", s.identity.simulated)
            put("firmware", buildJsonArray {
                s.identity.firmware.forEach { f ->
                    add(buildJsonObject { put("id", f.id); put("version", f.version); f.build?.let { put("build", it) } })
                }
            })
            put("takenAtWallMs", s.takenAtWallMs)
            put("values", buildJsonObject { s.values.forEach { (k, v) -> put(k, v) } })
        },
    )

    /** Parses a backup; throws IllegalArgumentException on anything that isn't one. */
    fun decode(text: String): DeviceSettingsSnapshot {
        val root = try { Json.parseToJsonElement(text).jsonObject } catch (e: Exception) { throw IllegalArgumentException("not a JSON object", e) }
        fun str(o: JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.contentOrNull
        require(str(root, "format") == FORMAT) { "not a FieldTick detector settings file" }
        val version = (root["version"] as? JsonPrimitive)?.longOrNull ?: 0
        require(version in 1..VERSION) { "unsupported settings file version $version" }
        val values = (root["values"] as? JsonObject ?: throw IllegalArgumentException("no values"))
            .entries.associateTo(LinkedHashMap()) { (k, v) -> k to (v as? JsonPrimitive ?: throw IllegalArgumentException("value $k is not a string")).content }
        val firmware = (root["firmware"] as? JsonArray).orEmpty().map { it.jsonObject }.map {
            FirmwareComponent(str(it, "id") ?: "?", str(it, "version") ?: "?", str(it, "build"))
        }
        val serial = str(root, "serial").orEmpty()
        val identity = DetectorIdentity(
            driverId = str(root, "driver").orEmpty(),
            vendor = str(root, "vendor").orEmpty(),
            model = str(root, "model").orEmpty(),
            serial = serial,
            firmware = firmware,
            simulated = (root["simulated"] as? JsonPrimitive)?.contentOrNull == "true",
            storageKey = str(root, "storageKey")?.ifBlank { null } ?: serial,
        )
        return DeviceSettingsSnapshot(identity, (root["takenAtWallMs"] as? JsonPrimitive)?.longOrNull ?: 0, values)
    }
}

private fun JsonArray?.orEmpty(): JsonArray = this ?: JsonArray(emptyList())
