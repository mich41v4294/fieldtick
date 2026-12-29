package app.fieldtick.sessions.ui.chart

import androidx.compose.ui.graphics.luminance
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.designsystem.levelColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.fieldtick.data.db.ChartPoint
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.sessions.R
import app.fieldtick.sessions.chart.ChartEnvelope
import app.fieldtick.sessions.chart.EnvelopePoint
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.SessionChartSelection
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import app.fieldtick.designsystem.LocalSunlightMode
import kotlin.math.log10
import kotlin.math.max

/**
 * Session dose-rate chart: min–max envelope band, average line coloured by the level ladder,
 * background and threshold guides, find markers, peak label, and tap/drag scrubbing.
 */
@Composable
fun DoseRateChart(
    points: List<ChartPoint>,
    modifier: Modifier = Modifier,
    log: Boolean = false,
    backgroundMicroSvH: Double? = null,
    alarms: AlarmConfig = AlarmConfig(),
    doseUnit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
    findTimes: List<Long> = emptyList(),
    fromMs: Long? = null,
    toMs: Long? = null,
    height: Dp = 220.dp,
    onScrubChange: (SessionChartSelection?) -> Unit = {},
    /**
     * Cursor of a linked timeline (epoch-ms). When [onCursorChange] is set the chart is controlled: it draws the
     * cursor at [cursorMs] and reports every touch through [onCursorChange]; otherwise it keeps its own cursor.
     */
    cursorMs: Long? = null,
    onCursorChange: ((Long?) -> Unit)? = null,
    /** True while a finger drags over the chart. */
    onScrubbingChange: (Boolean) -> Unit = {},
) {
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val env = remember(points) { ChartEnvelope.fromChartPoints(points) }
    val sunlight = LocalSunlightMode.current
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.tabular().copy(color = colors.onSurfaceVariant)
    val density = LocalDensity.current
    var localCursor by remember { mutableStateOf<Long?>(null) }
    val controlled = onCursorChange != null
    val cursor = if (controlled) cursorMs else localCursor
    val cursorCallback by rememberUpdatedState(onCursorChange)
    val scrubbingCallback by rememberUpdatedState(onScrubbingChange)
    fun setCursor(ms: Long?) {
        val cb = cursorCallback
        if (cb != null) cb(ms) else localCursor = ms
    }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val scrubCallback by rememberUpdatedState(onScrubChange)
    val bgLabel = stringResource(R.string.st_background_short)

    if (env.isEmpty()) {
        LaunchedEffect(Unit) { scrubCallback(null) }
        Box(modifier.fillMaxWidth().height(height * 0.5f), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.st_chart_empty), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        return
    }
    val t0 = fromMs ?: env.first().tMs
    val t1 = (toMs ?: env.last().tMs).coerceAtLeast(t0 + 1)
    val peak = ChartEnvelope.peak(env)!!
    val desc = stringResource(
        R.string.st_chart_cd,
        SessionFormat.time(t0, locale, zone),
        SessionFormat.time(t1, locale, zone),
        SessionFormat.doseRateWithUnit(peak.max, locale, doseUnit),
        SessionFormat.time(peak.tMs, locale, zone),
    )

    // Guides within reach of the data (thresholds far above the data would squash it).
    val dataMax = peak.max
    val guides = listOf(
        alarms.doseRateNotice to AlarmLevel.NOTICE,
        alarms.doseRateWarning to AlarmLevel.WARNING,
        alarms.doseRateDanger to AlarmLevel.DANGER,
    ).filter { (v, _) -> v > 0 && v <= dataMax * 1.6 }
    val includes = (guides.map { it.first } + listOfNotNull(backgroundMicroSvH)).toTypedArray()
    val (yLo, yHi) = if (log) ChartEnvelope.logRange(env, *includes) else ChartEnvelope.linearRange(env, *includes)
    val ticks = if (log) ChartEnvelope.logTicks(yLo, yHi) else ChartEnvelope.linearTicks(yHi)

    val leftPad = with(density) { 40.dp.toPx() }
    val bottomPad = with(density) { 20.dp.toPx() }
    val topPad = with(density) { 22.dp.toPx() }
    val rightPad = with(density) { 6.dp.toPx() }
    val plotW = (canvasSize.width - leftPad - rightPad).coerceAtLeast(1f)
    val plotH = (canvasSize.height - topPad - bottomPad).coerceAtLeast(1f)
    fun timeAt(x: Float): Long {
        val fraction = ((x - leftPad) / plotW).coerceIn(0f, 1f)
        return t0 + (fraction.toDouble() * (t1 - t0)).toLong()
    }
    // Per-width work done once, not on every cursor move (playback redraws the canvas each frame).
    val segments = remember(env, plotW, t0, t1) { ChartEnvelope.segments(ChartEnvelope.downsample(env, plotW.toInt().coerceAtLeast(1) / 2, t0, t1)) }
    fun xOfTime(t: Long): Float = leftPad + ((t - t0).toDouble() / (t1 - t0) * plotW).toFloat()
    // Use the same point for the drawn scrubber, its tooltip, accessibility and the map slot.
    val scrubPoint = remember(cursor, env) { cursor?.let { ChartEnvelope.nearest(env, it) } }
    val scrubLabel = scrubPoint?.let { p ->
        stringResource(
            R.string.st_chart_scrub,
            SessionFormat.time(cursor ?: p.tMs, locale, zone),
            SessionFormat.doseRateWithUnit(p.avg, locale, doseUnit),
            SessionFormat.doseRate(p.max, locale, doseUnit),
        )
    }
    LaunchedEffect(scrubPoint, controlled) {
        if (!controlled) scrubCallback(scrubPoint?.let { SessionChartSelection(it.tMs, it.avg, it.max) })
    }
    val accessibleDescription = listOfNotNull(desc, scrubLabel).joinToString(". ")

    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .semantics { contentDescription = accessibleDescription },
    ) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(height)
                .onSizeChanged { canvasSize = it }
                .pointerInput(env, t0, t1, canvasSize, cursor) {
                    // A tap moves the cursor there; a tap on the cursor itself clears it.
                    detectTapGestures(onTap = {
                        val c = cursor
                        if (c != null && kotlin.math.abs(xOfTime(c) - it.x) < 12.dp.toPx()) setCursor(null) else setCursor(timeAt(it.x))
                    })
                }
                .pointerInput(env, t0, t1, canvasSize) {
                    // Horizontal only, so vertical swipes still scroll the page.
                    detectHorizontalDragGestures(
                        onDragStart = { scrubbingCallback(true); setCursor(timeAt(it.x)) },
                        onDragEnd = { scrubbingCallback(false) },
                        onDragCancel = { scrubbingCallback(false) },
                    ) { change, _ -> setCursor(timeAt(change.position.x)) }
                },
        ) {
            if (canvasSize.width <= 0 || canvasSize.height <= 0) return@Canvas
            fun x(t: Long) = leftPad + ((t - t0).toDouble() / (t1 - t0) * plotW).toFloat()
            fun y(v: Double): Float {
                val f = if (log) {
                    val vv = max(v, yLo)
                    (log10(vv) - log10(yLo)) / (log10(yHi) - log10(yLo))
                } else {
                    (v - yLo) / (yHi - yLo)
                }
                return topPad + plotH - (f.coerceIn(0.0, 1.0) * plotH).toFloat()
            }
            val stroke = with(density) { (if (sunlight) 3.dp else 2.dp).toPx() }
            val hair = with(density) { 1.dp.toPx() }

            // Grid + Y labels.
            for (v in ticks) {
                val yy = y(v)
                drawLine(colors.outlineVariant.copy(alpha = 0.6f), Offset(leftPad, yy), Offset(leftPad + plotW, yy), hair)
                val label = SessionFormat.doseRate(v, locale, doseUnit)
                val m = measurer.measure(label, labelStyle)
                drawText(m, topLeft = Offset((leftPad - m.size.width - 6.dp.toPx()).coerceAtLeast(0f), yy - m.size.height / 2f))
            }
            // Time labels.
            val offset = zone.rules.getOffset(java.time.Instant.ofEpochMilli(t0)).totalSeconds * 1000L
            for (t in ChartEnvelope.timeTicks(t0, t1, count = (plotW / 90.dp.toPx()).toInt().coerceAtLeast(2), zoneOffsetMs = offset)) {
                val xx = x(t)
                drawLine(colors.outlineVariant.copy(alpha = 0.35f), Offset(xx, topPad), Offset(xx, topPad + plotH), hair)
                val m = measurer.measure(SessionFormat.time(t, locale, zone), labelStyle)
                val lx = (xx - m.size.width / 2f).coerceIn(leftPad, max(leftPad, size.width - m.size.width))
                drawText(m, topLeft = Offset(lx, topPad + plotH + 4.dp.toPx()))
            }

            // Threshold guides.
            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
            for ((v, level) in guides) {
                val yy = y(v)
                drawLine(LevelColors.of(level, dark).copy(alpha = 0.8f), Offset(leftPad, yy), Offset(leftPad + plotW, yy), hair * 1.5f, pathEffect = dash)
            }
            backgroundMicroSvH?.takeIf { it > 0 }?.let { bg ->
                val yy = y(bg)
                drawLine(colors.onSurfaceVariant.copy(alpha = 0.7f), Offset(leftPad, yy), Offset(leftPad + plotW, yy), hair, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 4.dp.toPx())))
                val m = measurer.measure(bgLabel, labelStyle)
                drawText(m, topLeft = Offset(leftPad + plotW - m.size.width - 2.dp.toPx(), yy - m.size.height - 1.dp.toPx()))
            }

            // Envelope + average line per continuous segment.
            val lineBrush = levelBrush(guides, ::y, topPad, plotH, colors.primary, dark)
            val bandColor = colors.primary.copy(alpha = if (sunlight) 0.30f else 0.20f)
            for (seg in segments) {
                if (seg.size == 1) {
                    val p = seg[0]
                    drawLine(bandColor, Offset(x(p.tMs), y(p.max)), Offset(x(p.tMs), y(p.min)), stroke * 2)
                    drawCircle(colors.primary, stroke, Offset(x(p.tMs), y(p.avg)))
                    continue
                }
                val band = Path().apply {
                    moveTo(x(seg[0].tMs), y(seg[0].max))
                    for (p in seg) lineTo(x(p.tMs), y(p.max))
                    for (p in seg.asReversed()) lineTo(x(p.tMs), y(p.min))
                    close()
                }
                drawPath(band, bandColor)
                val line = Path().apply {
                    moveTo(x(seg[0].tMs), y(seg[0].avg))
                    for (p in seg.drop(1)) lineTo(x(p.tMs), y(p.avg))
                }
                drawPath(line, lineBrush, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }

            // Find markers on the time axis.
            for (t in findTimes) {
                if (t < t0 || t > t1) continue
                val xx = x(t)
                val by = topPad + plotH
                val s = 5.dp.toPx()
                val diamond = Path().apply {
                    moveTo(xx, by - s); lineTo(xx + s, by); lineTo(xx, by + s); lineTo(xx - s, by); close()
                }
                drawPath(diamond, colors.tertiary)
            }

            // Peak label.
            val px = x(peak.tMs)
            val py = y(peak.max)
            drawCircle(colors.surface, 4.5.dp.toPx(), Offset(px, py))
            drawCircle(LevelColors.of(levelFor(peak.max, guides), dark).takeIf { guides.isNotEmpty() && peak.max >= guides.first().first } ?: colors.primary, 3.dp.toPx(), Offset(px, py))
            val pm = measurer.measure(
                SessionFormat.doseRate(peak.max, locale, doseUnit),
                labelStyle.copy(color = colors.onSurface, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
            )
            val plx = (px - pm.size.width / 2f).coerceIn(leftPad, max(leftPad, size.width - pm.size.width))
            drawText(pm, topLeft = Offset(plx, (py - pm.size.height - 4.dp.toPx()).coerceAtLeast(0f)))

            // Scrubber. The callback above publishes this exact point to the map.
            scrubPoint?.let { p ->
                val label = scrubLabel ?: return@let
                val xx = x(cursor ?: p.tMs)
                drawLine(colors.onSurface.copy(alpha = 0.7f), Offset(xx, topPad), Offset(xx, topPad + plotH), hair * 1.5f)
                drawCircle(colors.onSurface, 4.dp.toPx(), Offset(xx, y(p.avg)))
                drawTooltip(
                    measurer.measure(label, labelStyle.copy(color = colors.inverseOnSurface)),
                    xx, colors.inverseSurface,
                )
            }
        }
    }
}

private fun levelFor(v: Double, guides: List<Pair<Double, AlarmLevel>>): AlarmLevel =
    guides.lastOrNull { v >= it.first }?.second ?: AlarmLevel.NONE

/** Vertical brush: primary below the first threshold, then hard stops to each level colour above it. */
private fun levelBrush(
    guides: List<Pair<Double, AlarmLevel>>,
    y: (Double) -> Float,
    top: Float,
    plotH: Float,
    base: Color,
    dark: Boolean,
): Brush {
    if (guides.isEmpty()) return Brush.verticalGradient(listOf(base, base))
    // Stops from top (0) to bottom (1) of the full canvas height range [top, top+plotH].
    val stops = ArrayList<Pair<Float, Color>>()
    val sorted = guides.sortedByDescending { it.first }
    var prevColor = LevelColors.of(sorted.first().second, dark)
    stops += 0f to prevColor
    for ((i, g) in sorted.withIndex()) {
        val f = ((y(g.first) - top) / plotH).coerceIn(0f, 1f)
        val below = if (i + 1 < sorted.size) LevelColors.of(sorted[i + 1].second, dark) else base
        stops += f to prevColor
        stops += f to below
        prevColor = below
    }
    stops += 1f to base
    return Brush.verticalGradient(*stops.toTypedArray(), startY = top, endY = top + plotH)
}

private fun DrawScope.drawTooltip(m: androidx.compose.ui.text.TextLayoutResult, cx: Float, bg: Color) {
    val padH = 8.dp.toPx()
    val padV = 4.dp.toPx()
    val w = m.size.width + 2 * padH
    val h = m.size.height + 2 * padV
    val left = (cx - w / 2).coerceIn(0f, max(0f, size.width - w))
    drawRoundRect(bg, Offset(left, 0f), Size(w, h), CornerRadius(h / 2, h / 2))
    drawText(m, topLeft = Offset(left + padH, padV))
}
