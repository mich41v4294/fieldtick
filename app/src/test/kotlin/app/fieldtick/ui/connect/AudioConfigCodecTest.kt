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
import app.fieldtick.detector.DetectorConfigStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Test

class AudioConfigCodecTest {

    private class FakeDetectorConfigStore : DetectorConfigStore {
        private val items = MutableStateFlow<Map<String, CustomDetectorConfig>>(emptyMap())
        override fun observeAll(): Flow<List<CustomDetectorConfig>> = items.map { it.values.toList() }
        override suspend fun list(): List<CustomDetectorConfig> = items.value.values.toList()
        override suspend fun get(id: String): CustomDetectorConfig? = items.value[id]
        override suspend fun save(config: CustomDetectorConfig) { items.value = items.value + (config.id to config) }
        override suspend fun delete(id: String) { items.value = items.value - id }
    }

    @Test fun `round-trips wired pulse settings with preset tube`() = runTest {
        val store = FakeDetectorConfigStore()
        val original = AudioInputSettings(
            processing = AudioPulseConfig.defaults(InputMode.WIRED_PULSES).copy(
                polarity = Polarity.NEGATIVE,
                thresholdSigma = 7.5,
                fixedThreshold = 0.042f,
                calibration = TubePresets.LND_7317.calibration,
            ),
            tube = TubePresets.LND_7317,
            label = "Pancake cable",
        )
        store.save(AudioConfigCodec.toCustomConfig(original))
        val restored = AudioConfigCodec.fromCustomConfig(store.get(AudioConfigCodec.DEFAULT_CONFIG_ID)!!)!!
        assertThat(restored.processing.mode).isEqualTo(InputMode.WIRED_PULSES)
        assertThat(restored.processing.polarity).isEqualTo(Polarity.NEGATIVE)
        assertThat(restored.processing.thresholdSigma).isEqualTo(7.5)
        assertThat(restored.processing.fixedThreshold).isWithin(1e-5f).of(0.042f)
        assertThat(restored.tube?.id).isEqualTo(TubePresets.LND_7317.id)
        assertThat(restored.label).isEqualTo("Pancake cable")
    }

    @Test fun `round-trips spectrum mode with sensitivity and energy calibration`() {
        val original = AudioInputSettings(
            processing = AudioPulseConfig.defaults(InputMode.PULSE_HEIGHT_SPECTRUM).copy(
                pha = PhaSettings(
                    channels = 2048,
                    estimator = HeightEstimator.PEAK,
                    calibration = EnergyCalibration(listOf(-2.5, 1.45)),
                ),
            ),
            tube = null,
            label = "GS-PRO NaI",
            scintillatorSensitivity = 320.0,
        )
        val envelope = AudioConfigCodec.toCustomConfig(original)
        assertThat(envelope.driverId).isEqualTo(AudioInputDriver.ID)
        val restored = AudioConfigCodec.fromCustomConfig(envelope)!!
        assertThat(restored.processing.mode).isEqualTo(InputMode.PULSE_HEIGHT_SPECTRUM)
        assertThat(restored.scintillatorSensitivity).isEqualTo(320.0)
        assertThat(restored.processing.pha.channels).isEqualTo(2048)
        assertThat(restored.processing.pha.estimator).isEqualTo(HeightEstimator.PEAK)
        assertThat(restored.processing.pha.calibration?.coefficients).containsExactly(-2.5, 1.45).inOrder()
    }

    @Test fun `round-trips custom tube factor without preset`() {
        val original = AudioInputSettings(
            processing = AudioPulseConfig.defaults(InputMode.ACOUSTIC).copy(
                calibration = CountCalibration.custom(220.0),
            ),
            tube = null,
            label = "Custom click counter",
        )
        val restored = AudioConfigCodec.fromCustomConfig(AudioConfigCodec.toCustomConfig(original))!!
        assertThat(restored.tube).isNull()
        assertThat(restored.processing.calibration.cpmPerMicroSvH).isWithin(0.01).of(220.0)
    }

    @Test fun `ignores non-audio driver configs`() {
        val other = CustomDetectorConfig(id = "x", driverId = "line-geiger", displayName = "MightyOhm", configJson = "{}")
        assertThat(AudioConfigCodec.fromCustomConfig(other)).isNull()
    }
}
