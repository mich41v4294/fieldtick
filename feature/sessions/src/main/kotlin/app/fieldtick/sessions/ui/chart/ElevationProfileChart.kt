package app.fieldtick.sessions.ui.chart

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.LocalSunlightMode
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.chart.Axis
import app.fieldtick.sessions.R
import app.fieldtick.sessions.chart.ProfileAxis
import app.fieldtick.sessions.chart.ProfileChartModel
import app.fieldtick.sessions.chart.ProfileViewport
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.ElevationProfileUi
import app.fieldtick.sessions.ui.SessionChartSelection
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import androidx.compose.material3.MaterialTheme
import kotlin.math.abs
import kotlin.math.max

/**
 * Elevation (left axis, filled area) and dose rate (right axis, line coloured by the map's dose bands) along the
 * walked track. The x axis is distance or time ([axis]).
 *
 * The chart is controlled: [selection] is the highlighted position (set by this chart, the dose chart or a tap on the
 * map) and [onSelect] reports a new one. One finger drags to read values, two fingers pinch/pan to zoom; the page keeps
 * scrolling vertically. For TalkBack and keyboard users the track is split into segments that Next/Previous actions
 * (and the arrow keys) step through.
 */
@Composable
fun ElevationProfileChart(
    ui: ElevationProfileUi,
    axis: ProfileAxis,
    selection: SessionChartSelection?,
    onSelect: (SessionChartSelection?) -> Unit,
    modifier: Modifier = Modifier,
    doseUnit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
    findTimes: List<Long> = emptyList(),
    height: Dp = 240.dp,
) {
    val profile = ui.profile
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val colors = MaterialTheme.colorScheme
    val sunlight = LocalSunlightMode.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.tabular().copy(color = colors.onSurfaceVariant)
    val model = remember(profile, axis, findTimes) { ProfileChartModel(profile, axis, findTimes) }
    var viewport by remember(profile, axis) { mutableStateOf(model.full) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var focused by remember { mutableStateOf(false) }
    val currentSelect by rememberUpdatedState(onSelect)
    val currentViewport by rememberUpdatedState(viewport)
    val touchSlop = LocalViewConfiguration.current.touchSlop

    val leftPad = with(density) { 46.dp.toPx() }
    val rightPad = with(density) { 44.dp.toPx() }
    val topPad = with(density) { 26.dp.toPx() }
    val bottomPad = with(density) { 22.dp.toPx() }
    val plotW = (canvasSize.width - leftPad - rightPad).coerceAtLeast(1f)
    val doseRuns = remember(model, plotW, viewport) { model.doseRuns(plotW.toInt(), viewport) }
    val plotH = (canvasSize.height - topPad - bottomPad).coerceAtLeast(1f)

    fun axisAt(x: Float, vp: ProfileViewport) = vp.from + ((x - leftPad) / plotW).coerceIn(0f, 1f).toDouble() * vp.span
    fun selectionAt(i: Int): SessionChartSelection {
        val p = profile.points[i]
        return SessionChartSelection(p.wallMs, p.doseRateMicroSvH, p.doseMaxMicroSvH)
    }

    // The highlighted point, if the selection lies on this track.
    val selected: Int? = selection?.let { s ->
        if (s.timeMs < profile.startMs - 60_000L || s.timeMs > profile.endMs + 60_000L) null else model.indexOfTime(s.timeMs)
    }
    val currentSelected by rememberUpdatedState(selected)
    val peak = profile.maxDosePoint

    val scrubTemplate = stringResource(R.string.st_profile_scrub)
    fun describe(i: Int): String {
        val p = profile.points[i]
        val where = when (axis) {
            ProfileAxis.DISTANCE -> SessionFormat.distance(p.distanceM, locale)
            ProfileAxis.TIME -> SessionFormat.time(p.wallMs, locale, zone)
        }
        return String.format(
            locale, scrubTemplate, where, SessionFormat.elevation(p.elevationM, locale),
            SessionFormat.doseRateWithUnit(p.doseRateMicroSvH, locale, doseUnit),
        )
    }

    val summary = stringResource(
        R.string.st_profile_cd,
        SessionFormat.distance(profile.totalDistanceM, locale),
        SessionFormat.elevation(profile.ascentM, locale),
        SessionFormat.elevation(profile.descentM, locale),
        SessionFormat.elevation(profile.minElevationM, locale),
        SessionFormat.elevation(profile.maxElevationM, locale),
        SessionFormat.doseRateWithUnit(peak.doseMaxMicroSvH, locale, doseUnit),
        when (axis) {
            ProfileAxis.DISTANCE -> SessionFormat.distance(peak.distanceM, locale)
            ProfileAxis.TIME -> SessionFormat.time(peak.wallMs, locale, zone)
        },
    )
    val next = stringResource(R.string.st_profile_next_segment)
    val previous = stringResource(R.string.st_profile_previous_segment)
    val reset = stringResource(R.string.st_profile_reset_zoom)
    val selectedLabel = selected?.let(::describe)

    fun step(forward: Boolean) {
        currentSelect(selectionAt(model.stepSegment(selected, currentViewport, forward)))
    }

    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .semantics {
                contentDescription = summary
                selectedLabel?.let { stateDescription = it }
                customActions = buildList {
                    add(CustomAccessibilityAction(next) { step(true); true })
                    add(CustomAccessibilityAction(previous) { step(false); true })
                    if (model.isZoomed(viewport)) add(CustomAccessibilityAction(reset) { viewport = model.full; true })
                }
            }
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionRight -> { step(true); true }
                    Key.DirectionLeft -> { step(false); true }
                    Key.MoveHome -> { currentSelect(selectionAt(0)); true }
                    Key.MoveEnd -> { currentSelect(selectionAt(profile.points.lastIndex)); true }
                    Key.Plus, Key.Equals, Key.NumPadAdd -> {
                        val vp = currentViewport
                        viewport = model.zoom(vp, 1.5, selected?.let { model.x(it) } ?: (vp.from + vp.span / 2)); true
                    }
                    Key.Minus, Key.NumPadSubtract -> {
                        val vp = currentViewport
                        viewport = model.zoom(vp, 1 / 1.5, selected?.let { model.x(it) } ?: (vp.from + vp.span / 2)); true
                    }
                    Key.Escape -> if (selected != null) { currentSelect(null); true } else false
                    else -> false
                }
            }
            .onFocusChanged { focused = it.isFocused }
            .focusable(interactionSource = remember { MutableInteractionSource() }),
    ) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(height)
                .onSizeChanged { canvasSize = it }
                .pointerInput(model, plotW, leftPad) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // 0 = undecided (a tap if it ends here), 1 = scrub, 2 = pinch, 3 = vertical scroll (not ours).
                        var mode = 0
                        var prevSpan = 0f
                        var prevCenter = 0f
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (mode != 1 && mode != 2 && event.changes.any { it.isConsumed }) mode = 3
                            if (pressed.size >= 2 && mode != 3) {
                                mode = 2
                                val a = pressed[0].position.x
                                val b = pressed[1].position.x
                                val span = abs(a - b).coerceAtLeast(1f)
                                val center = (a + b) / 2f
                                if (prevSpan > 0f) {
                                    val before = currentViewport
                                    val anchor = axisAt(prevCenter, before)
                                    var next = model.zoom(before, (span / prevSpan).toDouble(), anchor)
                                    // Keep the value that was under the fingers under them (two-finger pan).
                                    next = model.pan(next, anchor - axisAt(center, next))
                                    viewport = next
                                }
                                prevSpan = span
                                prevCenter = center
                                pressed.forEach { it.consume() }
                            } else {
                                prevSpan = 0f
                                if (mode != 2 && mode != 3) {
                                    val c = pressed[0]
                                    val dx = c.position.x - down.position.x
                                    val dy = c.position.y - down.position.y
                                    if (mode == 0 && (abs(dx) > touchSlop || abs(dy) > touchSlop)) mode = if (abs(dx) >= abs(dy)) 1 else 3
                                    if (mode == 1) {
                                        currentSelect(selectionAt(model.nearestIndex(axisAt(c.position.x, currentViewport))))
                                        c.consume()
                                    }
                                }
                            }
                        }
                        if (mode == 0) {
                            // A tap places the cursor; a second tap anywhere clears it.
                            currentSelect(
                                if (currentSelected == null) selectionAt(model.nearestIndex(axisAt(down.position.x, currentViewport))) else null,
                            )
                        }
                    }
                },
        ) {
            if (canvasSize.width <= 0 || canvasSize.height <= 0) return@Canvas
            val vp = viewport
            val (eLo, eHi) = model.elevationRange(vp)
            val (dLo, dHi) = model.doseRange(vp)
            fun px(v: Double) = leftPad + (((v - vp.from) / vp.span) * plotW).toFloat()
            fun ey(v: Double) = topPad + plotH - (((v - eLo) / (eHi - eLo)).coerceIn(-0.2, 1.2) * plotH).toFloat()
            fun dy(v: Double) = topPad + plotH - (((v - dLo) / (dHi - dLo)).coerceIn(0.0, 1.05) * plotH).toFloat()
            val hair = 1.dp.toPx()
            val stroke = (if (sunlight) 3.dp else 2.dp).toPx()
            val clipRight = leftPad + plotW

            // Axis unit captions above each label column, so bare tick numbers are never ambiguous.
            run {
                val mu = measurer.measure("m", labelStyle)
                drawText(mu, topLeft = Offset((leftPad - mu.size.width - 6.dp.toPx()).coerceAtLeast(0f), topPad - mu.size.height - 6.dp.toPx()))
                val du = measurer.measure(doseUnit.label, labelStyle.copy(color = colors.onSurfaceVariant))
                drawText(du, topLeft = Offset(clipRight + 6.dp.toPx(), topPad - du.size.height - 6.dp.toPx()))
            }
            // Elevation grid + left labels.
            for (v in Axis.niceTicks(eLo, eHi, 4).ifEmpty { listOf(eLo) }) {
                val yy = ey(v)
                drawLine(colors.outlineVariant.copy(alpha = 0.6f), Offset(leftPad, yy), Offset(clipRight, yy), hair)
                val m = measurer.measure(SessionFormat.elevation(v, locale, withUnit = false), labelStyle)
                drawText(m, topLeft = Offset((leftPad - m.size.width - 6.dp.toPx()).coerceAtLeast(0f), yy - m.size.height / 2f))
            }
            // Dose right labels.
            for (v in Axis.niceTicks(dLo, dHi, 4).ifEmpty { listOf(dLo) }) {
                val m = measurer.measure(SessionFormat.doseRate(v, locale, doseUnit), labelStyle.copy(color = colors.onSurfaceVariant))
                drawText(m, topLeft = Offset(clipRight + 6.dp.toPx(), dy(v) - m.size.height / 2f))
            }
            // X labels.
            val count = (plotW / 80.dp.toPx()).toInt().coerceAtLeast(2)
            for (t in model.xTicks(vp, count)) {
                val xx = px(t)
                drawLine(colors.outlineVariant.copy(alpha = 0.35f), Offset(xx, topPad), Offset(xx, topPad + plotH), hair)
                val label = when (axis) {
                    ProfileAxis.DISTANCE -> SessionFormat.distance(t, locale)
                    ProfileAxis.TIME -> SessionFormat.duration(t.toLong())
                }
                val m = measurer.measure(label, labelStyle)
                val lx = (xx - m.size.width / 2f).coerceIn(leftPad, max(leftPad, size.width - m.size.width - 2.dp.toPx()))
                drawText(m, topLeft = Offset(lx, topPad + plotH + 4.dp.toPx()))
            }

            val range = model.visible(vp)
            val pts = profile.points

            // Elevation area + line, broken at recording gaps.
            clipPlot(leftPad, topPad, plotW, plotH) {
                var segStart = range.first
                for (i in range) {
                    val last = i == range.last
                    val breakHere = !last && pts[i + 1].gapBefore
                    if (last || breakHere) {
                        drawElevationSegment((segStart..i).toList(), ::px, ::ey, model, topPad + plotH, colors.secondary, stroke * 0.75f)
                        segStart = i + 1
                    }
                }
            }

            // Dose line: the same width-based merge as the dose-rate chart, in the dose-band colour of each column,
            // with a faint line for the column peaks. Runs break at recording gaps.
            clipPlot(leftPad, topPad, plotW, plotH) {
                for (run in doseRuns) {
                    if (run.size == 1) {
                        val c = run[0]
                        drawCircle(Color(ui.colorsArgb[c.index]), stroke, Offset(px(model.x(c.index)), dy(c.mean)))
                        continue
                    }
                    for (j in 1 until run.size) {
                        val a = run[j - 1]
                        val b = run[j]
                        val col = Color(ui.colorsArgb[b.index])
                        drawLine(col.copy(alpha = 0.3f), Offset(px(model.x(a.index)), dy(a.max)), Offset(px(model.x(b.index)), dy(b.max)), hair, StrokeCap.Round)
                        drawLine(col, Offset(px(model.x(a.index)), dy(a.mean)), Offset(px(model.x(b.index)), dy(b.mean)), stroke, StrokeCap.Round)
                    }
                }
            }

            // Finds on the elevation line.
            for ((x, e) in model.findMarkers()) {
                if (x < vp.from || x > vp.to) continue
                val xx = px(x)
                val yy = ey(e)
                val s = 5.dp.toPx()
                val diamond = Path().apply { moveTo(xx, yy - s); lineTo(xx + s, yy); lineTo(xx, yy + s); lineTo(xx - s, yy); close() }
                drawPath(diamond, colors.surface, style = Stroke(hair * 3))
                drawPath(diamond, colors.tertiary)
            }

            // Peak dose.
            val peakX = model.x(profile.maxDoseIndex)
            if (peakX >= vp.from && peakX <= vp.to) {
                val xx = px(peakX)
                val yy = dy(peak.doseMaxMicroSvH)
                drawCircle(colors.surface, 5.dp.toPx(), Offset(xx, yy))
                drawCircle(Color(ui.peakColorArgb ?: ui.colorsArgb[profile.maxDoseIndex]), 3.5.dp.toPx(), Offset(xx, yy))
            }

            // Cursor.
            selected?.let { i ->
                val x = model.x(i)
                if (x >= vp.from && x <= vp.to) {
                    val xx = px(x)
                    drawLine(colors.onSurface.copy(alpha = 0.7f), Offset(xx, topPad), Offset(xx, topPad + plotH), hair * 1.5f)
                    drawCircle(colors.onSurface, 4.dp.toPx(), Offset(xx, ey(pts[i].elevationM)))
                    drawCircle(colors.surface, 5.dp.toPx(), Offset(xx, dy(pts[i].doseRateMicroSvH)))
                    drawCircle(Color(ui.colorsArgb[i]), 3.5.dp.toPx(), Offset(xx, dy(pts[i].doseRateMicroSvH)))
                    selectedLabel?.let { label ->
                        drawTooltip(measurer.measure(label, labelStyle.copy(color = colors.inverseOnSurface)), xx, colors.inverseSurface)
                    }
                }
            }

            if (focused) {
                drawRoundRect(colors.primary, Offset.Zero, size, CornerRadius(12.dp.toPx()), style = Stroke(2.dp.toPx()))
            }
        }
    }
}

private inline fun DrawScope.clipPlot(left: Float, top: Float, w: Float, h: Float, block: DrawScope.() -> Unit) {
    clipRect(left, top, left + w, top + h, block = block)
}

private fun DrawScope.drawElevationSegment(
    indices: List<Int>,
    px: (Double) -> Float,
    ey: (Double) -> Float,
    model: ProfileChartModel,
    baseY: Float,
    color: Color,
    strokeWidth: Float,
) {
    if (indices.size < 2) return
    val line = Path()
    indices.forEachIndexed { k, i ->
        val x = px(model.x(i))
        val y = ey(model.profile.points[i].elevationM)
        if (k == 0) line.moveTo(x, y) else line.lineTo(x, y)
    }
    val area = Path().apply {
        addPath(line)
        lineTo(px(model.x(indices.last())), baseY)
        lineTo(px(model.x(indices.first())), baseY)
        close()
    }
    drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.38f), color.copy(alpha = 0.06f)), startY = 0f, endY = baseY))
    drawPath(line, color, style = Stroke(strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.drawTooltip(m: TextLayoutResult, cx: Float, bg: Color) {
    val padH = 8.dp.toPx()
    val padV = 4.dp.toPx()
    val w = m.size.width + 2 * padH
    val h = m.size.height + 2 * padV
    val left = (cx - w / 2).coerceIn(0f, max(0f, size.width - w))
    drawRoundRect(bg, Offset(left, 0f), Size(w, h), CornerRadius(h / 2, h / 2))
    drawText(m, topLeft = Offset(left + padH, padV))
}
