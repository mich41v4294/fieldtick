package app.fieldtick.detector

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * [Capabilities] as JSON, so the app can remember what the last detector supports while it is
 * disconnected. Enums are stored **by name**; names this build doesn't know (renamed or removed
 * capabilities) are dropped on read, never an error. A malformed document decodes to null.
 */
object CapabilitiesJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(c: Capabilities): String = buildJsonObject {
        put("v", 1)
        put("supported", strings(c.supported.map { it.name }))
        put("intervalMs", c.nominalReadingIntervalMs)
        c.spectrum?.let { s -> put("spectrum", buildJsonObject { put("channels", s.channels); put("degree", s.calibrationDegree) }) }
        c.display?.let { d ->
            put("display", buildJsonObject {
                d.brightnessLevels?.let { put("brightnessMin", it.first); put("brightnessMax", it.last) }
                put("autoOffS", buildJsonArray { d.autoOffChoicesS.forEach { add(JsonPrimitive(it)) } })
                put("orientations", strings(d.orientations.map { it.name }))
                put("screenSwitch", d.screenSwitch)
                put("backlightSwitch", d.backlightSwitch)
            })
        }
        put("alarmLevels", c.deviceAlarmLevels)
        put("alertSources", strings(c.alertSources.map { it.name }))
        c.deviceAlarms?.let { a ->
            put("deviceAlarms", buildJsonObject {
                put("levels", a.levels)
                a.doseRateMicroSvH?.let { put("doseRate", range(it)) }
                a.doseMicroSv?.let { put("dose", range(it)) }
                a.countRateCps?.let { put("countRate", range(it)) }
            })
        }
        put("languages", strings(c.deviceLanguages))
    }.toString()

    fun decode(text: String): Capabilities? = runCatching {
        val o = json.parseToJsonElement(text).jsonObject
        val supported = names(o["supported"]).mapNotNullTo(LinkedHashSet()) { n -> Capability.entries.firstOrNull { it.name == n } }
        val spectrum = (o["spectrum"] as? JsonObject)?.let { SpectrumInfo(int(it["channels"]) ?: return@let null, int(it["degree"]) ?: 2) }
        val display = (o["display"] as? JsonObject)?.let { d ->
            val lo = int(d["brightnessMin"])
            val hi = int(d["brightnessMax"])
            DisplaySpec(
                brightnessLevels = if (lo != null && hi != null && lo <= hi) lo..hi else null,
                autoOffChoicesS = (d["autoOffS"] as? JsonArray).orEmpty().mapNotNull { int(it) },
                orientations = names(d["orientations"]).mapNotNull { n -> DisplayOrientation.entries.firstOrNull { it.name == n } },
                screenSwitch = bool(d["screenSwitch"]),
                backlightSwitch = bool(d["backlightSwitch"]),
            )
        }
        val alarms = (o["deviceAlarms"] as? JsonObject)?.let { a ->
            DeviceAlarmSpec(int(a["levels"]) ?: 0, range(a["doseRate"]), range(a["dose"]), range(a["countRate"]))
        }
        Capabilities(
            // SPECTRUM and its info must agree (the constructor checks): drop the capability without the info.
            supported = if (spectrum == null) supported - Capability.SPECTRUM else supported,
            nominalReadingIntervalMs = (o["intervalMs"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: 1_000,
            spectrum = spectrum?.takeIf { Capability.SPECTRUM in supported },
            display = display,
            deviceAlarmLevels = int(o["alarmLevels"]) ?: 0,
            alertSources = names(o["alertSources"]).mapNotNullTo(LinkedHashSet()) { n -> AlertSource.entries.firstOrNull { it.name == n } },
            deviceAlarms = alarms,
            deviceLanguages = names(o["languages"]),
        )
    }.getOrNull()

    private fun strings(v: List<String>) = buildJsonArray { v.forEach { add(JsonPrimitive(it)) } }
    private fun range(r: AlarmRange) = buildJsonObject {
        put("min", r.min); put("max", r.max); put("resolution", r.resolution)
        put("defaults", buildJsonArray { r.defaults.forEach { add(JsonPrimitive(it)) } })
    }
    private fun range(e: JsonElement?): AlarmRange? = (e as? JsonObject)?.let { o ->
        val min = double(o["min"]) ?: return null
        val max = double(o["max"]) ?: return null
        val res = double(o["resolution"]) ?: return null
        runCatching { AlarmRange(min, max, res, (o["defaults"] as? JsonArray).orEmpty().mapNotNull { double(it) }) }.getOrNull()
    }
    private fun names(e: JsonElement?): List<String> = (e as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
    private fun int(e: JsonElement?): Int? = (e as? JsonPrimitive)?.intOrNull
    private fun double(e: JsonElement?): Double? = (e as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
    private fun bool(e: JsonElement?): Boolean = (e as? JsonPrimitive)?.booleanOrNull ?: false
    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
}
