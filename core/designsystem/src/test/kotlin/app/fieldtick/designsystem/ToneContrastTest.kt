package app.fieldtick.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** Text on the container colours used by FtBanner / FtStatusChip / FtMetricTile must reach WCAG AA (4.5:1). */
class ToneContrastTest {
    private fun ratio(a: Color, b: Color): Double {
        val l1 = a.luminance().toDouble(); val l2 = b.luminance().toDouble()
        return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
    }

    private fun check(name: String, scheme: androidx.compose.material3.ColorScheme) {
        val dark = scheme.surface.luminance() < 0.5f
        val alpha = if (dark) 0.12f else 0.16f
        fun tint(accent: Color) = accent.copy(alpha = alpha).compositeOver(scheme.surfaceContainerHigh)
        val pairs = mapOf(
            "ok" to (tint(LevelColors.calm) to scheme.onSurface),
            "warn" to (tint(LevelColors.notice) to scheme.onSurface),
            "error" to (scheme.errorContainer to scheme.onErrorContainer),
            "neutral" to (scheme.surfaceContainerHighest to scheme.onSurface),
            "offline" to (scheme.surfaceContainerHighest to scheme.onSurfaceVariant),
            "syncing" to (scheme.secondaryContainer to scheme.onSecondaryContainer),
        )
        pairs.forEach { (tone, p) ->
            assertWithMessage("$name $tone contrast").that(ratio(p.first, p.second)).isAtLeast(4.5)
        }
    }

    @Test fun light() = check("light", FieldTickPalettes.light)
    @Test fun dark() = check("dark", FieldTickPalettes.dark)
}
