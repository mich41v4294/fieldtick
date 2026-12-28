package app.fieldtick.ui.pip

import app.fieldtick.model.DisplayConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** When Home shrinks the app into a picture-in-picture window on its own (like a video player while a video plays). */
class PipPolicyTest {
    private val all = PipPolicy.Inputs(
        settingOn = true,
        deviceSupports = true,
        systemAllows = true,
        shellReady = true,
        surveyRunning = true,
    )

    @Test fun `auto-enters while a survey runs and everything allows it`() {
        assertThat(PipPolicy.shouldAutoEnter(all)).isTrue()
    }

    @Test fun `no survey means Home behaves normally`() {
        assertThat(PipPolicy.shouldAutoEnter(all.copy(surveyRunning = false))).isFalse()
    }

    @Test fun `the user's setting turns it off`() {
        assertThat(PipPolicy.shouldAutoEnter(all.copy(settingOn = false))).isFalse()
    }

    @Test fun `the system's per-app switch and a device without the feature turn it off`() {
        assertThat(PipPolicy.shouldAutoEnter(all.copy(systemAllows = false))).isFalse()
        assertThat(PipPolicy.shouldAutoEnter(all.copy(deviceSupports = false))).isFalse()
    }

    @Test fun `never during first run or before the settings are read`() {
        assertThat(PipPolicy.shouldAutoEnter(all.copy(shellReady = false))).isFalse()
    }

    @Test fun `the setting is on by default`() {
        assertThat(DisplayConfig().pictureInPicture).isTrue()
    }

    @Test fun `the window shape is within what the system accepts`() {
        // PictureInPictureParams rejects ratios outside 1:2.39 .. 2.39:1.
        val ratio = PipPolicy.ASPECT_WIDTH.toDouble() / PipPolicy.ASPECT_HEIGHT
        assertThat(ratio).isAtLeast(1 / 2.39)
        assertThat(ratio).isAtMost(2.39)
    }
}
