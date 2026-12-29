package app.fieldtick.detector

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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

        /** File-name suffix of a shared config (`<name>.fieldtick-detector.json`). */
        const val FILE_EXTENSION = "fieldtick-detector.json"

        /**
         * Validation limits of the one `fieldtick.detector-config` codec. The text is untrusted (file import,
         * restore), so each limit keeps parsing and later use bounded. [decode] and [encode] apply the same
         * rules, so a config this app writes is always one it reads back.
         */
        /** Whole envelope in UTF-8 bytes: a real profile is well under 4 KiB, 64 KiB leaves room and bounds memory. */
        const val MAX_ENVELOPE_BYTES = 64 * 1024
        /** Driver ids are short registry keys. */
        const val MAX_DRIVER_ID_CHARS = 64
        /** Shown in lists and session history; longer names would only be layout damage. */
        const val MAX_DISPLAY_NAME_CHARS = 120
        /** Longest string value or key (command, URL, pattern, ...) inside the driver-specific config object. */
        const val MAX_CONFIG_STRING_CHARS = 2048
        /** Deepest nesting of the config object (the object itself is depth 0). */
        const val MAX_CONFIG_DEPTH = 8

        private val compactJson = Json { ignoreUnknownKeys = true }
        private val prettyJson = Json { ignoreUnknownKeys = true; prettyPrint = true }

        /**
         * Encodes [config] into the v1 envelope:
         * `{"schema":"fieldtick.detector-config","version":1,"driverId":...,"displayName":...,"config":{...},"createdAt":...}`.
         * Throws [DetectorConfigException] when [config] would not pass [decode].
         */
        fun encode(config: CustomDetectorConfig, pretty: Boolean = true): String {
            ensure(config.driverId.trim().length <= MAX_DRIVER_ID_CHARS, DetectorConfigException.Reason.DRIVER_ID) {
                "driverId is too long (max $MAX_DRIVER_ID_CHARS)"
            }
            ensure(config.displayName.trim().length <= MAX_DISPLAY_NAME_CHARS, DetectorConfigException.Reason.DISPLAY_NAME) {
                "displayName is too long (max $MAX_DISPLAY_NAME_CHARS)"
            }
            val payload = try {
                compactJson.parseToJsonElement(config.configJson.trim().ifEmpty { "{}" }).jsonObject
            } catch (e: Exception) {
                throw DetectorConfigException(DetectorConfigException.Reason.NO_CONFIG, "configJson must be a JSON object: ${e.message}", e)
            }
            requireSaneConfig(payload, 0)
            val envelope = buildJsonObject {
                put("schema", SCHEMA)
                put("version", VERSION)
                put("driverId", config.driverId.trim())
                put("displayName", config.displayName.trim())
                put("config", payload)
                put("createdAt", config.createdAt)
            }
            val out = (if (pretty) prettyJson else compactJson).encodeToString(JsonObject.serializer(), envelope)
            ensure(out.toByteArray(Charsets.UTF_8).size <= MAX_ENVELOPE_BYTES, DetectorConfigException.Reason.TOO_LARGE) {
                "Detector config is too large (max $MAX_ENVELOPE_BYTES bytes)"
            }
            return out
        }

        /**
         * Decodes a `fieldtick.detector-config` v1 JSON envelope into a [CustomDetectorConfig] stored under [id].
         * Rules, all mandatory: UTF-8 size at most [MAX_ENVELOPE_BYTES] (a leading BOM is ignored); a JSON object;
         * `schema` equal to [SCHEMA] (no aliases); `version` exactly [VERSION] (a newer file may carry fields this
         * build would silently drop); non-blank `driverId` and `displayName` after trimming (a nameless profile
         * is not guessed), at most [MAX_DRIVER_ID_CHARS] / [MAX_DISPLAY_NAME_CHARS] characters (rejected, never
         * truncated); an object `config` nested at most [MAX_CONFIG_DEPTH] deep whose keys and string values are at
         * most [MAX_CONFIG_STRING_CHARS] characters. Unknown top-level keys are ignored.
         *
         * Throws [DetectorConfigException] (an [IllegalArgumentException]) naming the violated rule.
         */
        fun decode(text: String, id: String): CustomDetectorConfig {
            require(id.isNotBlank()) { "config id must not be blank" }
            val clean = text.removePrefix("\uFEFF")
            // Characters never outnumber bytes, so the cheap length test settles most oversized input first.
            ensure(
                clean.length <= MAX_ENVELOPE_BYTES && clean.toByteArray(Charsets.UTF_8).size <= MAX_ENVELOPE_BYTES,
                DetectorConfigException.Reason.TOO_LARGE,
            ) { "Detector config is too large (max $MAX_ENVELOPE_BYTES bytes)" }
            val root = try {
                compactJson.parseToJsonElement(clean).jsonObject
            } catch (e: Exception) {
                throw DetectorConfigException(DetectorConfigException.Reason.NOT_JSON, "Invalid detector config JSON: ${e.message}", e)
            }
            val schema = (root["schema"] as? JsonPrimitive)?.contentOrNull
            ensure(schema == SCHEMA, DetectorConfigException.Reason.SCHEMA) {
                "Unsupported detector config schema: $schema (expected $SCHEMA)"
            }
            val version = (root["version"] as? JsonPrimitive)?.intOrNull
            ensure(version == VERSION, DetectorConfigException.Reason.VERSION) {
                "Unsupported detector config version: $version (expected $VERSION)"
            }
            val driverId = (root["driverId"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            ensure(driverId.isNotEmpty() && driverId.length <= MAX_DRIVER_ID_CHARS, DetectorConfigException.Reason.DRIVER_ID) {
                "Missing or too long driverId in detector config (max $MAX_DRIVER_ID_CHARS)"
            }
            val displayName = (root["displayName"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            ensure(displayName.isNotEmpty() && displayName.length <= MAX_DISPLAY_NAME_CHARS, DetectorConfigException.Reason.DISPLAY_NAME) {
                "Missing or too long displayName in detector config (max $MAX_DISPLAY_NAME_CHARS)"
            }
            val configObj = root["config"] as? JsonObject
                ?: throw DetectorConfigException(DetectorConfigException.Reason.NO_CONFIG, "Missing or non-object config payload in detector config")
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

        private inline fun ensure(ok: Boolean, reason: DetectorConfigException.Reason, message: () -> String) {
            if (!ok) throw DetectorConfigException(reason, message())
        }

        private fun requireSaneConfig(element: JsonElement, depth: Int) {
            ensure(depth <= MAX_CONFIG_DEPTH, DetectorConfigException.Reason.CONFIG_TOO_DEEP) { "Detector config is nested too deeply" }
            when (element) {
                is JsonObject -> element.forEach { (k, v) ->
                    ensure(k.length <= MAX_CONFIG_STRING_CHARS, DetectorConfigException.Reason.CONFIG_STRING_TOO_LONG) {
                        "Detector config key is too long (max $MAX_CONFIG_STRING_CHARS)"
                    }
                    requireSaneConfig(v, depth + 1)
                }
                is JsonArray -> element.forEach { requireSaneConfig(it, depth + 1) }
                is JsonPrimitive -> if (element.isString) {
                    ensure(element.content.length <= MAX_CONFIG_STRING_CHARS, DetectorConfigException.Reason.CONFIG_STRING_TOO_LONG) {
                        "Detector config value is too long (max $MAX_CONFIG_STRING_CHARS)"
                    }
                }
            }
        }
    }
}

/**
 * A `fieldtick.detector-config` envelope was rejected. [reason] lets callers (the import hub) show a
 * localised message; [message] is an English diagnostic.
 */
class DetectorConfigException(
    val reason: Reason,
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause) {
    enum class Reason { TOO_LARGE, NOT_JSON, SCHEMA, VERSION, DRIVER_ID, DISPLAY_NAME, NO_CONFIG, CONFIG_TOO_DEEP, CONFIG_STRING_TOO_LONG }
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
