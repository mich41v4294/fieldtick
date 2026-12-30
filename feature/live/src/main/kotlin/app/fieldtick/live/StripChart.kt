package app.fieldtick.live

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedToggleButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.designsystem.FtChartStroke
import app.fieldtick.designsystem.ftNumeric
import app.fieldtick.designsystem.levelColor
import app.fieldtick.designsystem.rememberFtChartStyle
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.HeroValue
import kotlin.math.roundToInt

/** What the chart plots, derived from the hero choice: cps, or dose rate in the user's unit. */
@Immutable
internal data class ChartMetric(val cps: Boolean, val unit: DoseRateUnit) {
    fun value(p: HistoryPoint): Double = if (cps) p.cps else unit.fromMicroSvH(p.doseRateMicroSvH)
    fun errPct(p: HistoryPoint): Double = if (cps) p.cpsErrPct else p.doseRateErrPct
    fun format(v: Double): String = if (cps) LiveFormat.cps(v) else LiveFormat.significant(v)
}

private data class ChartLine(val value: Double, val level: AlarmLevel, val label: String)

/** "3.0" → "3", "2.50" → "2.5"; also for comma-decimal locales ("×3,0" → "×3"). Grouped values have no decimals. */
internal fun String.trimZeros(): String {
    val sep = indexOfLast { it == '.' || it == ',' }
    if (sep < 0 || substring(sep + 1).any { !it.isDigit() }) return this
    return trimEnd('0').trimEnd('.', ',')
}

/**
 * Card with the strip chart, the time-range button group and the lin/log toggle.
 * The chart follows the hero: cps when the hero shows cps, else dose rate.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ChartCard(
    state: LiveUiState,
    onRange: (ChartRange) -> Unit,
    onLog: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    chartHeight: Dp = 200.dp,
    fillHeight: Boolean = false,
) {
    val tokens = LocalLiveTokens.current
    val metric = ChartMetric(state.display.hero == HeroValue.CPS, state.display.doseRateUnit)
    LiveCard(modifier) {
        Column(Modifier.padding(tokens.pad), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(if (metric.cps) R.string.live_chart_title_cps else R.string.live_chart_title_dose),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        if (metric.cps) stringResource(R.string.live_cps) else metric.unit.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LogToggle(state.chart.logScale, onLog)
            }
            RangeRow(state.chart, onRange)
            val chartModifier = if (fillHeight) Modifier.fillMaxWidth().weight(1f, fill = true).heightIn(min = 140.dp)
            else Modifier.fillMaxWidth().heightIn(min = chartHeight).size(width = Dp.Unspecified, height = chartHeight)
            StripChart(state, metric, chartModifier)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun RangeRow(chart: ChartUiState, onRange: (ChartRange) -> Unit) {
    val tokens = LocalLiveTokens.current
    val labels = listOf(
        ChartRange.MIN_1 to R.string.live_range_1m,
        ChartRange.MIN_5 to R.string.live_range_5m,
        ChartRange.MIN_30 to R.string.live_range_30m,
        ChartRange.SESSION to R.string.live_range_session,
    )
    val minHeight = if (tokens.glove) tokens.touch else 40.dp
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Single-select time range: equal pills with equal gaps (a connected group made the seams uneven around the selection).
        // Equal pills while they fit; at large font scales the pills keep their own width and wrap to a second line
        // instead of shrinking the label until it clips ("30 mi").
        val large = LocalDensity.current.fontScale >= 1.5f
        val pill: @Composable (ChartRange, Int, Modifier) -> Unit = { range, label, m ->
            val checked = chart.range == range
            ToggleButton(
                checked = checked,
                onCheckedChange = { onRange(range) },
                modifier = m.heightIn(min = minHeight).semantics {
                    role = Role.RadioButton
                    selected = checked
                },
                shapes = ToggleButtonDefaults.shapesFor(minHeight),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                val rangeStyle = MaterialTheme.typography.labelLarge
                if (large) {
                    Text(stringResource(label), maxLines = 1, softWrap = false, style = rangeStyle)
                } else {
                    // Shrinks instead of clipping at moderate font scales on a 360 dp screen.
                    Text(
                        stringResource(label), maxLines = 1, softWrap = false, style = rangeStyle,
                        autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = rangeStyle.fontSize, stepSize = 0.5.sp),
                    )
                }
            }
        }
        if (large) {
            FlowRow(
                Modifier.weight(1f).selectableGroup().semantics { testTag = "live_chart_ranges" },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) { labels.forEach { (range, label) -> pill(range, label, Modifier) } }
        } else {
            Row(
                Modifier.weight(1f).selectableGroup().semantics { testTag = "live_chart_ranges" },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) { labels.forEach { (range, label) -> pill(range, label, Modifier.weight(1f)) } }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LogToggle(log: Boolean, onLog: (Boolean) -> Unit) {
    val tokens = LocalLiveTokens.current
    val minSize = if (tokens.glove) tokens.touch else 40.dp
    OutlinedToggleButton(
        checked = log,
        onCheckedChange = onLog,
        modifier = Modifier.heightIn(min = minSize).widthIn(min = minSize),
        contentPadding = PaddingValues(horizontal = 12.dp),
    ) {
        if (log) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp).padding(end = 2.dp))
        Text(stringResource(R.string.live_log), maxLines = 1, style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * The strip chart itself: ±1σ band, level-coloured line, background and threshold lines,
 * gaps left open, and a touch-scrub tooltip. Downsampled to about one point per pixel column,
 * so 3600+ points cost the same as 400.
 */
@Composable
internal fun StripChart(state: LiveUiState, metric: ChartMetric, modifier: Modifier = Modifier) {
    val tokens = LocalLiveTokens.current
    val chart = state.chart
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val style = rememberFtChartStyle(tokens.sunlight)
    val labelStyle = style.axisText

    val now = state.nowWallMs
    val windowMs = chart.range.windowMs ?: (now - (chart.history.firstOrNull()?.wallMs ?: now)).coerceAtLeast(60_000)
    val from = now - windowMs

    // Threshold lines in the chart's metric.
    val bg = state.background.takeIf { it.phase == BackgroundPhase.SET }
    val bgValue = bg?.let { if (metric.cps) it.cps else it.doseRateMicroSvH?.let { d -> metric.unit.fromMicroSvH(d) } }
    val doseUnitLabel = metric.unit.label
    // Absolute dose-rate lines first: they win when a relative line would sit on top of one.
    val lines: List<ChartLine> = buildList {
        if (!metric.cps) chart.doseRateThresholds.forEach {
            add(ChartLine(metric.unit.fromMicroSvH(it.value), it.level, LiveFormat.significant(metric.unit.fromMicroSvH(it.value)).trimZeros() + " " + doseUnitLabel))
        }
        if (bgValue != null) chart.ratioThresholds.forEach { add(ChartLine(bgValue * it.value, it.level, LiveFormat.ratio(it.value).trimZeros())) }
    }
    val ladder = lines.map { Threshold(it.value, it.level) }

    var scrubX by remember { mutableStateOf<Float?>(null) }
    var widthPx by remember { mutableIntStateOf(0) }
    val buckets = (widthPx / 2).coerceIn(60, 600) // ~1 point per 2 px is visually lossless with min/max kept

    val runs = remember(chart.history, from, now, buckets, metric) {
        ChartMath.prepare(chart.history, from, now, buckets, metric::value, metric::errPct)
    }
    val all = remember(runs) { runs.flatten() }
    val scale = remember(all, chart.logScale, bgValue, lines) {
        val dataMax = all.maxOfOrNull { it.hi } ?: 1.0
        val dataMin = all.minOfOrNull { it.lo.coerceAtLeast(it.value * 0.5) } ?: 0.1
        // Keep the background line visible; thresholds only if they are within reach (≤ 1.5× data).
        val extra = buildList {
            bgValue?.let { add(it) }
            lines.map { it.value }.filter { it <= dataMax * 1.5 }.forEach { add(it) }
        }
        ChartMath.scale(dataMin, dataMax, chart.logScale, extra)
    }

    val latest = all.lastOrNull()
    val peak = all.maxOfOrNull { it.peak }
    val desc = if (latest != null && peak != null) stringResource(
        R.string.live_chart_desc,
        stringResource(if (metric.cps) R.string.live_chart_title_cps else R.string.live_chart_title_dose),
        LiveFormat.duration(windowMs),
        metric.format(latest.value),
        metric.format(peak),
    ) else stringResource(R.string.live_chart_empty)

    val strokePx = with(density) { tokens.chartStroke.toPx() }
    val gridColor = style.grid
    val bgColor = style.axis
    val bandAlpha = style.bandAlpha
    val dark = scheme.surface.luminance() < 0.5f
    val calmLine = levelPalette(levelColor(AlarmLevel.NONE), scheme.surface, tokens.sunlight).onSoft
    val nowLabel = stringResource(R.string.live_chart_now)
    val bgLabel = stringResource(R.string.live_chart_bg)
    val emptyText = stringResource(R.string.live_chart_empty)
    val unitLabel = if (metric.cps) stringResource(R.string.live_cps) else metric.unit.label
    val agoPattern = stringResource(R.string.live_ago, "\u0000")
    val tipTitle = MaterialTheme.typography.titleSmall.ftNumeric().copy(color = scheme.inverseOnSurface, fontWeight = FontWeight.Bold)
    val tipBody = MaterialTheme.typography.labelSmall.ftNumeric().copy(color = scheme.inverseOnSurface)

    Box(
        modifier
            .onSizeChanged { widthPx = it.width }
            .clipToBounds()
            .semantics { contentDescription = desc }
            // Horizontal drag (past touch slop) scrubs; vertical drags still scroll the page.
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { scrubX = it.x },
                    onDragEnd = { scrubX = null },
                    onDragCancel = { scrubX = null },
                ) { change, _ ->
                    change.consume()
                    scrubX = change.position.x
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            // Axis gutters follow the label size, so large font scales neither push the time labels onto the
            // baseline nor let a threshold label touch the value ticks.
            val sampleTick = measurer.measure("0,000", labelStyle).size
            val axisW = maxOf(44.dp.toPx(), sampleTick.width + 12.dp.toPx())
            val plotW = size.width - axisW
            val bottomPad = maxOf(18.dp.toPx(), sampleTick.height + 6.dp.toPx())
            val topPad = 6.dp.toPx()
            val plotH = size.height - bottomPad - topPad
            fun x(t: Long) = ((t - from).toFloat() / windowMs.toFloat()) * plotW
            fun y(v: Double) = topPad + plotH * (1f - scale.fraction(v))

            // Grid + y labels (right side, out of the way of the newest data on the left of it).
            // The background label lives in the value gutter, level with its line, so it never sits on the trace;
            // a tick label that would collide with it is left out (its grid line stays).
            val bgY = if (bgValue != null && scale.contains(bgValue)) y(bgValue) else null
            ChartMath.ticks(scale).forEach { tv ->
                val yy = y(tv)
                drawLine(gridColor, Offset(0f, yy), Offset(plotW, yy), FtChartStroke.hairline.toPx())
                if (bgY != null && kotlin.math.abs(yy - bgY) < sampleTick.height + 2.dp.toPx()) return@forEach
                drawLabel(measurer, ChartMath.tickLabel(tv, scale), labelStyle, Offset(plotW + 6.dp.toPx(), yy), centerY = true)
            }
            // Time labels.
            drawLabel(measurer, nowLabel, labelStyle, Offset(plotW, size.height - bottomPad + 2.dp.toPx()), alignEnd = true)
            drawLabel(measurer, "−" + LiveFormat.duration(windowMs), labelStyle, Offset(0f, size.height - bottomPad + 2.dp.toPx()))
            drawLabel(measurer, "−" + LiveFormat.duration(windowMs / 2), labelStyle, Offset(plotW / 2f, size.height - bottomPad + 2.dp.toPx()), centerX = true)

            // Threshold lines (only those in range).
            val dash = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()))
            val taken = ArrayList<Float>()
            val minGap = 12.dp.toPx()
            lines.filter { scale.contains(it.value) }.forEach { line ->
                val yy = y(line.value)
                if (taken.any { kotlin.math.abs(it - yy) < minGap }) return@forEach
                taken.add(yy)
                val c = LevelColors.of(line.level, dark)
                drawLine(c.copy(alpha = 0.9f), Offset(0f, yy), Offset(plotW, yy), FtChartStroke.guide.toPx(), pathEffect = dash)
                // Label sits just above its line, or just below when the line hugs the top edge.
                val roomAbove = yy > 16.dp.toPx()
                drawLabel(
                    measurer, line.label, labelStyle.copy(color = c, fontWeight = FontWeight.Bold),
                    Offset(plotW - 2.dp.toPx(), if (roomAbove) yy - 1.dp.toPx() else yy + 2.dp.toPx()),
                    alignEnd = true, above = roomAbove,
                )
            }
            // Background line.
            if (bgValue != null && scale.contains(bgValue)) {
                val yy = y(bgValue)
                drawLine(bgColor, Offset(0f, yy), Offset(plotW, yy), FtChartStroke.guide.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 4.dp.toPx())), cap = StrokeCap.Round)
                drawLabel(measurer, bgLabel, labelStyle.copy(color = bgColor, fontWeight = FontWeight.Bold), Offset(plotW + 6.dp.toPx(), yy), centerY = true)
            }

            if (all.isEmpty()) {
                drawLabel(measurer, emptyText, labelStyle, Offset(plotW / 2f, topPad + plotH / 2f), centerX = true, centerY = true)
                return@Canvas
            }

            for (run in runs) {
                // ±1σ band.
                if (run.size >= 2) {
                    val band = Path()
                    run.forEachIndexed { i, p -> if (i == 0) band.moveTo(x(p.wallMs), y(p.hi)) else band.lineTo(x(p.wallMs), y(p.hi)) }
                    for (i in run.indices.reversed()) band.lineTo(x(run[i].wallMs), y(run[i].lo.coerceAtLeast(scale.min)))
                    band.close()
                    drawPath(band, calmLine.copy(alpha = bandAlpha))
                }
                // Line, coloured by the level each point reaches; consecutive same-level points share a path.
                var seg = Path()
                var segLevel: AlarmLevel? = null
                var prev: ChartPoint? = null
                fun flush() {
                    if (segLevel != null) {
                        val c = if (segLevel == AlarmLevel.NONE) calmLine else LevelColors.of(segLevel!!, dark)
                        drawPath(seg, c, style = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
                for (p in run) {
                    // Colour by the bucket's peak so a short spike keeps its alarm colour when downsampled.
                    val lvl = LiveVisuals.levelFor(p.peak, ladder)
                    if (lvl != segLevel) {
                        flush()
                        seg = Path()
                        prev?.let { seg.moveTo(x(it.wallMs), y(it.value)) } ?: seg.moveTo(x(p.wallMs), y(p.value))
                        segLevel = lvl
                    }
                    if (prev == null) seg.moveTo(x(p.wallMs), y(p.value)) else seg.lineTo(x(p.wallMs), y(p.value))
                    prev = p
                }
                flush()
                if (run.size == 1) {
                    val lvl = LiveVisuals.levelFor(run[0].peak, ladder)
                    drawCircle(if (lvl == AlarmLevel.NONE) calmLine else LevelColors.of(lvl, dark), strokePx, Offset(x(run[0].wallMs), y(run[0].value)))
                }
            }
            // Latest point marker.
            latest?.let {
                val lvl = LiveVisuals.levelFor(it.value, ladder)
                val c = if (lvl == AlarmLevel.NONE) calmLine else LevelColors.of(lvl, dark)
                drawCircle(style.halo, strokePx * 2.4f, Offset(x(it.wallMs), y(it.value)))
                drawCircle(c, strokePx * 1.6f, Offset(x(it.wallMs), y(it.value)))
            }

            // Scrub cursor.
            scrubX?.let { sx ->
                val cx = sx.coerceIn(0f, plotW)
                val t = from + (cx / plotW * windowMs).toLong()
                val p = all.minByOrNull { kotlin.math.abs(it.wallMs - t) } ?: return@let
                val px = x(p.wallMs)
                drawLine(style.cursor, Offset(px, topPad), Offset(px, topPad + plotH), FtChartStroke.guide.toPx())
                drawCircle(scheme.onSurface, strokePx * 1.6f, Offset(px, y(p.value)))
                // Tooltip bubble: value with unit, ±1σ and age.
                val err = (p.hi - p.value).coerceAtLeast(0.0)
                val l1 = measurer.measure(metric.format(p.value) + " " + unitLabel, tipTitle)
                val l2 = measurer.measure("± " + metric.format(err) + " · " + agoPattern.replace("\u0000", LiveFormat.age(now - p.wallMs)), tipBody)
                val padH = 10.dp.toPx(); val padV = 6.dp.toPx()
                val w = maxOf(l1.size.width, l2.size.width) + padH * 2
                val h = l1.size.height + l2.size.height + padV * 2
                val left = (px - w / 2).coerceIn(0f, (plotW - w).coerceAtLeast(0f))
                val top = if (y(p.value) - topPad > h + 12.dp.toPx()) topPad else topPad + plotH - h
                drawRoundRect(scheme.inverseSurface, Offset(left, top), Size(w, h), CornerRadius(12.dp.toPx()))
                drawText(l1, topLeft = Offset(left + padH, top + padV))
                drawText(l2, topLeft = Offset(left + padH, top + padV + l1.size.height))
            }
        }

    }
}

private fun DrawScope.drawLabel(
    measurer: TextMeasurer,
    text: String,
    style: TextStyle,
    at: Offset,
    centerY: Boolean = false,
    centerX: Boolean = false,
    alignEnd: Boolean = false,
    above: Boolean = false,
) {
    val layout = measurer.measure(text, style)
    var x = at.x
    var y = at.y
    if (centerX) x -= layout.size.width / 2f
    if (alignEnd) x -= layout.size.width
    if (centerY) y -= layout.size.height / 2f
    if (above) y -= layout.size.height
    x = x.coerceIn(0f, (size.width - layout.size.width).coerceAtLeast(0f))
    y = y.coerceIn(0f, (size.height - layout.size.height).coerceAtLeast(0f))
    drawText(layout, topLeft = Offset(x, y))
}

