package app.fieldtick.designsystem

import androidx.compose.ui.graphics.toArgb
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette
import app.fieldtick.model.LevelPalette.Variant
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class LevelPaletteContrastTest {
    private fun surfaces(variant: Variant): List<Int> = when (variant) {
        Variant.LIGHT -> listOf(FieldTickPalettes.light, sunlightColorScheme()).flatMap {
            listOf(it.surface, it.surfaceContainerLow, it.surfaceContainer, it.surfaceContainerHigh, it.surfaceContainerHighest)
        }
        Variant.DARK -> listOf(FieldTickPalettes.dark).flatMap {
            listOf(it.surface, it.surfaceContainerLow, it.surfaceContainer, it.surfaceContainerHigh, it.surfaceContainerHighest)
        }
        Variant.ON_BLACK -> listOf(androidx.compose.ui.graphics.Color.Black)
    }.map { it.toArgb() }

    @Test
    fun `level colours are graphical objects with at least 3 to 1 on their surfaces`() {
        for (variant in Variant.entries) for (level in AlarmLevel.entries) for (surface in surfaces(variant)) {
            val ratio = LevelPalette.contrast(LevelPalette.color(level, variant), surface)
            assertWithMessage("$variant $level on ${Integer.toHexString(surface)}").that(ratio).isAtLeast(3.0)
        }
    }

    @Test
    fun `ink on a filled level colour meets 4_5 to 1`() {
        for (variant in Variant.entries) for (level in AlarmLevel.entries) {
            val ratio = LevelPalette.contrast(LevelPalette.ink(level, variant), LevelPalette.color(level, variant))
            assertWithMessage("$variant $level").that(ratio).isAtLeast(4.5)
        }
    }

    /** Colour-blind check, roughly: the severity steps differ in lightness, so they stay apart without hue. */
    @Test
    fun `adjacent severity levels differ in lightness`() {
        val steps = listOf(AlarmLevel.NONE, AlarmLevel.NOTICE, AlarmLevel.WARNING, AlarmLevel.DANGER)
        for (variant in Variant.entries) for ((a, b) in steps.zipWithNext()) {
            val ratio = LevelPalette.contrast(LevelPalette.color(a, variant), LevelPalette.color(b, variant))
            assertWithMessage("$variant $a vs $b").that(ratio).isAtLeast(1.1)
        }
    }

    @Test
    fun `design system level colours come from the shared palette`() {
        assertThat(LevelColors.of(AlarmLevel.DANGER).toArgb()).isEqualTo(LevelPalette.color(AlarmLevel.DANGER, Variant.LIGHT))
        assertThat(LevelColors.of(AlarmLevel.DANGER, dark = true).toArgb()).isEqualTo(LevelPalette.color(AlarmLevel.DANGER, Variant.DARK))
    }
}
