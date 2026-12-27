package app.fieldtick.detector

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * User-defined detector configuration persisted in FieldTick's backup-included settings store and
 * shareable as a single `fieldtick.detector-config` v1 JSON envelope.
 *
 * Used by configurable drivers such as generic text-line serial/SPP counters (WP-C) and audio
 * click counters (WP-G).
 */
data class CustomDetectorConfig(
    /** Stable local id (storage key suffix); never blank. */
    val id: String,
    /** Target driver id (e.g. `"line-geiger"`, `"audio-click"`). */
    val driverId: String,
    /** Human-readable label shown in the Connect sheet and session history. */
    val displayName: String,
    /** Driver-specific JSON object serialized as canonical text (e.g. regex, baud, tube factor). */
    val configJson: String = "{}",
    /** Creation timestamp, epoch ms UTC. */
    val createdAt: Long = 0L,
) {
    init {
        require(id.isNotBlank()) { "config id must not be blank" }
        require(driverId.isNotBlank()) { "driverId must not be blank" }
        require(displayName.isNotBlank()) { "displayName must not be blank" }
    }

    /** Encodes this configuration as a portable `fieldtick.detector-config` v1 JSON envelope. */
    fun toJson(pretty: Boolean = true): String = encode(this, pretty)

    companion object {
        const val SCHEMA = "fieldtick.detector-config"
        const val VERSION = 1

        /** Imported share-JSON is untrusted: the whole envelope may not exceed this many characters. */
        const val MAX_ENVELOPE_CHARS = 64 * 1024
        const val MAX_DRIVER_ID_CHARS = 64
        const val MAX_DISPLAY_NAME_CHARS = 120
        /** Longest string value (command, URL, pattern, ...) inside the driver-specific config object. */
        const val MAX_CONFIG_STRING_CHARS = 2048
        private const val MAX_CONFIG_DEPTH = 8

        private val compactJson = Json { ignoreUnknownKeys = true }
        private val prettyJson = Json { ignoreUnknownKeys = true; prettyPrint = true }

        /**
         * Encodes [config] into the v1 envelope:
         * `{"schema":"fieldtick.detector-config","version":1,"driverId":...,"displayName":...,"config":{...},"createdAt":...}`.
         */
        fun encode(config: CustomDetectorConfig, pretty: Boolean = true): String {
            require(config.displayName.length <= MAX_DISPLAY_NAME_CHARS) { "displayName is too long (max $MAX_DISPLAY_NAME_CHARS)" }
            val payload = parseConfigObject(config.configJson)
            requireSaneConfig(payload, 0)
            val envelope = buildJsonObject {
                put("schema", SCHEMA)
                put("version", VERSION)
                put("driverId", config.driverId)
                put("displayName", config.displayName)
                put("config", payload)
                put("createdAt", config.createdAt)
            }
            val out = (if (pretty) prettyJson else compactJson).encodeToString(JsonObject.serializer(), envelope)
            require(out.length <= MAX_ENVELOPE_CHARS) { "Detector config is too large (max $MAX_ENVELOPE_CHARS characters)" }
            return out
        }

        /**
         * Decodes a `fieldtick.detector-config` v1 JSON envelope into a [CustomDetectorConfig].
         * Throws [IllegalArgumentException] when the schema, version, or required fields are invalid.
         */
        fun decode(text: String, id: String): CustomDetectorConfig {
            require(id.isNotBlank()) { "config id must not be blank" }
            require(text.length <= MAX_ENVELOPE_CHARS) { "Detector config is too large (max $MAX_ENVELOPE_CHARS characters)" }
            val root = try {
                compactJson.parseToJsonElement(text).jsonObject
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid detector config JSON: ${e.message}", e)
            }
            val schema = (root["schema"] as? JsonPrimitive)?.contentOrNull
            require(schema == SCHEMA) { "Unsupported detector config schema: $schema (expected $SCHEMA)" }
            val version = (root["version"] as? JsonPrimitive)?.intOrNull
            require(version == VERSION) { "Unsupported detector config version: $version (expected $VERSION)" }
            val driverId = (root["driverId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Missing driverId in detector config")
            val displayName = (root["displayName"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Missing displayName in detector config")
            val configObj = root["config"] as? JsonObject
                ?: throw IllegalArgumentException("Missing or non-object config payload in detector config")
            require(driverId.length <= MAX_DRIVER_ID_CHARS) { "driverId is too long (max $MAX_DRIVER_ID_CHARS)" }
            require(displayName.length <= MAX_DISPLAY_NAME_CHARS) { "displayName is too long (max $MAX_DISPLAY_NAME_CHARS)" }
            requireSaneConfig(configObj, 0)
            val createdAt = (root["createdAt"] as? JsonPrimitive)?.longOrNull ?: 0L
            return CustomDetectorConfig(
                id = id,
                driverId = driverId,
                displayName = displayName,
                configJson = compactJson.encodeToString(JsonObject.serializer(), configObj),
                createdAt = createdAt,
            )
        }

        /** Parses [text] into a [CustomDetectorConfig] or returns null if malformed. */
        fun parseOrNull(text: String, id: String): CustomDetectorConfig? =
            runCatching { decode(text, id) }.getOrNull()

        private fun requireSaneConfig(element: kotlinx.serialization.json.JsonElement, depth: Int) {
            require(depth <= MAX_CONFIG_DEPTH) { "Detector config is nested too deeply" }
            when (element) {
                is JsonObject -> element.forEach { (k, v) ->
                    require(k.length <= MAX_CONFIG_STRING_CHARS) { "Detector config key is too long" }
                    requireSaneConfig(v, depth + 1)
                }
                is kotlinx.serialization.json.JsonArray -> element.forEach { requireSaneConfig(it, depth + 1) }
                is JsonPrimitive -> if (element.isString) {
                    require(element.content.length <= MAX_CONFIG_STRING_CHARS) { "Detector config value is too long (max $MAX_CONFIG_STRING_CHARS)" }
                }
            }
        }

        private fun parseConfigObject(raw: String): JsonObject {
            val trimmed = raw.trim().ifEmpty { "{}" }
            return try {
                compactJson.parseToJsonElement(trimmed).jsonObject
            } catch (e: Exception) {
                throw IllegalArgumentException("configJson must be a JSON object: ${e.message}", e)
            }
        }
    }
}

/** Persistence contract for [CustomDetectorConfig] entries. */
interface DetectorConfigStore {
    /** Emits all saved custom detector configs whenever any entry changes. */
    fun observeAll(): Flow<List<CustomDetectorConfig>>

    /** Returns all saved custom detector configs. */
    suspend fun list(): List<CustomDetectorConfig>

    /** Returns the config with [id], or null if absent. */
    suspend fun get(id: String): CustomDetectorConfig?

    /** Inserts or updates [config]. */
    suspend fun save(config: CustomDetectorConfig)

    /** Deletes the config with [id] (no-op if absent). */
    suspend fun delete(id: String)
}
