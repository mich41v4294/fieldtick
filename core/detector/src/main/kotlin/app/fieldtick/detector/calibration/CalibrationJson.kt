package app.fieldtick.detector.calibration

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * `fieldtick.energy-calibration` v2: `{"format","version","devices":{deviceKey:{"history":[…],"active":[ids],
 * "deviceOriginal":[…]?,"deviceOriginalWallMs"?,"drift":[…]}}}`. Unknown fields are ignored; an entry that does not
 * parse is skipped (never the whole file).
 *
 * v2 stores every record's `coefficients` in the lower-edge convention of the detector and the exports (see
 * `EnergyCalibration.fromStored`). v1 kept the wizard's fitted coefficients in the channel-centre convention: reading
 * a v1 file converts the `coefficients` of [CalibrationOrigin.WIZARD] records (`e(x) = c(x − ½)`). Device-native lists
 * (`deviceCoefficients`, `deviceOriginal`, and the coefficients of device write/restore records, which are what the
 * detector holds) are never converted. `coefficientSigma` is left as it was (no covariance was kept).
 */
object CalibrationJson {
    const val FORMAT = "fieldtick.energy-calibration"
    const val VERSION = 2
    private val json = Json { prettyPrint = false }

    fun encode(book: CalibrationBook): String = json.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put("format", FORMAT)
            put("version", VERSION)
            put(
                "devices",
                buildJsonObject {
                    for ((key, d) in book.devices) put(key, device(d))
                },
            )
        },
    )

    /** Null when [text] is not a calibration file at all. */
    fun decode(text: String): CalibrationBook? {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        if ((root["format"] as? JsonPrimitive)?.content != FORMAT) return null
        val devices = (root["devices"] as? JsonObject) ?: return CalibrationBook()
        val version = (root["version"] as? JsonPrimitive)?.intOrNull ?: 1
        val out = LinkedHashMap<String, DeviceCalibration>()
        for ((key, el) in devices) runCatching { parseDevice(key, el.jsonObject) }.getOrNull()?.let { out[key] = it }
        return CalibrationBook(if (version >= 2) out else out.mapValues { (_, d) -> fromV1(d) })
    }

    /** v1 → v2: the wizard's channel-centre coefficients `c` to the stored lower-edge form `e(x) = c(x − ½)`. */
    private fun fromV1(d: DeviceCalibration): DeviceCalibration = d.copy(
        history = d.history.map { r -> if (r.origin == CalibrationOrigin.WIZARD) r.copy(coefficients = centreToEdge(r.coefficients)) else r },
    )

    /** Exact polynomial shift by −½ channel (binomial expansion), for any number of terms. */
    internal fun centreToEdge(c: List<Double>): List<Double> {
        val out = DoubleArray(c.size)
        for (k in c.indices) {
            var binom = 1.0
            for (j in k downTo 0) {
                out[j] += c[k] * binom * Math.pow(-0.5, (k - j).toDouble())
                binom = binom * j / (k - j + 1)
            }
        }
        return out.toList()
    }

    private fun doubles(values: List<Double>): JsonArray = buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }

    private fun device(d: DeviceCalibration): JsonObject = buildJsonObject {
        put("history", buildJsonArray { d.history.forEach { add(record(it)) } })
        put("active", buildJsonArray { d.activeStack.forEach { add(JsonPrimitive(it)) } })
        d.deviceOriginal?.let { put("deviceOriginal", doubles(it)) }
        d.deviceOriginalWallMs?.let { put("deviceOriginalWallMs", it) }
        put(
            "drift",
            buildJsonArray {
                d.drift.forEach {
                    add(
                        buildJsonObject {
                            put("wallMs", it.wallMs); put("offsetKeV", it.offsetKeV); put("sigmaKeV", it.sigmaKeV)
                            put("calibrationVersion", it.calibrationVersion)
                        },
                    )
                }
            },
        )
    }

    private fun record(r: CalibrationRecord): JsonObject = buildJsonObject {
        put("id", r.id); put("version", r.version); put("createdWallMs", r.createdWallMs); put("origin", r.origin.name)
        put("coefficients", doubles(r.coefficients))
        put("coefficientSigma", doubles(r.coefficientSigma))
        put("channels", r.channels)
        put(
            "peaks",
            buildJsonArray {
                r.peaks.forEach {
                    add(
                        buildJsonObject {
                            put("channel", it.channel); put("channelSigma", it.channelSigma); put("energyKeV", it.energyKeV); put("label", it.label)
                        },
                    )
                }
            },
        )
        put("rmsResidualKeV", r.rmsResidualKeV)
        put("rSquared", r.rSquared)
        put("warnings", buildJsonArray { r.warnings.forEach { add(JsonPrimitive(it)) } })
        put("sources", buildJsonArray { r.sources.forEach { add(JsonPrimitive(it)) } })
        r.deviceCoefficients?.let { put("deviceCoefficients", doubles(it)) }
    }

    private fun JsonElement?.doubleList(): List<Double>? = (this as? JsonArray)?.map { (it as JsonPrimitive).doubleOrNull ?: error("number") }
    private fun JsonElement?.stringList(): List<String> = (this as? JsonArray)?.map { (it as JsonPrimitive).content } ?: emptyList()

    private fun parseDevice(key: String, o: JsonObject): DeviceCalibration {
        val history = (o["history"] as? JsonArray)?.mapNotNull { runCatching { parseRecord(it.jsonObject) }.getOrNull() } ?: emptyList()
        val ids = history.mapTo(HashSet()) { it.id }
        return DeviceCalibration(
            deviceKey = key,
            history = history,
            activeStack = o["active"].stringList().filter { it in ids },
            deviceOriginal = o["deviceOriginal"].doubleList()?.takeIf { it.isNotEmpty() },
            deviceOriginalWallMs = (o["deviceOriginalWallMs"] as? JsonPrimitive)?.longOrNull,
            drift = (o["drift"] as? JsonArray)?.mapNotNull {
                runCatching {
                    val d = it.jsonObject
                    DriftEntry(
                        (d["wallMs"] as JsonPrimitive).longOrNull!!, (d["offsetKeV"] as JsonPrimitive).doubleOrNull!!,
                        (d["sigmaKeV"] as JsonPrimitive).doubleOrNull!!, (d["calibrationVersion"] as JsonPrimitive).intOrNull ?: 0,
                    )
                }.getOrNull()
            } ?: emptyList(),
        )
    }

    private fun parseRecord(o: JsonObject): CalibrationRecord {
        fun prim(k: String) = o[k] as? JsonPrimitive ?: error("missing $k")
        val coefficients = o["coefficients"].doubleList()?.takeIf { it.size >= 2 && it.all { v -> v.isFinite() } } ?: error("coefficients")
        return CalibrationRecord(
            id = prim("id").content, version = prim("version").intOrNull ?: error("version"),
            createdWallMs = prim("createdWallMs").longOrNull ?: 0L,
            origin = CalibrationOrigin.entries.firstOrNull { it.name == prim("origin").content } ?: CalibrationOrigin.WIZARD,
            coefficients = coefficients,
            coefficientSigma = o["coefficientSigma"].doubleList() ?: emptyList(),
            channels = prim("channels").intOrNull ?: error("channels"),
            peaks = (o["peaks"] as? JsonArray)?.mapNotNull {
                runCatching {
                    val p = it.jsonObject
                    CalibrationPeakRecord(
                        (p["channel"] as JsonPrimitive).doubleOrNull!!, (p["channelSigma"] as JsonPrimitive).doubleOrNull!!,
                        (p["energyKeV"] as JsonPrimitive).doubleOrNull!!, (p["label"] as? JsonPrimitive)?.content ?: "",
                    )
                }.getOrNull()
            } ?: emptyList(),
            rmsResidualKeV = (o["rmsResidualKeV"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            rSquared = (o["rSquared"] as? JsonPrimitive)?.doubleOrNull ?: 1.0,
            warnings = o["warnings"].stringList(),
            sources = o["sources"].stringList(),
            deviceCoefficients = o["deviceCoefficients"].doubleList(),
        )
    }

}
