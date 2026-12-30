package app.fieldtick.spectrum

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.fieldtick.designsystem.FtChartAlpha
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.signal.spectrum.SourceHint

/**
 * Plot palette. Series colours are fixed and semantic (derived from the colour-blind-safe Okabe–Ito set) so
 * "uranium green / thorium vermilion / potassium purple" mean the same thing everywhere and never come from
 * the wallpaper. Thorium deliberately avoids the alarm reds of LevelColors. Chrome colours (main trace,
 * grid, text) follow the Material colour scheme.
 */
@Immutable
data class SpectrumColors(
    val dark: Boolean,
    val highContrast: Boolean,
    val trace: Color,
    val traceFillTop: Color,
    val traceFillBottom: Color,
    val background: Color,
    val compare: Color,
    val grid: Color,
    val axisText: Color,
    val text: Color,
    val crosshair: Color,
    val bubble: Color,
    val bubbleText: Color,
    val peakLabelBg: Color,
    val zeroLine: Color,
    /** Text on a solid series-coloured pill. */
    val onSeries: Color,
) {
    fun series(s: Series): Color = seriesColor(s, dark)

    /** Lighter tint for bands (ROI shading, resolution bands). */
    fun seriesBand(s: Series): Color = series(s).copy(alpha = if (highContrast) 0.20f else if (dark) 0.16f else 0.11f)

    companion object {
        fun seriesColor(s: Series, dark: Boolean): Color = if (dark) when (s) {
            Series.U238 -> Color(0xFF4FD1A5)
            Series.TH232 -> Color(0xFFFF8F5A)
            Series.K40 -> Color(0xFFE59AD2)
            Series.CS137 -> Color(0xFF79BFF2)
            Series.AM241 -> Color(0xFFF2C14E)
            Series.U235 -> Color(0xFFB9D46A)
        } else when (s) {
            Series.U238 -> Color(0xFF00805F)
            Series.TH232 -> Color(0xFFC24400)
            Series.K40 -> Color(0xFF9C3F87)
            Series.CS137 -> Color(0xFF0A62AA)
            Series.AM241 -> Color(0xFF8F6400)
            Series.U235 -> Color(0xFF5F7A00)
        }

        fun hintSeries(h: SourceHint): Series? = when (h) {
            SourceHint.NONE -> null
            SourceHint.POTASSIUM -> Series.K40
            SourceHint.URANIUM -> Series.U238
            SourceHint.THORIUM -> Series.TH232
            SourceHint.URANIUM_THORIUM -> Series.U238
            SourceHint.CESIUM_137 -> Series.CS137
        }

        fun from(scheme: ColorScheme, highContrast: Boolean): SpectrumColors {
            val dark = scheme.surface.luminance() < 0.4f
            return SpectrumColors(
                dark = dark,
                highContrast = highContrast,
                trace = scheme.primary,
                traceFillTop = scheme.primary.copy(alpha = if (highContrast) 0.42f else if (dark) 0.34f else 0.26f),
                traceFillBottom = scheme.primary.copy(alpha = if (highContrast) 0.10f else 0.03f),
                background = scheme.onSurfaceVariant.copy(alpha = if (highContrast) 1f else 0.85f),
                compare = scheme.tertiary,
                grid = scheme.outlineVariant.copy(alpha = if (highContrast) 1f else FtChartAlpha.grid),
                axisText = if (highContrast) scheme.onSurface else scheme.onSurfaceVariant,
                text = scheme.onSurface,
                crosshair = scheme.onSurface.copy(alpha = if (highContrast) 1f else FtChartAlpha.cursor),
                bubble = scheme.inverseSurface,
                bubbleText = scheme.inverseOnSurface,
                peakLabelBg = scheme.surfaceContainerHigh.copy(alpha = 0.92f),
                zeroLine = scheme.outline,
                onSeries = if (dark) Color(0xFF101418) else Color.White,
            )
        }
    }
}

@Composable
internal fun rememberSpectrumColors(highContrast: Boolean): SpectrumColors {
    val scheme = MaterialTheme.colorScheme
    return remember(scheme, highContrast) { SpectrumColors.from(scheme, highContrast) }
}
