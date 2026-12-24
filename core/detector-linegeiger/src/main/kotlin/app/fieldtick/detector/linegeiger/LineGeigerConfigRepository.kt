package app.fieldtick.detector.linegeiger

import app.fieldtick.detector.CustomDetectorConfig
import app.fieldtick.detector.DetectorConfigStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Typed saved entry combining a [CustomDetectorConfig] envelope with its decoded [LineGeigerConfig]. */
data class SavedLineGeigerConfig(
    val id: String,
    val displayName: String,
    val config: LineGeigerConfig,
    val createdAt: Long = 0L,
) {
    fun toCustomDetectorConfig(): CustomDetectorConfig =
        config.toCustomDetectorConfig(id = id, displayName = displayName, createdAt = createdAt)

    /** Single-file shareable `fieldtick.detector-config` v1 JSON envelope. */
    fun toShareJson(pretty: Boolean = true): String =
        CustomDetectorConfig.encode(toCustomDetectorConfig(), pretty = pretty)
}

/**
 * Typed repository adapter over WP-0's [DetectorConfigStore] storing custom text-line Geiger
 * configurations as `fieldtick.detector-config` v1 JSON envelopes (`driverId = "line-geiger"`).
 */
class LineGeigerConfigRepository(
    private val store: DetectorConfigStore,
) {
    fun observeAll(): Flow<List<SavedLineGeigerConfig>> =
        store.observeAll().map { entries ->
            entries.mapNotNull(::decodeIfLineGeiger)
        }

    suspend fun list(): List<SavedLineGeigerConfig> =
        store.list().mapNotNull(::decodeIfLineGeiger)

    suspend fun get(id: String): SavedLineGeigerConfig? =
        store.get(id)?.let(::decodeIfLineGeiger)

    suspend fun save(entry: SavedLineGeigerConfig) {
        val issues = entry.config.validate()
        require(issues.isEmpty()) { "Invalid line-geiger config: ${issues.joinToString("; ")}" }
        store.save(entry.toCustomDetectorConfig())
    }

    suspend fun delete(id: String) = store.delete(id)

    /** Parses a `fieldtick.detector-config` v1 JSON envelope and persists it under [id]. */
    suspend fun importJson(json: String, id: String): SavedLineGeigerConfig {
        val (custom, config) = LineGeigerConfig.fromShareJson(json, id)
        val entry = SavedLineGeigerConfig(
            id = custom.id,
            displayName = custom.displayName,
            config = config,
            createdAt = custom.createdAt,
        )
        save(entry)
        return entry
    }

    /** Exports the saved configuration [id] as a single `fieldtick.detector-config` v1 JSON envelope. */
    suspend fun exportJson(id: String, pretty: Boolean = true): String? =
        get(id)?.toShareJson(pretty = pretty)

    private fun decodeIfLineGeiger(custom: CustomDetectorConfig): SavedLineGeigerConfig? {
        if (custom.driverId != LineGeigerDriver.ID) return null
        val parsed = runCatching { LineGeigerConfig.fromCustomDetectorConfig(custom) }.getOrNull() ?: return null
        return SavedLineGeigerConfig(
            id = custom.id,
            displayName = custom.displayName,
            config = parsed,
            createdAt = custom.createdAt,
        )
    }
}
