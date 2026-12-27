package app.fieldtick.demo

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import org.junit.Test
import org.junit.runner.RunWith

/**
 * FGS type microphone: counting clicks / pulses of an audio-input detector (a Geiger counter's output plugged into
 * the phone, or its clicks heard by the built-in microphone). Started by the user, in the foreground only.
 *
 * Needs (record.sh does it): RECORD_AUDIO revoked before the run so the prompt appears.
 */
@DemoVideo
@RunWith(AndroidJUnit4::class)
class MicrophoneDemo {
    private val d = Demo()

    @Test
    fun microphoneDemo() {
        d.launchApp()
        d.caption("Audio-input detectors count clicks through the microphone or a cable", 3_000)
        d.passOnboardingTo(d.str("ft_setup_ready_finish"))
        d.tapRequired(d.text(d.str("ft_setup_ready_finish")), "Start using FieldTick")
        d.pause(2_000)

        d.caption("Live tab: Connect detector", 2_000)
        d.tapRequired(d.text(d.str("live_connect")), "Connect detector")
        d.pause(1_500)
        d.caption("Connect sheet: choose the Audio tab", 2_000)
        d.tapRequired(d.text(d.str("ft_connect_tab_audio")), "Audio tab")
        d.pause(1_500)

        d.caption("Microphone access is requested only for this feature", 3_000)
        if (d.tap(d.text(d.str("ft_setup_connect_grant")), 5_000)) {
            d.pause(1_500)
            d.allowPermissionDialog()
            d.pause(1_500)
        }

        d.caption("The user taps the input to start counting", 2_500)
        val started = d.tap(d.text(d.str("ft_connect_audio_builtin")), 6_000) ||
            d.tap(d.text(d.str("ap_kind_builtin")), 3_000)
        check(started) { "demo step failed: choose the built-in microphone input" }
        d.pause(5_000)
        d.caption("Counting: live count rate from the audio input", 6_000)

        d.caption("The microphone indicator and the notification show it is listening", 1_500)
        d.openShade(5_000)
        d.closeShade()

        d.caption("Stopping from the notification ends the microphone use", 2_500)
        d.openShade(1_500)
        d.tap(d.anyOf(d.str("ft_notif_stop")), 5_000)
        d.pause(2_000)
        d.closeShade()
        d.caption("Stopped: nothing is recorded or sent anywhere", 3_500)
    }
}
