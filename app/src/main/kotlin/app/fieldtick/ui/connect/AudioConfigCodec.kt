package app.fieldtick.ui.connect

import app.fieldtick.audiopulse.AudioPulseConfig
import app.fieldtick.audiopulse.CountCalibration
import app.fieldtick.audiopulse.EnergyCalibration
import app.fieldtick.audiopulse.HeightEstimator
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.PhaSettings
import app.fieldtick.audiopulse.Polarity
import app.fieldtick.audiopulse.TubePresets
import app.fieldtick.audiopulse.android.AudioInputDriver
import app.fieldtick.audiopulse.android.AudioInputSettings
import app.fieldtick.detector.CustomDetectorConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Encodes and decodes [AudioInputSettings] into WP-0's [CustomDetectorConfig] envelope so audio
 * configurations persist in [app.fieldtick.detector.DetectorConfigStore] and survive backup/restore.
 */
object AudioConfigCodec {
    const val DEFAULT_CONFIG_ID = "audio-default"

    private val json = Json { ignoreUnknownKeys = true }

    fun toCustomConfig(
        settings: AudioInputSettings,
        id: String = DEFAULT_CONFIG_ID,
        displayName: String = settings.label.ifBlank { AudioInputDriver.modelName(settings.processing.mode) },
        createdAt: Long = 0L,
    ): CustomDetectorConfig {
        val p = settings.processing
        val obj = buildJsonObject {
            put("mode", p.mode.name)
            put("polarity", p.polarity.name)
            put("thresholdSigma", p.thresholdSigma)
            p.fixedThreshold?.let { put("fixedThreshold", it) }
            p.minThreshold.let { put("minThreshold", it) }
            put("deadTimeUs", p.deadTimeUs)
            put("highPassHz", p.highPassHz)
            put("minWidthUs", p.minWidthUs)
            put("maxWidthUs", p.maxWidthUs)
            put("intervalMs", p.intervalMs)
            put("customCpmPerMicroSvH", p.calibration.cpmPerMicroSvH)
            settings.tube?.id?.let { put("tubeId", it) }
            put("label", settings.label)
            settings.scintillatorSensitivity?.let { put("scintillatorSensitivity", it) }
            put("phaChannels", p.pha.channels)
            put("phaEstimator", p.pha.estimator.name)
            p.pha.calibration?.let { cal ->
                put("phaCalibration", buildJsonArray { cal.coefficients.forEach { add(JsonPrimitive(it)) } })
            }
        }
        return CustomDetectorConfig(
            id = id,
            driverId = AudioInputDriver.ID,
            displayName = displayName.ifBlank { "Audio input" },
            configJson = json.encodeToString(JsonObject.serializer(), obj),
            createdAt = createdAt,
        )
    }

    fun fromCustomConfig(config: CustomDetectorConfig): AudioInputSettings? = runCatching {
        if (config.driverId != AudioInputDriver.ID) return null
        val obj = json.parseToJsonElement(config.configJson).jsonObject
        val mode = obj["mode"]?.jsonPrimitive?.contentOrNull
            ?.let { name -> InputMode.entries.firstOrNull { it.name == name } }
            ?: InputMode.WIRED_PULSES
        val base = AudioPulseConfig.defaults(mode)
        val polarity = obj["polarity"]?.jsonPrimitive?.contentOrNull
            ?.let { name -> Polarity.entries.firstOrNull { it.name == name } }
            ?: base.polarity
        val thresholdSigma = (obj["thresholdSigma"]?.jsonPrimitive?.doubleOrNull ?: base.thresholdSigma)
            .coerceIn(2.0, 50.0)
        val fixedThreshold = obj["fixedThreshold"]?.jsonPrimitive?.floatOrNull
            ?.takeIf { it.isFinite() && it in 1e-5f..1f }
        val minThreshold = (obj["minThreshold"]?.jsonPrimitive?.floatOrNull ?: base.minThreshold)
            .coerceIn(0f, 1f)
        val tubeId = obj["tubeId"]?.jsonPrimitive?.contentOrNull
        val tube = tubeId?.let { id -> TubePresets.ALL.firstOrNull { it.id == id } }
        val customCpm = obj["customCpmPerMicroSvH"]?.jsonPrimitive?.doubleOrNull
            ?.takeIf { it.isFinite() && it > 0.0 }
        val calibration = when {
            tube != null -> tube.calibration
            customCpm != null -> CountCalibration.custom(customCpm)
            else -> TubePresets.DEFAULT.calibration
        }
        val phaChannels = (obj["phaChannels"]?.jsonPrimitive?.intOrNull ?: base.pha.channels).coerceIn(64, 16_384)
        val phaEstimator = obj["phaEstimator"]?.jsonPrimitive?.contentOrNull
            ?.let { name -> HeightEstimator.entries.firstOrNull { it.name == name } }
            ?: base.pha.estimator
        val phaCal = (obj["phaCalibration"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.doubleOrNull }
            ?.takeIf { it.size in 1..3 && it.all { v -> v.isFinite() } }
            ?.let { coeffs -> EnergyCalibration(coeffs) }
        val scintillatorSensitivity = obj["scintillatorSensitivity"]?.jsonPrimitive?.doubleOrNull
            ?.takeIf { it.isFinite() && it > 0.0 }
        val label = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val processing = base.copy(
            polarity = polarity,
            thresholdSigma = thresholdSigma,
            fixedThreshold = fixedThreshold,
            minThreshold = minThreshold,
            deadTimeUs = (obj["deadTimeUs"]?.jsonPrimitive?.doubleOrNull ?: base.deadTimeUs).coerceAtLeast(0.0),
            highPassHz = (obj["highPassHz"]?.jsonPrimitive?.doubleOrNull ?: base.highPassHz).coerceAtLeast(1.0),
            minWidthUs = (obj["minWidthUs"]?.jsonPrimitive?.doubleOrNull ?: base.minWidthUs).coerceAtLeast(0.0),
            maxWidthUs = (obj["maxWidthUs"]?.jsonPrimitive?.doubleOrNull ?: base.maxWidthUs).coerceAtLeast(10.0),
            intervalMs = (obj["intervalMs"]?.jsonPrimitive?.intOrNull?.toLong() ?: base.intervalMs).coerceIn(100L, 10_000L),
            calibration = calibration,
            pha = PhaSettings(channels = phaChannels, estimator = phaEstimator, calibration = phaCal),
        )
        AudioInputSettings(
            processing = processing,
            tube = tube,
            label = label,
            scintillatorSensitivity = scintillatorSensitivity,
        )
    }.getOrNull()
}
