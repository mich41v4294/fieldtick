package app.fieldtick.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** [ftInkOn] must give at least 4.5:1 on every tone container of both schemes. */
class FtInkOnTest {
    private fun ratio(a: Color, b: Color): Double {
        val l1 = a.luminance().toDouble(); val l2 = b.luminance().toDouble()
        return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
    }

    private fun check(name: String, scheme: androidx.compose.material3.ColorScheme) {
        val alpha = if (scheme.surface.luminance() < 0.5f) FtAlpha.tintDark else FtAlpha.tintLight
        fun tint(accent: Color) = accent.copy(alpha = alpha).compositeOver(scheme.surfaceContainerHigh)
        mapOf(
            "ok" to tint(LevelColors.calm),
            "warn" to tint(LevelColors.notice),
            "error" to scheme.errorContainer,
            "neutral" to scheme.surfaceContainerHighest,
            "syncing" to scheme.secondaryContainer,
            "primary" to scheme.primary,
            "surface" to scheme.surface,
        ).forEach { (tone, bg) ->
            assertWithMessage("$name $tone").that(ratio(bg, ftInkOn(bg))).isAtLeast(4.5)
        }
    }

    @Test fun light() = check("light", FieldTickPalettes.light)
    @Test fun dark() = check("dark", FieldTickPalettes.dark)
    @Test fun extremes() {
        assertWithMessage("on white").that(ftInkOn(Color.White)).isEqualTo(FtInk)
        assertWithMessage("on black").that(ftInkOn(Color.Black)).isEqualTo(Color.White)
    }
}
