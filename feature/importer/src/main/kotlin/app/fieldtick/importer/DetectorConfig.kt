package app.fieldtick.importer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Extensible envelope for custom detector configurations (`fieldtick.detector-config` v1),
 * enabling upcoming audio-input and configurable serial text-line drivers to share one import
 * path and register validators/appliers cleanly.
 *
 * Schema:
 * ```json
 * {
 *   "schema": "fieldtick.detector-config",
 *   "version": 1,
 *   "driverId": "serial-line",
 *   "displayName": "My DIY Geiger",
 *   "createdAt": 1735000000000,
 *   "config": { ... }
 * }
 * ```
 */
data class DetectorConfigEnvelope(
    val schema: String = SCHEMA,
    val version: Int = VERSION,
    val driverId: String,
    val displayName: String,
    val config: JsonObject,
    val createdAt: Long,
) {
    fun toJson(pretty: Boolean = true): String {
        val codec = if (pretty) prettyJson else Json
        val obj = buildJsonObject {
            put("schema", SCHEMA)
            put("version", version)
            put("driverId", driverId)
            put("displayName", displayName)
            put("createdAt", createdAt)
            put("config", config)
        }
        return codec.encodeToString(JsonObject.serializer(), obj)
    }

    companion object {
        const val SCHEMA = "fieldtick.detector-config"
        const val VERSION = 1
        const val FILE_EXTENSION = "fieldtick-detector.json"
        const val MAX_BYTES = 256 * 1024

        private val prettyJson = Json { prettyPrint = true }

        /** Parses a `fieldtick.detector-config` v1 envelope. Throws [IllegalArgumentException] on invalid input. */
        fun decode(text: String, strings: ImportStrings? = null): DetectorConfigEnvelope {
            val clean = text.removePrefix("\uFEFF")
            require(clean.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) {
                strings.textOr(R.string.imp_msg_cfgdec_too_large, "Detector config exceeds $MAX_BYTES bytes", MAX_BYTES)
            }
            val root = try {
                Json.parseToJsonElement(clean).jsonObject
            } catch (e: Exception) {
                throw IllegalArgumentException(strings.textOr(R.string.imp_msg_cfgdec_not_json, "Not a valid JSON object"), e)
            }
            val schema = root.str("schema") ?: root.str("format")
            require(schema == SCHEMA) { strings.textOr(R.string.imp_msg_cfgdec_not_config, "Not a FieldTick detector config file") }
            val version = (root["version"] as? JsonPrimitive)?.intOrNull ?: 0
            require(version in 1..VERSION) { strings.textOr(R.string.imp_msg_cfgdec_version, "Unsupported detector config version: $version", version) }
            val driverId = root.str("driverId")?.trim().orEmpty()
            require(driverId.isNotEmpty() && driverId.length <= 64) { strings.textOr(R.string.imp_msg_cfgdec_driver, "Missing or invalid driverId") }
            val displayName = root.str("displayName")?.trim().orEmpty().ifEmpty { driverId }.take(120)
            val config = root["config"] as? JsonObject ?: throw IllegalArgumentException(strings.textOr(R.string.imp_msg_cfgdec_no_config, "Missing 'config' object"))
            val createdAt = (root["createdAt"] as? JsonPrimitive)?.longOrNull ?: 0L
            return DetectorConfigEnvelope(
                schema = SCHEMA,
                version = version,
                driverId = driverId,
                displayName = displayName,
                config = config,
                createdAt = createdAt,
            )
        }

        private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}

/** Result of validating a [DetectorConfigEnvelope] against a driver plugin. */
data class DetectorConfigValidation(
    val valid: Boolean,
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
)

/**
 * Plugin hook implemented by configurable detector drivers (e.g., audio-input or serial text-line)
 * so the Import Hub can validate and apply their `fieldtick.detector-config` envelopes without
 * hard-coding driver specifics in `:feature:importer`.
 */
interface DetectorConfigPlugin {
    val driverId: String
    val displayName: String

    fun validate(envelope: DetectorConfigEnvelope): DetectorConfigValidation
    suspend fun apply(envelope: DetectorConfigEnvelope): Result<String>
}

/** Thread-safe registry of [DetectorConfigPlugin]s. */
class DetectorConfigRegistry(initial: List<DetectorConfigPlugin> = emptyList()) {
    private val plugins = CopyOnWriteArrayList(initial)

    fun register(plugin: DetectorConfigPlugin) {
        plugins.removeAll { it.driverId == plugin.driverId }
        plugins.add(plugin)
    }

    fun byDriverId(driverId: String): DetectorConfigPlugin? =
        plugins.firstOrNull { it.driverId == driverId }

    fun all(): List<DetectorConfigPlugin> = plugins.toList()
}
