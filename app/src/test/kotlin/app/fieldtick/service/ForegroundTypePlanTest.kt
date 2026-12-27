package app.fieldtick.service

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ForegroundTypePlanTest {
    private fun plan(
        visible: Boolean, audio: Boolean, loc: Boolean = true, rec: Boolean = true,
        locHeld: Boolean = false, micHeld: Boolean = false,
    ) = ForegroundTypePlan.decide(visible, audio, loc, rec, locHeld, micHeld)

    @Test fun aBackgroundStartKeepsTheHeldMicrophone() {
        val p = plan(visible = false, audio = true, micHeld = true)
        assertThat(p).isNotNull()
        assertThat(p!!.microphone).isTrue()
    }

    @Test fun aBackgroundStartCannotAcquireTheMicrophone() {
        assertThat(plan(visible = false, audio = true)).isNull()
    }

    @Test fun aRevokedPermissionEndsAHeldMicrophone() {
        assertThat(plan(visible = false, audio = true, rec = false, micHeld = true)).isNull()
    }

    @Test fun aVisibleAudioStartTakesTheMicrophoneAndLocation() {
        assertThat(plan(visible = true, audio = true)).isEqualTo(ForegroundTypePlan(location = true, microphone = true))
    }

    @Test fun nonAudioNeverGetsTheMicrophone() {
        assertThat(plan(visible = true, audio = false, micHeld = true)!!.microphone).isFalse()
    }

    @Test fun heldLocationIsKeptInTheBackground() {
        assertThat(plan(visible = false, audio = false, locHeld = true)!!.location).isTrue()
        assertThat(plan(visible = false, audio = false)!!.location).isFalse()
    }
}
