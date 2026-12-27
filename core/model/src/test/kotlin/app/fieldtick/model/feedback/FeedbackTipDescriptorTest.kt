package app.fieldtick.model.feedback

import app.fieldtick.model.SettingsRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FeedbackTipDescriptorTest {
    @Test fun tipStateHasDescriptorsAndQuietDefaults() {
        val keys = SettingsRegistry.all.map { it.key }
        assertThat(keys).containsAtLeast("appStarts", "feedbackTipDismissed")
        assertThat(SettingsRegistry.UiDefaults.APP_STARTS).isEqualTo(0)
        assertThat(SettingsRegistry.UiDefaults.FEEDBACK_TIP_DISMISSED).isFalse()
    }
}
