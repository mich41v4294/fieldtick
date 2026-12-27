package app.fieldtick.session

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Auto-resume gating (audit D5): a remembered [Target.DriverSimulator] is only offered by the UI
 * while developer mode is on, so cold-start/service resume must not resurrect it after developer
 * mode was turned off. Every other target keeps resuming regardless of developer mode.
 */
class TargetAutoResumeTest {

    @Test
    fun rememberedDriverSimulatorIsGatedWhenDeveloperModeIsOff() {
        val t = Target.DriverSimulator("scinticore-sim")
        assertThat(t.autoResumeAllowed(developerMode = false)).isFalse()
        assertThat(t.autoResumeAllowed(developerMode = true)).isTrue()
    }

    @Test
    fun otherTargetsAreNeverGatedByDeveloperMode() {
        assertThat(Target.Simulator.autoResumeAllowed(developerMode = false)).isTrue()
        assertThat(Target.Ble("AA:BB:CC:DD:EE:FF", "WIM").autoResumeAllowed(developerMode = false)).isTrue()
        assertThat(Target.Usb("1-1", "DPU", 0x1A86, 0x7523, "scinticore").autoResumeAllowed(developerMode = false)).isTrue()
        assertThat(Target.Lan("192.168.1.5", 7601, "KC761", "kc761").autoResumeAllowed(developerMode = false)).isTrue()
        assertThat(Target.Audio(0, "mic", "Microphone").autoResumeAllowed(developerMode = false)).isTrue()
    }
}