package app.fieldtick.spectrum.calibration

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtChartStroke
import app.fieldtick.designsystem.rememberFtChartStyle
import app.fieldtick.model.chart.Axis
import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.spectrum.R
import kotlin.math.max
import kotlin.math.sqrt

/** A vertical marker at a channel; [dashed] markers show where the *current* calibration expects a line. */
data class ChartMarker(val channel: Double, val dashed: Boolean, val selected: Boolean = false)

/**
 * Counts per channel (square-root scale, so weak peaks next to strong ones stay visible) with peak position
 * markers. Tapping reports the channel under the finger when [onTapChannel] is set.
 */
@Composable
fun CalibrationChart(
    counts: DoubleArray,
    markers: List<ChartMarker>,
    description: String,
    modifier: Modifier = Modifier,
    onTapChannel: ((Double) -> Unit)? = null,
    /** The energy axis (keV) is drawn from this calibration; without it only the channel axis shows. */
    calibration: EnergyCalibration? = null,
) {
    val measurer = rememberTextMeasurer()
    val style = rememberFtChartStyle()
    val axisStyle = style.axisText
    val unitKeV = stringResource(R.string.ec_axis_kev)
    val unitChannel = stringResource(R.string.ec_axis_channel)
    val line = style.axis
    val oldColor = MaterialTheme.colorScheme.outline
    val newColor = MaterialTheme.colorScheme.primary
    val selColor = MaterialTheme.colorScheme.tertiary
    val grid = style.grid
    // Trim the first channels (electronic noise edge) from the vertical scale.
    val scale = remember(counts) {
        val from = (counts.size / 40).coerceAtLeast(1)
        var m = 1.0
        for (i in from until counts.size) m = max(m, counts[i])
        sqrt(m)
    }
    val tap = if (onTapChannel != null) {
        Modifier.pointerInput(counts.size, onTapChannel) {
            detectTapGestures { p -> onTapChannel((p.x / size.width * (counts.size - 1)).toDouble()) }
        }
    } else Modifier
    val axisRows = if (calibration != null) 2 else 1
    // The axis rows grow with the text (large font scales), so the keV and the channel rows never print over each other.
    val rowHeight = with(androidx.compose.ui.platform.LocalDensity.current) { max(18.dp.toPx(), measurer.measure("0", axisStyle).size.height + 4.dp.toPx()).toDp() }
    Canvas(modifier.fillMaxWidth().height(200.dp + rowHeight * axisRows).semantics { contentDescription = description }.then(tap)) {
        val w = size.width
        val axisH = rowHeight.toPx() * axisRows
        val h = size.height - axisH
        val n = counts.size
        if (n < 2) return@Canvas
        for (k in 1..3) drawLine(grid, Offset(0f, h * k / 4f), Offset(w, h * k / 4f), strokeWidth = FtChartStroke.hairline.toPx())
        val path = Path()
        val step = max(1, n / w.toInt().coerceAtLeast(1))
        var i = 0
        var first = true
        while (i < n) {
            var s = 0.0
            var c = 0
            for (j in i until minOf(n, i + step)) { s += counts[j]; c++ }
            val v = (sqrt(maxOf(s / c, 0.0)) / scale).coerceIn(0.0, 1.05)
            val x = i.toFloat() / (n - 1) * w
            val y = (h - v.toFloat() * h * 0.95f)
            if (first) { path.moveTo(x, y); first = false } else path.lineTo(x, y)
            i += step
        }
        drawPath(path, line, style = Stroke(width = FtChartStroke.line.toPx()))
        for (m in markers) {
            if (m.channel < 0 || m.channel > n - 1) continue
            val x = (m.channel / (n - 1)).toFloat() * w
            val color = when { m.selected -> selColor; m.dashed -> oldColor; else -> newColor }
            // The selected peak also gets a band, so it stands out from the other markers without reading any text.
            if (m.selected) drawRect(style.band(selColor), Offset(x - 0.012f * w, 0f), androidx.compose.ui.geometry.Size(0.024f * w, h))
            drawLine(
                color, Offset(x, 0f), Offset(x, h),
                strokeWidth = (if (m.selected) FtChartStroke.markerSelected else FtChartStroke.marker).toPx(),
                pathEffect = if (m.dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())) else null,
            )
        }
        // Axes: energy row (when a calibration is known) and channel row, ticks at round numbers.
        fun row(index: Int, unit: String, ticks: List<Pair<Double, String>>) {
            val y = h + rowHeight.toPx() * index + 2.dp.toPx()
            val unitLayout = measurer.measure(unit, axisStyle)
            val unitX = w - unitLayout.size.width
            drawText(unitLayout, topLeft = Offset(unitX, y))
            for ((channel, label) in ticks) {
                val x = (channel / (n - 1)).toFloat() * w
                drawLine(line, Offset(x, h), Offset(x, h + 3.dp.toPx()), strokeWidth = FtChartStroke.hairline.toPx())
                val l = measurer.measure(label, axisStyle)
                val lx = (x - l.size.width / 2f).coerceIn(0f, w - l.size.width)
                if (lx + l.size.width < unitX - 6.dp.toPx()) drawText(l, topLeft = Offset(lx, y))
            }
        }
        var rowIndex = 0
        if (calibration != null) {
            val e0 = calibration.energyKeV(0.0)
            val e1 = calibration.energyKeV((n - 1).toDouble())
            if (e1 > e0) {
                val ticks = Axis.niceTicks(max(e0, 0.0), e1, TICK_DIVISIONS).mapNotNull { e -> calibration.channel(e)?.takeIf { it in 0.0..(n - 1).toDouble() }?.let { it to tickLabel(e) } }
                row(rowIndex++, unitKeV, ticks)
            }
        }
        row(rowIndex, unitChannel, Axis.niceTicks(0.0, (n - 1).toDouble(), TICK_DIVISIONS).map { it to tickLabel(it) })
    }
}

/** About four to six round-number ticks over the axis (7 divisions, rounded up to a nice step). */
private const val TICK_DIVISIONS = 7

/** Labels with at most three significant digits: 250, 1.5k. */
internal fun tickLabel(v: Double): String = when {
    v >= 1000 -> java.util.Locale.getDefault().let { String.format(it, "%.3g", v / 1000).trimEnd('0').trimEnd('.', ',') + "k" }
    else -> String.format(java.util.Locale.getDefault(), "%.0f", v)
}
