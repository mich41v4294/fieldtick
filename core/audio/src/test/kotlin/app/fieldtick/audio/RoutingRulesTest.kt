package app.fieldtick.audio

import android.media.AudioDeviceInfo
import android.view.KeyEvent
import app.fieldtick.audio.media.HeadsetButtonController
import app.fieldtick.audio.media.HeadsetGesture
import app.fieldtick.audio.synth.Earcon
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Pure decision tables of the Android-facing classes (no framework calls involved). */
class RoutingRulesTest {

    @Test
    fun airPodsKeysMapToGestures() {
        // AVRCP passthrough delivers PLAY or PAUSE for a single squeeze, never PLAY_PAUSE.
        assertThat(HeadsetButtonController.gestureFor(KeyEvent.KEYCODE_MEDIA_PLAY)).isEqualTo(HeadsetGesture.SINGLE)
        assertThat(HeadsetButtonController.gestureFor(KeyEvent.KEYCODE_MEDIA_PAUSE)).isEqualTo(HeadsetGesture.SINGLE)
        assertThat(HeadsetButtonController.gestureFor(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)).isEqualTo(HeadsetGesture.SINGLE)
        assertThat(HeadsetButtonController.gestureFor(KeyEvent.KEYCODE_HEADSETHOOK)).isEqualTo(HeadsetGesture.SINGLE)
        assertThat(HeadsetButtonController.gestureFor(KeyEvent.KEYCODE_MEDIA_NEXT)).isEqualTo(HeadsetGesture.DOUBLE)
        assertThat(HeadsetButtonController.gestureFor(KeyEvent.KEYCODE_MEDIA_PREVIOUS)).isEqualTo(HeadsetGesture.TRIPLE)
        assertThat(HeadsetButtonController.gestureFor(KeyEvent.KEYCODE_VOLUME_UP)).isNull()
    }

    @Test
    fun alertEarcons() {
        fun e(kind: AlertKind, level: AlarmLevel) = AudioOutputs.earconFor(AudioAlert(kind, level))
        assertThat(e(AlertKind.DOSE_RATE, AlarmLevel.NOTICE)).isEqualTo(Earcon.NOTICE)
        assertThat(e(AlertKind.DOSE_RATE, AlarmLevel.WARNING)).isEqualTo(Earcon.WARNING)
        assertThat(e(AlertKind.DOSE_RATE, AlarmLevel.DANGER)).isEqualTo(Earcon.DANGER)
        assertThat(e(AlertKind.HOTSPOT, AlarmLevel.NOTICE)).isEqualTo(Earcon.HOTSPOT)
        assertThat(e(AlertKind.NO_DATA, AlarmLevel.WARNING)).isEqualTo(Earcon.CONNECTION_LOST)
        assertThat(e(AlertKind.CONNECTION_LOST, AlarmLevel.CONNECTION_LOST)).isEqualTo(Earcon.CONNECTION_LOST)
        assertThat(e(AlertKind.CONNECTION_RESTORED, AlarmLevel.NONE)).isEqualTo(Earcon.CONNECTION_RESTORED)
        assertThat(e(AlertKind.BACK_TO_NORMAL, AlarmLevel.NONE)).isEqualTo(Earcon.BACK_TO_NORMAL)
        assertThat(e(AlertKind.PHONE_BATTERY, AlarmLevel.NONE)).isNull()
    }

    @Test
    fun safetyAndSpeakerClassification() {
        fun a(kind: AlertKind, level: AlarmLevel) = AudioAlert(kind, level)
        assertThat(AudioOutputs.isSafety(a(AlertKind.DOSE_RATE, AlarmLevel.NOTICE))).isTrue()
        assertThat(AudioOutputs.isSafety(a(AlertKind.CONNECTION_LOST, AlarmLevel.NONE))).isTrue()
        assertThat(AudioOutputs.isSafety(a(AlertKind.BACK_TO_NORMAL, AlarmLevel.NOTICE))).isFalse()
        assertThat(AudioOutputs.isSafety(a(AlertKind.CONNECTION_RESTORED, AlarmLevel.NOTICE))).isFalse()
        // Speaker: radiation safety and link loss, not finds.
        assertThat(AudioOutputs.isSpeakerWorthy(a(AlertKind.DOSE_RATE, AlarmLevel.WARNING))).isTrue()
        assertThat(AudioOutputs.isSpeakerWorthy(a(AlertKind.CONNECTION_LOST, AlarmLevel.CONNECTION_LOST))).isTrue()
        assertThat(AudioOutputs.isSpeakerWorthy(a(AlertKind.HOTSPOT, AlarmLevel.WARNING))).isFalse()
        assertThat(AudioOutputs.isSpeakerWorthy(a(AlertKind.RELATIVE, AlarmLevel.WARNING))).isFalse()
        assertThat(AudioOutputs.isSpeakerWorthy(a(AlertKind.RELATIVE, AlarmLevel.DANGER))).isTrue()
    }

    @Test
    fun headsetTypes() {
        assertThat(AudioEngine.isHeadset(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)).isTrue()
        assertThat(AudioEngine.isHeadset(AudioDeviceInfo.TYPE_BLE_HEADSET)).isTrue()
        assertThat(AudioEngine.isHeadset(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)).isTrue()
        assertThat(AudioEngine.isHeadset(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)).isFalse()
        assertThat(AudioEngine.isHeadset(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)).isFalse()
    }
}
