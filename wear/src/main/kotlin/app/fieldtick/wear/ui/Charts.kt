package app.fieldtick.wear.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.ProgressIndicatorDefaults
import app.fieldtick.wear.logic.LogScale
import app.fieldtick.wear.logic.SparkPoint
import app.fieldtick.wear.logic.SparkRange
import app.fieldtick.wear.logic.finiteRuns
import app.fieldtick.wear.logic.segments
import kotlin.math.cos
import kotlin.math.sin

/** Gauge arc leaves the bottom free for the page indicator: 135° → 405° clockwise (270° sweep). */
const val GAUGE_START = 135f
private const val GAUGE_SWEEP = 270f
const val GAUGE_END = GAUGE_START + GAUGE_SWEEP

/**
 * Log-scale dose-rate gauge around the screen edge with safety-ladder ticks (0.1/1/10 µSv/h).
 * In ambient mode it is drawn as a thin outline with no fill animation.
 */
@Composable
fun DoseGauge(
    fraction: Float,
    color: Color,
    ambient: Boolean,
    modifier: Modifier = Modifier,
    strokeWidth: Dp = 10.dp,
) {
    Box(modifier.fillMaxSize()) {
        if (ambient) {
            Canvas(Modifier.fillMaxSize().padding(3.dp)) {
                val sw = 2.dp.toPx()
                val inset = sw / 2
                val arcSize = Size(size.width - sw, size.height - sw)
                drawArc(Color.Gray, GAUGE_START, GAUGE_SWEEP, false, Offset(inset, inset), arcSize, style = Stroke(sw))
                if (fraction > 0f) {
                    drawArc(Color.White, GAUGE_START, GAUGE_SWEEP * fraction, false, Offset(inset, inset), arcSize, style = Stroke(sw * 2, cap = StrokeCap.Round))
                }
            }
        } else {
            CircularProgressIndicator(
                progress = { fraction },
                // The hero text already announces the value; a log-scale percentage would confuse.
                modifier = Modifier.fillMaxSize().padding(2.dp).clearAndSetSemantics { },
                startAngle = GAUGE_START,
                endAngle = GAUGE_END,
                colors = ProgressIndicatorDefaults.colors(
                    indicatorColor = color,
                    trackColor = color.copy(alpha = 0.22f),
                ),
                strokeWidth = strokeWidth,
            )
        }
        // Tick marks for the safety ladder.
        Canvas(Modifier.fillMaxSize().padding(2.dp)) {
            val r = size.minDimension / 2
            val c = Offset(size.width / 2, size.height / 2)
            val tickColor = if (ambient) Color.Gray else Color.White.copy(alpha = 0.7f)
            for (v in LogScale.DOSE_TICKS) {
                val a = Math.toRadians((GAUGE_START + GAUGE_SWEEP * LogScale.DOSE_RATE.fraction(v)).toDouble())
                val outer = r - 1.dp.toPx()
                val inner = r - strokeWidth.toPx() - 3.dp.toPx()
                drawLine(
                    tickColor,
                    Offset(c.x + (cos(a) * inner).toFloat(), c.y + (sin(a) * inner).toFloat()),
                    Offset(c.x + (cos(a) * outer).toFloat(), c.y + (sin(a) * outer).toFloat()),
                    strokeWidth = 2.dp.toPx(),
                )
            }
        }
    }
}

/** Inner ring for a running rock measurement (0..1). */
@Composable
fun RockRing(progress: Float, modifier: Modifier = Modifier) {
    CircularProgressIndicator(
        progress = { progress.coerceIn(0f, 1f) },
        modifier = modifier.fillMaxSize().padding(16.dp).clearAndSetSemantics { },
        startAngle = GAUGE_START,
        endAngle = GAUGE_END,
        colors = ProgressIndicatorDefaults.colors(
            indicatorColor = Color(0xFF7FD3FF),
            trackColor = Color(0xFF7FD3FF).copy(alpha = 0.18f),
        ),
        strokeWidth = 5.dp,
    )
}

/**
 * Sparkline of the received values; gaps > 5 s break the line. [baseline] (e.g. background)
 * is drawn as a dashed line.
 */
@Composable
fun Sparkline(
    points: List<SparkPoint>,
    nowMs: Long,
    windowMs: Long,
    useCps: Boolean,
    color: Color,
    baseline: Float?,
    modifier: Modifier = Modifier,
) {
    val values = points.map { if (useCps) it.cps else it.doseRate }
    val range = SparkRange.of(
        values,
        minAbsSpan = if (useCps) 4f else 0.02f,
        minRelSpan = 0.3f,
        baseline = baseline,
    )
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawLine(color.copy(alpha = 0.25f), Offset(0f, h), Offset(w, h), strokeWidth = 1.dp.toPx())
        if (range == null || points.isEmpty()) return@Canvas
        fun x(t: Long) = (w * (1f - (nowMs - t).toFloat() / windowMs)).coerceIn(0f, w)
        fun y(v: Float) = h - range.normalise(v) * h
        if (baseline != null && baseline.isFinite() && baseline > 0f) {
            val by = y(baseline)
            drawLine(
                Color.White.copy(alpha = 0.45f), Offset(0f, by), Offset(w, by),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
            )
        }
        for (seg in points.segments(gapMs = 5_000).flatMap { s -> s.finiteRuns { if (useCps) it.cps else it.doseRate } }) {
            if (seg.size == 1) {
                val p = seg[0]
                drawCircle(color, 1.5.dp.toPx(), Offset(x(p.tMs), y(if (useCps) p.cps else p.doseRate)))
                continue
            }
            val path = Path()
            seg.forEachIndexed { i, p ->
                val px = x(p.tMs)
                val py = y(if (useCps) p.cps else p.doseRate)
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}
