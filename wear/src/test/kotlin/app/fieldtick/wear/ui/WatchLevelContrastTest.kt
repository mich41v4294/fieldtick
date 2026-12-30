package app.fieldtick.wear.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class WatchLevelContrastTest {
    @Test
    fun `level foreground meets WCAG AA on every fixed level color`() {
        for (level in AlarmLevel.entries) {
            val background = levelColor(level)
            val foreground = onLevelColor(level)
            val backgroundLuminance = background.luminance()
            val foregroundLuminance = foreground.luminance()
            val lighter = maxOf(backgroundLuminance, foregroundLuminance)
            val darker = minOf(backgroundLuminance, foregroundLuminance)
            val ratio = (lighter + 0.05f) / (darker + 0.05f)
            assertWithMessage("$level: $foreground on $background").that(ratio).isAtLeast(4.5f)
        }
    }

    @Test
    fun `danger uses the higher contrast dark foreground`() {
        assertThat(onLevelColor(AlarmLevel.DANGER)).isEqualTo(Color(LevelPalette.INK_DARK))
    }
}
