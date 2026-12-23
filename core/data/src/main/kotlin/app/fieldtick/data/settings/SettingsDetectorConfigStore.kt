package app.fieldtick.data.settings

import app.fieldtick.detector.CustomDetectorConfig
import app.fieldtick.detector.DetectorConfigStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * [DetectorConfigStore] backed by [SettingsRepository]'s DataStore under `device.custom.<id>`.
 *
 * Each entry is stored verbatim as a `fieldtick.detector-config` v1 JSON envelope. Because
 * [SettingsRepository.exportSnapshot] / [SettingsRepository.importSnapshot] preserve all DataStore
 * keys, custom detector configurations automatically survive local ZIP, folder, and Google Drive
 * backup & restore with no Room schema migration.
 */
class SettingsDetectorConfigStore(
    private val settings: SettingsRepository,
) : DetectorConfigStore {

    override fun observeAll(): Flow<List<CustomDetectorConfig>> =
        settings.observePrefixedStrings(KEY_PREFIX).map { entries ->
            entries.mapNotNull { (id, json) -> CustomDetectorConfig.parseOrNull(json, id) }
                .sortedWith(compareBy<CustomDetectorConfig> { it.createdAt }.thenBy { it.displayName.lowercase() }.thenBy { it.id })
        }

    override suspend fun list(): List<CustomDetectorConfig> = observeAll().first()

    override suspend fun get(id: String): CustomDetectorConfig? {
        if (id.isBlank()) return null
        val json = settings.getStringPref(keyFor(id)) ?: return null
        return CustomDetectorConfig.parseOrNull(json, id)
    }

    override suspend fun save(config: CustomDetectorConfig) {
        settings.putStringPref(keyFor(config.id), CustomDetectorConfig.encode(config, pretty = false))
    }

    override suspend fun delete(id: String) {
        if (id.isBlank()) return
        settings.removePref(keyFor(id))
    }

    companion object {
        const val KEY_PREFIX = "device.custom."

        fun keyFor(id: String): String {
            require(id.isNotBlank()) { "config id must not be blank" }
            return KEY_PREFIX + id
        }
    }
}
