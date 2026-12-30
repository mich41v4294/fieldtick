package app.fieldtick.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Stroke widths of hand-drawn charts, always in dp: convert with `toPx()` inside the draw scope. A raw pixel width (`1f`, `3f`)
 * is a hair on a high-density screen and a blob on a low one.
 */
object FtChartStroke {
    /** Grid lines, axis ticks, the zero line. */
    val hairline: Dp = 1.dp

    /** Threshold, background and cursor lines. */
    val guide: Dp = 1.5.dp

    /** The data line. */
    val line: Dp = 2.dp

    /** The data line in sunlight mode (outlines instead of tints). */
    val lineSunlight: Dp = 3.dp

    /** Lines made of many short segments (a route coloured by dose, a station history). */
    val lineDense: Dp = 2.5.dp

    /** A vertical marker (a peak position) and the selected one. */
    val marker: Dp = 3.dp
    val markerSelected: Dp = 4.dp
}

/** Alpha steps of chart chrome; strong colours (level lines, the data line) keep their own full alpha. */
object FtChartAlpha {
    /** Horizontal grid lines (and the sunlight variant, which must stay visible in glare). */
    const val grid: Float = FtAlpha.subtle
    const val gridSunlight: Float = 0.9f

    /** Vertical grid lines, quieter than the horizontal ones so labels line up without a lattice. */
    const val gridMinor: Float = 0.35f

    /** Fill under a line or between a band's edges. */
    const val band: Float = 0.2f
    const val bandSunlight: Float = 0.3f

    /** Cursor and scrub lines. */
    const val cursor: Float = FtAlpha.medium
}

/**
 * The look of a hand-drawn chart in one place (grid, axis text, cursor, bands, stroke widths), so the nine canvas charts
 * of the app read as one family. Get it with [rememberFtChartStyle]; colours come from the Material scheme and
 * [LocalSunlightMode], strokes from [FtChartStroke]. Data colours (level colours, series colours) stay with the chart.
 */
@Immutable
class FtChartStyle(
    val sunlight: Boolean,
    /** Horizontal grid lines. */
    val grid: Color,
    /** Vertical grid lines. */
    val gridMinor: Color,
    /** Axis ticks and the axis line. */
    val axis: Color,
    /** Tick and axis labels: label small, tabular numbers, [axis] colour. */
    val axisText: TextStyle,
    /** Scrub and cursor lines. */
    val cursor: Color,
    /** The data line colour of a single-colour chart. */
    val line: Color,
    /** The halo behind a marker dot, so it stays visible on the data line. */
    val halo: Color,
    /** Alpha of a band or area under a line. */
    val bandAlpha: Float,
    val lineWidth: Dp,
) {
    /** [color] as a band or area fill. */
    fun band(color: Color): Color = color.copy(alpha = bandAlpha)
}

/** Tabular (equal width) digits, for numbers that line up or change in place. */
fun TextStyle.ftNumeric(): TextStyle = copy(fontFeatureSettings = "tnum")

/** The chart style for the current theme; [sunlight] defaults to the app-wide sunlight mode (the Live screen passes its own). */
@Composable
fun rememberFtChartStyle(sunlight: Boolean = LocalSunlightMode.current): FtChartStyle {
    val scheme = MaterialTheme.colorScheme
    val label = MaterialTheme.typography.labelSmall
    return remember(scheme, label, sunlight) {
        FtChartStyle(
            sunlight = sunlight,
            grid = scheme.outlineVariant.copy(alpha = if (sunlight) FtChartAlpha.gridSunlight else FtChartAlpha.grid),
            gridMinor = scheme.outlineVariant.copy(alpha = if (sunlight) FtChartAlpha.gridSunlight else FtChartAlpha.gridMinor),
            axis = scheme.onSurfaceVariant,
            axisText = label.ftNumeric().copy(color = scheme.onSurfaceVariant),
            cursor = scheme.onSurface.copy(alpha = FtChartAlpha.cursor),
            line = scheme.primary,
            halo = scheme.surface,
            bandAlpha = if (sunlight) FtChartAlpha.bandSunlight else FtChartAlpha.band,
            lineWidth = if (sunlight) FtChartStroke.lineSunlight else FtChartStroke.line,
        )
    }
}

/** One legend entry: a [swatch] (see [FtLegendDot], [FtLegendLine]) and its label, in the chart legend's label style. */
@Composable
fun FtChartLegendItem(label: String, modifier: Modifier = Modifier, swatch: @Composable () -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs + FtSpacing.xxs)) {
        swatch()
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A 10 dp round or rounded swatch for a point-like legend entry. */
@Composable
fun FtLegendDot(color: Color, shape: Shape = CircleShape) {
    Box(Modifier.size(10.dp).clip(shape).background(color))
}

/** A short line swatch; several [colors] make a ramp (a line coloured by level). [thin] draws it as a 2 dp hairline. */
@Composable
fun FtLegendLine(colors: List<Color>, thin: Boolean = false) {
    val brush = if (colors.size > 1) Brush.horizontalGradient(colors) else SolidColor(colors.first())
    Box(Modifier.size(width = 20.dp, height = if (thin) 2.dp else 4.dp).clip(MaterialTheme.shapes.extraSmall).background(brush))
}
