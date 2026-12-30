package app.fieldtick.wear.ui

import androidx.compose.foundation.Canvas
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
import androidx.wear.compose.material3.MaterialTheme
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import app.fieldtick.wear.logic.GaugeGeometry
import app.fieldtick.wear.logic.LogScale
import app.fieldtick.wear.logic.SparkPoint
import app.fieldtick.wear.logic.SparkRange
import app.fieldtick.wear.logic.finiteRuns
import app.fieldtick.wear.logic.segments
import kotlin.math.cos
import kotlin.math.sin

/**
 * Log-scale dose-rate gauge around the screen edge with safety-ladder ticks (0.1/1/10 µSv/h). It runs in two
 * arcs ([GaugeGeometry]) that leave the top free for the clock and the bottom for the page indicator, with
 * rounded ends and an expressive (springy) fill. In ambient mode: thin outline, no animation.
 */
@Composable
fun DoseGauge(
    fraction: Float,
    color: Color,
    ambient: Boolean,
    modifier: Modifier = Modifier,
    strokeWidth: Dp = 10.dp,
) {
    val animated by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        // Effects spec: smooth but no spring overshoot (the fill must never pass a safety tick it hasn't reached).
        animationSpec = if (ambient) snap() else MaterialTheme.motionScheme.slowEffectsSpec(),
        label = "gauge",
    )
    // Own layer: the fill animation (several frames per new value) re-records only the gauge, not the whole screen.
    Canvas(modifier.fillMaxSize().padding(3.dp).graphicsLayer().clearAndSetSemantics { }) {
        val sw = if (ambient) 2.dp.toPx() else strokeWidth.toPx()
        val track = if (ambient) Color(WatchPalette.AMBIENT_TRACK) else color.copy(alpha = 0.22f)
        val fill = if (ambient) Color(WatchPalette.ON_BLACK) else color
        val fillWidth = if (ambient) sw * 2 else sw
        splitArcs(GaugeGeometry.arcs, track, sw)
        if (animated > 0f) splitArcs(GaugeGeometry.filled(animated), fill, fillWidth)
        // Safety-ladder ticks, across the stroke.
        val r = size.minDimension / 2
        val c = Offset(size.width / 2, size.height / 2)
        val tickColor = if (ambient) Color(WatchPalette.AMBIENT_DIM) else Color(WatchPalette.ON_BLACK).copy(alpha = 0.75f)
        for (v in LogScale.DOSE_TICKS) {
            val a = Math.toRadians(GaugeGeometry.angleAt(LogScale.DOSE_RATE.fraction(v)).toDouble())
            val outer = r
            val inner = r - strokeWidth.toPx() - 3.dp.toPx()
            drawLine(
                tickColor,
                Offset(c.x + (cos(a) * inner).toFloat(), c.y + (sin(a) * inner).toFloat()),
                Offset(c.x + (cos(a) * outer).toFloat(), c.y + (sin(a) * outer).toFloat()),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

/** Inner ring for a running rock measurement (0..1), same two-arc shape as the gauge. */
@Composable
fun RockRing(progress: Float, modifier: Modifier = Modifier) {
    val animated by animateFloatAsState(progress.coerceIn(0f, 1f), MaterialTheme.motionScheme.defaultEffectsSpec(), label = "rock")
    Canvas(modifier.fillMaxSize().padding(17.dp).graphicsLayer().clearAndSetSemantics { }) {
        val sw = 5.dp.toPx()
        splitArcs(GaugeGeometry.arcs, ROCK_COLOR.copy(alpha = 0.18f), sw)
        if (animated > 0f) splitArcs(GaugeGeometry.filled(animated), ROCK_COLOR, sw)
    }
}

private val ROCK_COLOR = Color(WatchPalette.ROCK)

/** Draws [arcs] inset by half the stroke, with round caps. */
private fun DrawScope.splitArcs(arcs: List<GaugeGeometry.Arc>, color: Color, stroke: Float) {
    val inset = stroke / 2
    val arcSize = Size(size.width - stroke, size.height - stroke)
    for (a in arcs) {
        if (a.sweep <= 0f) continue
        drawArc(color, a.start, a.sweep, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}

/**
 * Sparkline of the received values; gaps > 5 s break the line. [baseline] (e.g. background)
 * is drawn as a dashed line. [points] may reach further back than the window: the samples in
 * `[nowMs() - windowMs, nowMs()]` are picked at draw time, so a ticking clock only redraws (no recomposition).
 */
@Composable
fun Sparkline(
    points: List<SparkPoint>,
    nowMs: () -> Long,
    windowMs: Long,
    useCps: Boolean,
    color: Color,
    baseline: Float?,
    modifier: Modifier = Modifier,
) {
    // Own layer: redrawn by the clock and new samples only, not by the gauge animation next to it.
    Canvas(modifier.graphicsLayer()) {
        val now = nowMs()
        val shown = points.filter { it.tMs in (now - windowMs)..now }
        val range = SparkRange.of(
            shown.map { if (useCps) it.cps else it.doseRate },
            minAbsSpan = if (useCps) 4f else 0.02f,
            minRelSpan = SparkRange.LIVE_MIN_REL_SPAN,
            baseline = baseline,
        )
        val w = size.width
        val h = size.height
        drawLine(color.copy(alpha = 0.25f), Offset(0f, h), Offset(w, h), strokeWidth = 1.dp.toPx())
        if (range == null || shown.isEmpty()) return@Canvas
        fun x(t: Long) = (w * (1f - (now - t).toFloat() / windowMs)).coerceIn(0f, w)
        fun y(v: Float) = h - range.normalise(v) * h
        if (baseline != null && baseline.isFinite() && baseline > 0f) {
            val by = y(baseline)
            drawLine(
                Color(WatchPalette.ON_BLACK).copy(alpha = 0.45f), Offset(0f, by), Offset(w, by),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
            )
        }
        for (seg in shown.segments(gapMs = 5_000).flatMap { s -> s.finiteRuns { if (useCps) it.cps else it.doseRate } }) {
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
