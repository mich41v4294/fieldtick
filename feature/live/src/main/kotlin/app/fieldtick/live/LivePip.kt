package app.fieldtick.live

import androidx.compose.ui.graphics.luminance
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.designsystem.levelColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.designsystem.FtCapFontScale
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.HeroValue
import app.fieldtick.model.LinkState

/** Below this window height the picture-in-picture view drops the chart and keeps only the status and the value. */
private val PipChartMinHeight = 96.dp

/** From this window height the footer with the other value and the session dose fits under the chart. */
private val PipFooterMinHeight = 150.dp

/**
 * The Live screen shrunk into a picture-in-picture window (the app went home while a survey runs): the main value with its
 * unit, large and in the alarm colours, the recent chart, and a status line with the detector and its battery. A taller
 * window (the user can resize it) also shows the other value (cps or dose rate) and the session dose.
 *
 * Nothing in it is interactive: the system handles taps on a picture-in-picture window (expand / close). Stateless, like
 * [LiveScreen]; the host renders it instead of the whole app while the activity is in picture-in-picture mode.
 */
@Composable
fun LivePip(state: LiveUiState, modifier: Modifier = Modifier) {
    LiveTheme(state.display, reduceMotion = true) {
        // The window is tiny: text grows with the font scale only a little, or the value would not fit at all.
        FtCapFontScale(1.15f) {
            val mode = LiveVisuals.heroMode(state)
            // Any alarm (and a lost connection) turns the whole window into the alarm colour: it must stand out on the home
            // screen. Same rule as the Live hero (HeroReading): no data = connection lost, whatever level was held over;
            // while connecting or reconnecting an old alarm level does not colour the window.
            val level = when (mode) {
                LiveVisuals.HeroMode.NO_DATA -> AlarmLevel.CONNECTION_LOST
                LiveVisuals.HeroMode.VALUE -> state.level
                else -> AlarmLevel.NONE
            }
            val loud = level != AlarmLevel.NONE
            val palette = levelPalette(level)
            val background = if (loud) palette.strong else MaterialTheme.colorScheme.surface
            val content = if (loud) palette.onStrong else MaterialTheme.colorScheme.onSurface
            Surface(modifier.fillMaxSize(), color = background, contentColor = content) {
                BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp)) {
                    val showChart = maxHeight >= PipChartMinHeight
                    val showFooter = maxHeight >= PipFooterMinHeight
                    val valueHeight = (maxHeight * if (showChart) 0.34f else 0.62f).coerceIn(22.dp, 96.dp)
                    Column(Modifier.fillMaxSize()) {
                        PipStatusLine(state, content)
                        // Without a chart the value sits in the middle of what is left.
                        if (!showChart) Spacer(Modifier.weight(1f))
                        PipValue(
                            state, mode, content,
                            valueHeight = valueHeight,
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        )
                        if (showChart) {
                            PipChart(
                                state,
                                lineColor = if (loud) content else null,
                                modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 4.dp),
                            )
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        if (showFooter) PipFooter(state, mode, content, Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
    }
}

/**
 * Link icon, detector name and the detector battery. The icon tells the link state; the name gives way to the state's
 * words only when there is no detector name (the big line already says "Reconnecting" or "No data" then).
 */
@Composable
private fun PipStatusLine(state: LiveUiState, content: Color) {
    val link = state.link
    val (icon, stateLabel) = when (link.state) {
        LinkState.CONNECTED -> Icons.Rounded.Sensors to stringResource(R.string.live_status_connected)
        LinkState.SCANNING -> Icons.AutoMirrored.Rounded.BluetoothSearching to stringResource(R.string.live_link_scanning)
        LinkState.CONNECTING -> Icons.AutoMirrored.Rounded.BluetoothSearching to stringResource(R.string.live_link_connecting)
        LinkState.RECONNECTING -> Icons.AutoMirrored.Rounded.BluetoothSearching to stringResource(R.string.live_link_reconnecting)
        LinkState.NO_DATA -> Icons.Rounded.SensorsOff to stringResource(R.string.live_link_no_data)
        LinkState.DISCONNECTED -> Icons.Rounded.SensorsOff to stringResource(R.string.live_link_disconnected)
    }
    val label = link.deviceShortName ?: link.deviceName ?: stateLabel
    val style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, stateLabel, Modifier.size(12.dp), tint = content)
        Spacer(Modifier.width(3.dp))
        Text(
            if (link.simulator) stringResource(R.string.live_simulator) else label,
            style = style, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        val d = state.detector
        if (d.batteryPct != null) {
            val batteryDescription = stringResource(R.string.live_status_battery, d.batteryPct)
            val warn = d.batteryLow && state.level == AlarmLevel.NONE
            val tint = if (warn) MaterialTheme.colorScheme.error else content
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 4.dp).semantics(mergeDescendants = true) { contentDescription = batteryDescription },
            ) {
                Icon(batteryIcon(d), null, Modifier.size(12.dp), tint = tint)
                Text("${d.batteryPct}%", style = style, color = tint, maxLines = 1)
            }
        }
    }
}

/** The main value (dose rate or cps, as on the Live screen) with its unit and trend, or what the link is doing instead. */
@Composable
private fun PipValue(state: LiveUiState, mode: LiveVisuals.HeroMode, content: Color, valueHeight: Dp, modifier: Modifier = Modifier) {
    // Sized from the window (not the font scale), like the hero: the number is the whole point of the window.
    val fontScale = LocalDensity.current.fontScale
    val big = (valueHeight.value * 0.82f / fontScale).sp
    val r = state.reading
    if (mode != LiveVisuals.HeroMode.VALUE || r == null) {
        val text = when (mode) {
            LiveVisuals.HeroMode.CONNECTING -> stringResource(R.string.live_link_connecting)
            LiveVisuals.HeroMode.RECONNECTING -> stringResource(R.string.live_link_reconnecting)
            LiveVisuals.HeroMode.DISCONNECTED -> stringResource(R.string.live_link_disconnected)
            LiveVisuals.HeroMode.NO_DATA -> stringResource(R.string.live_no_data)
            else -> stringResource(R.string.live_waiting)
        }
        Box(modifier.height(valueHeight), contentAlignment = Alignment.CenterStart) {
            Text(
                text,
                color = content,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                style = MaterialTheme.typography.titleMedium,
                autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = (big.value * 0.55f).coerceAtLeast(10f).sp, stepSize = 0.5.sp),
            )
        }
        return
    }
    val cpsHero = state.display.hero == HeroValue.CPS
    val unit = state.display.doseRateUnit
    val value = if (cpsHero) LiveFormat.cps(r.cps) else (if (r.doseRateEstimated) "≈" else "") + LiveFormat.doseRate(r.doseRateMicroSvH, unit)
    val unitText = if (cpsHero) stringResource(R.string.live_cps) else LiveFormat.doseRateUnit(r.doseRateMicroSvH, unit)
    val levelLabel = stringResource(levelText(state.level))
    val description = "$value\u00A0$unitText, $levelLabel"
    Row(
        modifier.height(valueHeight).semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            value,
            color = content,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum", lineHeight = big),
            autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = big, stepSize = 1.sp),
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.width(4.dp))
        Column(verticalArrangement = Arrangement.Center) {
            Text(
                unitText,
                color = content,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
            TrendIcon(r.trend, content, Modifier.size(14.dp))
        }
    }
}

/**
 * The chart of the Live screen in miniature: the same range, scale, metric and level colours, without axes, labels or
 * touch (a window this small has no room for them and takes no touches anyway).
 */
@Composable
private fun PipChart(state: LiveUiState, lineColor: Color?, modifier: Modifier = Modifier) {
    val chart = state.chart
    val metric = ChartMetric(state.display.hero == HeroValue.CPS, state.display.doseRateUnit)
    val now = state.nowWallMs
    val windowMs = chart.range.windowMs ?: (now - (chart.history.firstOrNull()?.wallMs ?: now)).coerceAtLeast(60_000)
    val from = now - windowMs
    var widthPx by remember { mutableIntStateOf(0) }
    val buckets = (widthPx / 3).coerceIn(30, 240)
    val runs = remember(chart.history, from, now, buckets, metric) {
        ChartMath.prepare(chart.history, from, now, buckets, metric::value, metric::errPct)
    }
    val all = remember(runs) { runs.flatten() }
    val bg = state.background.takeIf { it.phase == BackgroundPhase.SET }
    val bgValue = bg?.let { if (metric.cps) it.cps else it.doseRateMicroSvH?.let { d -> metric.unit.fromMicroSvH(d) } }
    // The same level ladder as the big chart: absolute dose-rate lines, and the relative ones over a set background.
    val ladder = buildList {
        if (!metric.cps) chart.doseRateThresholds.forEach { add(Threshold(metric.unit.fromMicroSvH(it.value), it.level)) }
        if (bgValue != null) chart.ratioThresholds.forEach { add(Threshold(bgValue * it.value, it.level)) }
    }
    val scale = remember(all, chart.logScale, bgValue) {
        val dataMax = all.maxOfOrNull { it.value } ?: 1.0
        val dataMin = all.minOfOrNull { it.value * 0.5 } ?: 0.1
        ChartMath.scale(dataMin, dataMax, chart.logScale, listOfNotNull(bgValue))
    }
    val sunlight = LocalLiveTokens.current.sunlight
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val calm = lineColor ?: levelPalette(levelColor(AlarmLevel.NONE), MaterialTheme.colorScheme.surface, sunlight).onSoft
    val baseline = (lineColor ?: MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = 0.5f)
    val strokeDp = LocalLiveTokens.current.chartStroke * 0.8f
    val description = all.lastOrNull()?.let {
        stringResource(
            R.string.live_chart_desc,
            stringResource(if (metric.cps) R.string.live_chart_title_cps else R.string.live_chart_title_dose),
            LiveFormat.duration(windowMs),
            metric.format(it.value),
            metric.format(all.maxOf { p -> p.peak }),
        )
    } ?: stringResource(R.string.live_chart_empty)
    Canvas(
        modifier
            .onSizeChanged { widthPx = it.width }
            .clipToBounds()
            .semantics { contentDescription = description },
    ) {
        val stroke = strokeDp.toPx()
        val top = stroke
        val plotH = size.height - stroke * 2
        fun x(t: Long) = ((t - from).toFloat() / windowMs.toFloat()) * size.width
        fun y(v: Double) = top + plotH * (1f - scale.fraction(v))
        if (bgValue != null && scale.contains(bgValue)) {
            val yy = y(bgValue)
            drawLine(baseline, Offset(0f, yy), Offset(size.width, yy), 1.dp.toPx(), cap = StrokeCap.Round)
        }
        fun colourOf(level: AlarmLevel) = if (lineColor != null || level == AlarmLevel.NONE) calm else LevelColors.of(level, dark)
        for (run in runs) {
            if (run.isEmpty()) continue
            // Soft area under the line, so the trace reads at a glance even when tiny.
            if (run.size >= 2) {
                val area = Path()
                area.moveTo(x(run.first().wallMs), size.height)
                run.forEach { area.lineTo(x(it.wallMs), y(it.value)) }
                area.lineTo(x(run.last().wallMs), size.height)
                area.close()
                drawPath(area, calm.copy(alpha = if (sunlight) 0.28f else 0.16f))
            }
            var seg = Path()
            var segLevel: AlarmLevel? = null
            var prev: ChartPoint? = null
            fun flush() {
                segLevel?.let { drawPath(seg, colourOf(it), style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
            }
            for (p in run) {
                // Coloured by the bucket's peak, so a short spike keeps its alarm colour (as on the big chart).
                val lvl = LiveVisuals.levelFor(p.peak, ladder)
                if (lvl != segLevel) {
                    flush()
                    seg = Path()
                    val start = prev ?: p
                    seg.moveTo(x(start.wallMs), y(start.value))
                    segLevel = lvl
                }
                seg.lineTo(x(p.wallMs), y(p.value))
                prev = p
            }
            flush()
        }
        all.lastOrNull()?.let {
            val c = colourOf(LiveVisuals.levelFor(it.value, ladder))
            drawCircle(c, stroke * 1.6f, Offset(x(it.wallMs), y(it.value)))
        }
    }
}

/** The other value (cps under a dose-rate hero, dose rate under a cps hero) and the dose since the survey started. */
@Composable
private fun PipFooter(state: LiveUiState, mode: LiveVisuals.HeroMode, content: Color, modifier: Modifier = Modifier) {
    val live = state.reading?.takeIf { mode == LiveVisuals.HeroMode.VALUE }
    val other = live?.let {
        if (state.display.hero == HeroValue.CPS) LiveFormat.doseRateText(it.doseRateMicroSvH, state.display.doseRateUnit)
        else LiveFormat.cps(it.cps) + "\u00A0" + stringResource(R.string.live_cps)
    }
    val dose = state.sessionDoseMicroSv?.let { stringResource(R.string.live_pip_session_dose, LiveFormat.doseText(it)) }
    if (other == null && dose == null) return
    val style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        other?.let { Text(it, style = style, color = content, fontWeight = FontWeight.SemiBold, maxLines = 1) }
        Spacer(Modifier.weight(1f))
        dose?.let { Text(it, style = style, color = content.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Preview(name = "Picture-in-picture, calm", widthDp = 240, heightDp = 180)
@Composable
private fun LivePipCalmPreview() {
    FieldTickTheme(display = LiveSamples.calm().display) { LivePip(LiveSamples.calm()) }
}

@Preview(name = "Picture-in-picture, small, lost", widthDp = 144, heightDp = 108)
@Composable
private fun LivePipLostPreview() {
    val state = LiveSamples.reconnecting()
    FieldTickTheme(display = state.display) { LivePip(state) }
}
