package app.fieldtick.importer

import app.fieldtick.detector.CustomDetectorConfig
import java.util.concurrent.CopyOnWriteArrayList

/** Result of validating a [CustomDetectorConfig] against a driver plugin. */
data class DetectorConfigValidation(
    val valid: Boolean,
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
)

/**
 * The `fieldtick.detector-config` file format itself is parsed and validated by exactly one codec,
 * [CustomDetectorConfig.decode] in `:core:detector`; plugins receive its result.
 *
 * Plugin hook implemented by configurable detector drivers (e.g., audio-input or serial text-line)
 * so the Import Hub can validate and apply their `fieldtick.detector-config` envelopes without
 * hard-coding driver specifics in `:feature:importer`.
 */
interface DetectorConfigPlugin {
    val driverId: String
    val displayName: String

    fun validate(config: CustomDetectorConfig): DetectorConfigValidation
    suspend fun apply(config: CustomDetectorConfig): Result<String>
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
