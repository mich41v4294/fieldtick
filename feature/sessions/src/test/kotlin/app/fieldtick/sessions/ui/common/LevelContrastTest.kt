package app.fieldtick.sessions.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class LevelContrastTest {
    @Test
    fun `level labels meet WCAG AA on light and dark surfaces`() {
        for (scheme in listOf(FieldTickPalettes.light, FieldTickPalettes.dark)) {
            for (level in AlarmLevel.entries) {
                val content = levelContentOn(level, scheme.surface)
                assertWithMessage("${scheme.surface} / $level").that(contrastRatio(content, scheme.surface))
                    .isAtLeast(4.5f)
            }
        }
    }

    @Test
    fun `level badge labels meet WCAG AA on tinted containers`() {
        for (scheme in listOf(FieldTickPalettes.light, FieldTickPalettes.dark)) {
            for (level in AlarmLevel.entries) {
                val container = levelContainerOn(level, scheme.surface, scheme.surfaceContainerLow)
                val content = levelContentOn(level, container)
                assertWithMessage("${scheme.surfaceContainerLow} / $level").that(contrastRatio(content, container))
                    .isAtLeast(4.5f)
            }
        }
    }

    @Test
    fun `rock state chip accents meet WCAG AA`() {
        for (scheme in listOf(FieldTickPalettes.light, FieldTickPalettes.dark)) {
            val alpha = if (scheme.surface.luminance() < 0.4f) 0.30f else 0.14f
            val accents = listOf(LevelColors.calm, scheme.error, scheme.primary, scheme.secondary)
            for (accent in accents) {
                val container = accent.copy(alpha = alpha).compositeOver(scheme.surfaceContainerLow)
                val content = readableColor(accent, container)
                assertThat(contrastRatio(content, container)).isAtLeast(4.5f)
            }
        }
    }

    @Test
    fun `readable color preserves an already readable semantic color`() {
        val background = Color(0xFFF7FBF1)
        val base = Color(0xFF191D17)
        assertThat(readableColor(base, background)).isEqualTo(base)
    }
}
