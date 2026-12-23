package app.fieldtick.audiopulse.android

import android.media.AudioDeviceInfo
import app.fieldtick.audiopulse.AudioPulseConfig
import app.fieldtick.audiopulse.Codec
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.PulseTrain
import app.fieldtick.audiopulse.RectPulse
import app.fieldtick.audiopulse.SyntheticSignal
import app.fieldtick.audiopulse.ThresholdCalibrator
import app.fieldtick.audiopulse.TickOutputRoute
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidHelpersTest {
    @Test
    fun sampleRatePlanning() {
        assertThat(SampleRatePlanner.candidates(InputMode.WIRED_PULSES, emptyList())).containsExactly(48_000, 44_100).inOrder()
        assertThat(SampleRatePlanner.candidates(InputMode.PULSE_HEIGHT_SPECTRUM, listOf(44_100, 48_000, 96_000))).containsExactly(96_000, 48_000, 44_100).inOrder()
        assertThat(SampleRatePlanner.candidates(InputMode.WIRED_PULSES, listOf(32_000))).containsExactly(32_000)
    }

    @Test
    fun tickRouteFromOutputs() {
        assertThat(AudioInputDevices.routeOf(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))).isEqualTo(TickOutputRoute.PHONE_SPEAKER)
        assertThat(AudioInputDevices.routeOf(listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))).isEqualTo(TickOutputRoute.OTHER_DEVICE)
        assertThat(AudioInputDevices.routeOf(listOf(AudioDeviceInfo.TYPE_USB_HEADSET))).isEqualTo(TickOutputRoute.WIRED_SAME_ADAPTER)
        assertThat(AudioInputDevices.routeOf(emptyList())).isEqualTo(TickOutputRoute.NONE)
        assertThat(AudioInputDevices.kindOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)).isNull()
        assertThat(AudioInputDevices.kindOf(AudioDeviceInfo.TYPE_USB_HEADSET)).isEqualTo(InputKind.USB_HEADSET)
    }

    @Test
    fun monitorShowsScopeRateAndCalibrates() = runTest {
        val s = SyntheticSignal(48_000, 3, Codec(noiseRms = 3e-4, oversample = 2))
        s.add(PulseTrain(5.0, RectPulse(100e-6), amplitude = 0.2))
        val src = FakePcmSource(backgroundScope, s)
        val m = AudioInputMonitor()
        val cfg = AudioPulseConfig.defaults(InputMode.WIRED_PULSES)
        m.start(src, cfg)
        advanceTimeBy(3_000); runCurrent()
        assertThat(m.state.value.scope).isNotNull()
        assertThat(m.state.value.last).isNotNull()
        m.calibrate(cfg, durationS = 10.0)
        advanceTimeBy(5_000); runCurrent()
        assertThat(m.state.value.calibrationProgress!!).isWithin(0.15).of(0.5)
        advanceTimeBy(6_000); runCurrent()
        assertThat(m.state.value.calibration!!.verdict).isEqualTo(ThresholdCalibrator.Verdict.GOOD)
        m.stop()
        assertThat(src.stopped).isTrue()
    }
}
