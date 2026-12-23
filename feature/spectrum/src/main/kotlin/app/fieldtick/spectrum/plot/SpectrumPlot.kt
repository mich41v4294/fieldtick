package app.fieldtick.spectrum.plot

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.fieldtick.signal.spectrum.EnergyResolution
import app.fieldtick.signal.spectrum.GammaLine
import app.fieldtick.signal.spectrum.IsotopeLibrary
import app.fieldtick.signal.spectrum.Peak
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.signal.spectrum.StandardWindows
import app.fieldtick.spectrum.SpectrumColors
import app.fieldtick.spectrum.YUnit
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** A library line drawn as a marker. */
internal class MarkerLine(val line: GammaLine, val label: String, val priority: Float, val fwhmKeV: Double)

/** Standard analysis windows, for ROI shading. */
internal class RoiWindow(val series: Series, val name: String, val loKeV: Double, val hiKeV: Double)

internal val StandardRois = listOf(
    RoiWindow(Series.K40, "K", 1370.0, 1570.0),
    RoiWindow(Series.U238, "U", 1660.0, 1860.0),
    RoiWindow(Series.TH232, "Th", 2410.0, 2810.0),
)

/** Lines that identify a series best get label priority over weak neighbours. */
private val KeyLines = setOf(609.3, 1764.5, 1120.3, 351.9, 2614.5, 583.2, 911.2, 238.6, 1460.8, 661.7, 59.5, 186.2)

internal fun markerLabel(line: GammaLine): String {
    val e = if (line.energyKeV < 100) String.format(java.util.Locale.ROOT, "%.1f", line.energyKeV) else line.energyKeV.roundToInt().toString()
    return "${line.nuclide} $e"
}

internal fun markerLinesFor(series: Set<Series>, resolution: EnergyResolution): List<MarkerLine> =
    IsotopeLibrary.primaryLines.filter { it.series in series }.map {
        val key = if (it.energyKeV in KeyLines) 10f else 0f
        MarkerLine(it, markerLabel(it), key + it.intensity.toFloat(), resolution.fwhmKeV(it.energyKeV))
    }

internal fun peakLabel(p: Peak): String = p.bestMatch?.let { markerLabel(it) } ?: "${p.energyKeV.roundToInt()} keV"

/**
 * Which markers are confirmed by a found peak, and which peaks still need their own label.
 * A peak whose best library match is a shown marker line "lights up" that marker instead of getting a
 * duplicate label; other peaks (unmatched, or matched to a line that isn't shown) keep their label.
 */
internal class MarkerMatch(val detected: BooleanArray, val peakNeedsLabel: BooleanArray)

internal fun matchMarkers(markers: List<MarkerLine>, peaks: List<Peak>): MarkerMatch {
    val detected = BooleanArray(markers.size)
    val needs = BooleanArray(peaks.size) { true }
    for ((pi, p) in peaks.withIndex()) {
        val best = p.bestMatch ?: continue
        val mi = markers.indexOfFirst { it.line == best }
        if (mi >= 0) {
            detected[mi] = true
            needs[pi] = false
        }
    }
    return MarkerMatch(detected, needs)
}

/** Nearest library line within 1.5 FWHM of [keV] (primary lines preferred), or null. */
internal fun nearestLine(keV: Double, resolution: EnergyResolution): GammaLine? =
    IsotopeLibrary.match(keV, 1.5 * resolution.fwhmKeV(keV)).firstOrNull()

/** Everything drawn that is not interaction state. */
internal class PlotContent(
    val model: PlotModel,
    val log: Boolean,
    val markers: List<MarkerLine>,
    val peaks: List<Peak>,
    val showPeaks: Boolean,
    val rois: StandardWindows?,
    val showRois: Boolean,
    val showBackground: Boolean,
    val showCompare: Boolean,
    val resolution: EnergyResolution,
    /** Markers light up only when peaks are shown, so hiding peaks hides every peak-derived cue. */
    val match: MarkerMatch = matchMarkers(markers, if (showPeaks) peaks else emptyList()),
)

/**
 * Spectrum plot: filled trace + overlays, isotope markers with resolution bands, peak labels, ROI shading,
 * lin/log axes, pinch-zoom (two fingers, energy axis only), one-finger horizontal scrub for the crosshair,
 * tap to place the crosshair, double-tap to reset. Vertical drags fall through to the parent scroll.
 *
 * Paths and text layouts are cached; per frame only the visible bins are re-projected into re-used paths.
 */
@Composable
internal fun SpectrumPlot(
    content: PlotContent,
    state: SpectrumPlotState,
    colors: SpectrumColors,
    modifier: Modifier = Modifier,
    description: String = "Gamma spectrum plot",
) {
    val measurer = rememberTextMeasurer(cacheSize = 96)
    val typo = MaterialTheme.typography
    val tickStyle = remember(typo, colors) {
        typo.labelSmall.copy(color = colors.axisText, fontFeatureSettings = "tnum", fontWeight = if (colors.highContrast) FontWeight.SemiBold else FontWeight.Normal)
    }
    val painter = remember { PlotPainter() }
    LaunchedEffect(content.model.domainMinKeV, content.model.domainMaxKeV) {
        state.updateDomain(content.model.domainMinKeV, content.model.domainMaxKeV)
    }
    // Pre-measured static labels (markers, peaks, ROIs): measured once per content change, not per frame.
    val markerLayouts = remember(content.markers, tickStyle, colors) {
        content.markers.map { m ->
            measurer.measure(m.label, tickStyle.copy(color = colors.series(m.line.series), fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Clip)
        }
    }
    val peakLayouts = remember(content.peaks, tickStyle, colors) {
        content.peaks.map { p ->
            val c = p.bestMatch?.let { colors.series(it.series) } ?: colors.text
            measurer.measure(peakLabel(p), tickStyle.copy(color = c, fontWeight = FontWeight.SemiBold), maxLines = 1)
        }
    }
    val roiLayouts = remember(content.rois, tickStyle, colors, content.model.liveTimeS) {
        StandardRois.map { r ->
            val res = when (r.series) {
                Series.K40 -> content.rois?.potassium
                Series.U238 -> content.rois?.uranium
                else -> content.rois?.thorium
            }
            val txt = if (res != null && res.available) "${r.name} ${PlotMath.compactNumber(res.netCps(content.model.liveTimeS))} cps" else r.name
            measurer.measure(txt, tickStyle.copy(color = colors.series(r.series), fontWeight = FontWeight.SemiBold), maxLines = 1)
        }
    }
    Canvas(
        modifier
            .semantics { contentDescription = description }
            .pointerInput(state) {
                detectTapGestures(
                    onTap = { pos -> painter.keVAt(pos.x)?.let { state.cursorKeV = it } },
                    onDoubleTap = {
                        state.resetZoom()
                        state.cursorKeV = null
                    },
                )
            }
            .pointerInput(state) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var mode = 0 // 0 undecided, 1 scrub, 2 zoom/pan, -1 not ours (vertical scroll)
                    var dx = 0f
                    var dy = 0f
                    var prevSpan = -1f
                    var prevCentroid = Float.NaN
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2 && mode != -1) mode = 2
                        when (mode) {
                            0 -> {
                                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                                dx += c.position.x - c.previousPosition.x
                                dy += c.position.y - c.previousPosition.y
                                if (abs(dx) > slop && abs(dx) > abs(dy)) {
                                    mode = 1
                                    painter.keVAt(c.position.x)?.let { state.cursorKeV = it }
                                    c.consume()
                                } else if (abs(dy) > slop) mode = -1
                            }
                            1 -> {
                                val c = pressed.first()
                                painter.keVAt(c.position.x)?.let { state.cursorKeV = it }
                                if (c.positionChanged()) c.consume()
                            }
                            2 -> {
                                var lo = Float.MAX_VALUE
                                var hi = -Float.MAX_VALUE
                                var sum = 0f
                                for (p in pressed) {
                                    lo = min(lo, p.position.x); hi = max(hi, p.position.x); sum += p.position.x
                                }
                                val span = hi - lo
                                val centroid = sum / pressed.size
                                if (pressed.size >= 2 && prevSpan > 0f && span > 24f) {
                                    painter.keVAt(centroid, clamp = true)?.let { f -> state.zoomBy((span / prevSpan).toDouble(), f) }
                                }
                                if (!prevCentroid.isNaN()) {
                                    val kpp = painter.keVPerPixel()
                                    if (kpp > 0) state.panBy(-(centroid - prevCentroid) * kpp)
                                }
                                prevSpan = if (pressed.size >= 2) span else -1f
                                prevCentroid = centroid
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                            else -> break
                        }
                    }
                }
            },
    ) {
        with(painter) {
            draw(content, state, colors, measurer, tickStyle, markerLayouts, peakLayouts, roiLayouts, this@Canvas)
        }
    }
}

/** Holds re-used drawing objects and the last frame's geometry (for gesture → energy mapping). */
internal class PlotPainter {
    private val mainPath = Path()
    private val fillPath = Path()
    private val bgPath = Path()
    private val cmpPath = Path()
    private val markerPlacer = LabelPlacer(32)
    private val peakPlacer = LabelPlacer(32)
    private val roiPlacer = LabelPlacer(4)
    private var dash: PathEffect? = null
    private var dashDensity = 0f

    // Last frame geometry (plain fields: read by gesture handlers, never trigger recomposition).
    private var plotLeft = 0f
    private var plotRight = 1f
    private var winMin = 0.0
    private var winMax = 1.0

    fun keVAt(x: Float, clamp: Boolean = false): Double? {
        if (plotRight <= plotLeft) return null
        val xx = if (clamp) x.coerceIn(plotLeft, plotRight) else x
        if (xx < plotLeft - 1f || xx > plotRight + 1f) return null
        return PlotMath.unmap(xx, winMin, winMax, plotLeft, plotRight).coerceIn(winMin, winMax)
    }

    fun keVPerPixel(): Double = if (plotRight > plotLeft) (winMax - winMin) / (plotRight - plotLeft) else 0.0

    fun DrawScope.draw(
        c: PlotContent,
        state: SpectrumPlotState,
        colors: SpectrumColors,
        measurer: TextMeasurer,
        tickStyle: TextStyle,
        markerLayouts: List<TextLayoutResult>,
        peakLayouts: List<TextLayoutResult>,
        roiLayouts: List<TextLayoutResult>,
        density: Density,
    ) {
        val m = c.model
        val hc = colors.highContrast
        val px1 = 1.dp.toPx()
        val wMin = state.windowMinKeV.takeUnless { it.isNaN() } ?: m.domainMinKeV
        val wMax = state.windowMaxKeV.takeUnless { it.isNaN() } ?: m.domainMaxKeV
        if (!(wMax > wMin)) return
        if (dash == null || dashDensity != density.density) {
            dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
            dashDensity = density.density
        }

        // ---- Visible y range (auto-fit to the visible energy window) -------------------------
        val wMinF = wMin.toFloat()
        val wMaxF = wMax.toFloat()
        var yLo = Double.POSITIVE_INFINITY
        var yHi = Double.NEGATIVE_INFINITY
        fun scan(line: PlotLine?) {
            if (line == null || line.size == 0) return
            val a = max(0, line.lowerIndex(wMinF) - 1)
            val b = min(line.size - 1, line.lowerIndex(wMaxF))
            for (i in a..b) {
                val v = if (c.log) line.logValues[i].toDouble() else line.values[i].toDouble()
                if (v < yLo) yLo = v
                if (v > yHi) yHi = v
            }
        }
        scan(m.main)
        if (c.showBackground) scan(m.background)
        if (c.showCompare) scan(m.compare)
        val floorT = log10(m.logFloor)
        if (!yLo.isFinite() || !yHi.isFinite()) {
            yLo = if (c.log) floorT else 0.0; yHi = if (c.log) floorT + 2 else 1.0
        }
        if (c.log) {
            yLo = max(floorT, yLo - 0.15)
            yHi = max(yHi, yLo + 1.0)
        } else {
            yLo = min(0.0, yLo)
            if (yHi <= yLo) yHi = yLo + 1.0
        }

        // ---- Layout ----------------------------------------------------------------------------
        val labelH = measurer.measure("0", tickStyle).size.height.toFloat()
        val laneGap = 2.dp.toPx()
        val laneH = labelH + 4.dp.toPx()
        val lanes = if (c.markers.isEmpty()) 0 else 3
        val lanesTop = 2.dp.toPx()
        val plotTop = lanesTop + lanes * (laneH + laneGap) + if (lanes == 0) 6.dp.toPx() else 2.dp.toPx()
        val xLabelGap = 4.dp.toPx()
        val plotBottom = size.height - labelH - xLabelGap - 2.dp.toPx()
        // y ticks first: the gutter width depends on their labels.
        val yTicks = if (c.log) PlotMath.logTicks(10.0.pow(yLo), 10.0.pow(yHi), maxMajor = max(2, ((plotBottom - plotTop) / (labelH * 2.6f)).toInt()))
        else PlotMath.linearTicks(yLo, yHi, targetMajor = max(2, ((plotBottom - plotTop) / (labelH * 3.2f)).toInt()))
        var gutter = 0f
        for (t in yTicks) if (t.major) gutter = max(gutter, measurer.measure(PlotMath.compactNumber(t.value), tickStyle).size.width.toFloat())
        val plotLeft = gutter + 6.dp.toPx()
        val plotRight = size.width - 6.dp.toPx()
        if (plotRight - plotLeft < 40f || plotBottom - plotTop < 40f) return
        // Headroom for peak labels above the apex.
        val headFrac = if (c.showPeaks && c.peaks.isNotEmpty()) ((labelH + 10.dp.toPx()) / (plotBottom - plotTop)).toDouble() else 0.04
        val ySpan = yHi - yLo
        yHi += ySpan * headFrac / (1 - headFrac)
        this@PlotPainter.plotLeft = plotLeft
        this@PlotPainter.plotRight = plotRight
        winMin = wMin
        winMax = wMax

        fun xOf(keV: Double): Float = PlotMath.lerpMap(keV, wMin, wMax, plotLeft, plotRight)
        fun yOfT(t: Double): Float = PlotMath.lerpMap(t, yLo, yHi, plotBottom, plotTop)
        fun yOfValue(v: Double): Float = yOfT(if (c.log) PlotMath.yTransform(v, true, m.logFloor) else v)

        // ---- Grid & y labels -------------------------------------------------------------------
        val gridStroke = if (hc) px1 else px1 * 0.75f
        for (t in yTicks) {
            val tv = if (c.log) log10(t.value) else t.value
            val y = yOfT(tv)
            if (y < plotTop - 0.5f || y > plotBottom + 0.5f) continue
            if (t.major) {
                drawLine(colors.grid, Offset(plotLeft, y), Offset(plotRight, y), gridStroke)
                val lay = measurer.measure(PlotMath.compactNumber(t.value), tickStyle)
                drawText(lay, topLeft = Offset(plotLeft - 4.dp.toPx() - lay.size.width, (y - lay.size.height / 2f).coerceIn(plotTop - lay.size.height / 2f, plotBottom - lay.size.height / 2f)))
            } else {
                drawLine(colors.grid, Offset(plotLeft, y), Offset(plotLeft + 4.dp.toPx(), y), gridStroke)
            }
        }
        val xTicks = PlotMath.linearTicks(wMin, wMax, targetMajor = max(2, ((plotRight - plotLeft) / (measurer.measure("0000", tickStyle).size.width * 1.7f)).toInt()))
        val xStep = xTicks.zipWithNext().firstOrNull { it.first.major }?.let { (it.second.value - it.first.value) * 2 } ?: 100.0
        var lastLabelRight = -Float.MAX_VALUE
        val unitLay = measurer.measure("keV", tickStyle)
        for (t in xTicks) {
            val x = xOf(t.value)
            if (x < plotLeft - 0.5f || x > plotRight + 0.5f) continue
            if (t.major) {
                drawLine(colors.grid, Offset(x, plotTop), Offset(x, plotBottom), gridStroke)
                val lay = measurer.measure(PlotMath.energyLabel(t.value, xStep), tickStyle)
                val lx = (x - lay.size.width / 2f).coerceIn(plotLeft, size.width - lay.size.width)
                if (lx > lastLabelRight + 6.dp.toPx()) {
                    drawText(lay, topLeft = Offset(lx, plotBottom + xLabelGap))
                    lastLabelRight = lx + lay.size.width
                }
            } else {
                drawLine(colors.grid, Offset(x, plotBottom - 4.dp.toPx()), Offset(x, plotBottom), gridStroke)
            }
        }
        // X unit in the empty corner below the y labels.
        drawText(unitLay, topLeft = Offset((plotLeft - 4.dp.toPx() - unitLay.size.width).coerceAtLeast(0f), plotBottom + xLabelGap))
        // Y unit, top-left inside the plot.
        val yUnitLay = measurer.measure(if (m.unit == YUnit.COUNTS) (if (m.subtracted) "net counts / ch" else "counts / ch") else (if (m.subtracted) "net cps / keV" else "cps / keV"), tickStyle)

        clipRect(plotLeft, plotTop - lanes * (laneH + laneGap) - 2.dp.toPx(), plotRight, plotBottom) {
            // ---- ROI windows ------------------------------------------------------------------
            if (c.showRois) {
                for ((i, r) in StandardRois.withIndex()) {
                    val x0 = xOf(r.loKeV)
                    val x1 = xOf(r.hiKeV)
                    if (x1 < plotLeft || x0 > plotRight) continue
                    drawRect(colors.seriesBand(r.series), Offset(x0, plotTop), Size(x1 - x0, plotBottom - plotTop))
                    // Window edges make the band readable even where it overlaps a marker band.
                    drawLine(colors.series(r.series).copy(alpha = 0.5f), Offset(x0, plotTop), Offset(x0, plotBottom), px1)
                    drawLine(colors.series(r.series).copy(alpha = 0.5f), Offset(x1, plotTop), Offset(x1, plotBottom), px1)
                }
            }

            // ---- Marker resolution bands ----------------------------------------------------
            for ((mi, mk) in c.markers.withIndex()) {
                if (!c.match.detected[mi]) continue
                val e = mk.line.energyKeV
                if (e < wMin - mk.fwhmKeV || e > wMax + mk.fwhmKeV) continue
                val x0 = xOf(e - mk.fwhmKeV / 2)
                val x1 = xOf(e + mk.fwhmKeV / 2)
                drawRect(colors.seriesBand(mk.line.series), Offset(x0, plotTop), Size(max(x1 - x0, px1), plotBottom - plotTop))
            }

            // ---- Overlays & main trace ------------------------------------------------------------
            val strokeMain = if (hc) 2.5.dp.toPx() else 1.6.dp.toPx()
            val strokeOverlay = if (hc) 2.dp.toPx() else 1.25.dp.toPx()
            if (c.showCompare && m.compare != null) {
                buildLine(m.compare, c.log, wMinF, wMaxF, ::xOf, ::yOfT, cmpPath, null, plotBottom)
                drawPath(cmpPath, colors.compare, style = Stroke(strokeOverlay, join = StrokeJoin.Round, cap = StrokeCap.Round))
            }
            buildLine(m.main, c.log, wMinF, wMaxF, ::xOf, ::yOfT, mainPath, fillPath, if (c.log) plotBottom else yOfT(0.0).coerceIn(plotTop, plotBottom))
            drawPath(fillPath, Brush.verticalGradient(listOf(colors.traceFillTop, colors.traceFillBottom), startY = plotTop, endY = plotBottom))
            if (c.showBackground && m.background != null) {
                buildLine(m.background, c.log, wMinF, wMaxF, ::xOf, ::yOfT, bgPath, null, plotBottom)
                drawPath(bgPath, colors.background, style = Stroke(strokeOverlay, join = StrokeJoin.Round, cap = StrokeCap.Round))
            }
            drawPath(mainPath, colors.trace, style = Stroke(strokeMain, join = StrokeJoin.Round, cap = StrokeCap.Round))
            if (!c.log && yLo < 0) {
                val y0 = yOfT(0.0)
                drawLine(colors.zeroLine, Offset(plotLeft, y0), Offset(plotRight, y0), px1)
            }

            // ---- Marker lines + lane labels ------------------------------------------------------
            markerPlacer.reset()
            val padX = 4.dp.toPx()
            for ((i, mk) in c.markers.withIndex()) {
                val x = xOf(mk.line.energyKeV)
                val w = markerLayouts[i].size.width + 2 * padX
                // Pills are centred on the line; near the edges they are nudged inside.
                val l = (x - w / 2).coerceIn(plotLeft, plotRight - w)
                val visible = x >= plotLeft && x <= plotRight
                // Lines confirmed by a found peak win label space over expected-but-absent ones.
                markerPlacer.add(if (visible) l else -1e6f, lanesTop, w, laneH, mk.priority + if (c.match.detected[i]) 100f else 0f)
            }
            markerPlacer.place(lanes, laneH + laneGap, 3.dp.toPx(), plotLeft, plotRight)
            for ((i, mk) in c.markers.withIndex()) {
                val x = xOf(mk.line.energyKeV)
                if (x < plotLeft || x > plotRight) continue
                val col = colors.series(mk.line.series)
                val det = c.match.detected[i]
                val row = markerPlacer.row[i]
                val top = if (row >= 0) markerPlacer.placedTop(i, laneH + laneGap) else plotTop
                val lineTop = if (row >= 0) top + laneH else plotTop
                // Confirmed lines: solid; expected-but-not-found lines: faint dashes.
                drawLine(
                    col.copy(alpha = if (det) (if (hc) 1f else 0.8f) else (if (hc) 0.7f else 0.4f)),
                    Offset(x, lineTop), Offset(x, plotBottom),
                    if (hc) 1.5f * px1 else px1,
                    pathEffect = if (det) null else dash,
                )
                if (row >= 0) {
                    val lay = markerLayouts[i]
                    val w = lay.size.width + 2 * padX
                    val l = (x - w / 2).coerceIn(plotLeft, plotRight - w)
                    if (det) {
                        drawRoundRect(col, Offset(l, top), Size(w, laneH), CornerRadius(laneH / 2))
                        drawText(lay, color = colors.onSeries, topLeft = Offset(l + padX, top + (laneH - lay.size.height) / 2))
                    } else {
                        drawRoundRect(col.copy(alpha = if (hc) 0.9f else 0.55f), Offset(l, top), Size(w, laneH), CornerRadius(laneH / 2), style = Stroke(px1))
                        drawText(lay, topLeft = Offset(l + padX, top + (laneH - lay.size.height) / 2), alpha = if (hc) 1f else 0.85f)
                    }
                }
            }

            // ---- Peaks -------------------------------------------------------------------------------
            if (c.showPeaks && c.peaks.isNotEmpty()) {
                peakPlacer.reset()
                val tri = 5.dp.toPx()
                val pad = 3.dp.toPx()
                for ((i, p) in c.peaks.withIndex()) {
                    val x = xOf(p.energyKeV)
                    val lay = peakLayouts[i]
                    val idx = m.main.nearestIndex(p.energyKeV.toFloat())
                    val apex = if (idx >= 0) yOfT(if (c.log) m.main.logValues[idx].toDouble() else m.main.values[idx].toDouble()) else plotBottom
                    val w = lay.size.width + 2 * pad
                    val h = lay.size.height.toFloat()
                    val inside = x >= plotLeft && x <= plotRight && c.match.peakNeedsLabel[i]
                    val top = (apex - tri - 4.dp.toPx() - h).coerceAtLeast(plotTop)
                    peakPlacer.add(if (inside) (x - w / 2).coerceIn(plotLeft, plotRight - w) else -1e6f, top, w, h, p.significance.toFloat())
                }
                peakPlacer.place(2, -(labelH + 2.dp.toPx()), 2.dp.toPx(), plotLeft, plotRight)
                for ((i, p) in c.peaks.withIndex()) {
                    val x = xOf(p.energyKeV)
                    if (x < plotLeft || x > plotRight) continue
                    val idx = m.main.nearestIndex(p.energyKeV.toFloat())
                    val apex = if (idx >= 0) yOfT(if (c.log) m.main.logValues[idx].toDouble() else m.main.values[idx].toDouble()) else plotBottom
                    val col = p.bestMatch?.let { colors.series(it.series) } ?: colors.text
                    // Small downward triangle just above the apex.
                    val ty = max(apex - 3.dp.toPx(), plotTop + tri)
                    val triPath = fillPathScratch
                    triPath.rewind()
                    triPath.moveTo(x, ty)
                    triPath.lineTo(x - tri * 0.6f, ty - tri)
                    triPath.lineTo(x + tri * 0.6f, ty - tri)
                    triPath.close()
                    drawPath(triPath, col)
                    if (c.match.peakNeedsLabel[i] && peakPlacer.row[i] >= 0) {
                        val lay = peakLayouts[i]
                        val w = lay.size.width + 2 * pad
                        val l = (x - w / 2).coerceIn(plotLeft, plotRight - w)
                        val top = max(peakPlacer.placedTop(i, -(labelH + 2.dp.toPx())), plotTop)
                        drawRoundRect(colors.peakLabelBg, Offset(l, top), Size(w, lay.size.height.toFloat()), CornerRadius(4.dp.toPx()))
                        drawText(lay, topLeft = Offset(l + pad, top))
                    }
                }
            }
        }
        // ---- ROI labels: pills under the unit label, stacked when adjacent windows collide ----------
        if (c.showRois) {
            val pad = 4.dp.toPx()
            val rowStep = labelH + 4.dp.toPx()
            val top0 = plotTop + labelH + 10.dp.toPx()
            roiPlacer.reset()
            for ((i, r) in StandardRois.withIndex()) {
                val xc = (xOf(r.loKeV) + xOf(r.hiKeV)) / 2
                val w = roiLayouts[i].size.width + 2 * pad
                val inside = xc >= plotLeft && xc <= plotRight
                roiPlacer.add(if (inside) (xc - w / 2).coerceIn(plotLeft, plotRight - w) else -1e6f, top0, w, labelH, 3f - i)
            }
            roiPlacer.place(3, rowStep, 2.dp.toPx(), plotLeft, plotRight)
            for ((i, r) in StandardRois.withIndex()) {
                if (roiPlacer.row[i] < 0) continue
                val xc = (xOf(r.loKeV) + xOf(r.hiKeV)) / 2
                val lay = roiLayouts[i]
                val w = lay.size.width + 2 * pad
                val l = (xc - w / 2).coerceIn(plotLeft, plotRight - w)
                val t = roiPlacer.placedTop(i, rowStep)
                drawRoundRect(colors.peakLabelBg, Offset(l, t), Size(w, labelH), CornerRadius(labelH / 2))
                drawRoundRect(colors.series(r.series), Offset(l, t), Size(w, labelH), CornerRadius(labelH / 2), style = Stroke(px1))
                drawText(lay, topLeft = Offset(l + pad, t))
            }
        }
        // Y unit drawn over the plot, top-right (spectra fall with energy, so that corner is usually empty).
        run {
            val pad = 4.dp.toPx()
            val l = plotRight - pad - yUnitLay.size.width
            val t = plotTop + pad
            drawRoundRect(colors.peakLabelBg, Offset(l - 2.dp.toPx(), t), Size(yUnitLay.size.width + 4.dp.toPx(), yUnitLay.size.height.toFloat()), CornerRadius(4.dp.toPx()))
            drawText(yUnitLay, topLeft = Offset(l, t))
        }
        // Axis baseline.
        drawLine(colors.grid.copy(alpha = 1f), Offset(plotLeft, plotBottom), Offset(plotRight, plotBottom), px1)

        // ---- Crosshair ------------------------------------------------------------------------------
        val cur = state.cursorKeV
        if (cur != null && cur >= wMin && cur <= wMax) {
            drawCrosshair(cur, c, colors, measurer, tickStyle, plotLeft, plotRight, plotTop, plotBottom, ::xOf, ::yOfT)
        }
    }

    private val fillPathScratch = Path()

    private fun buildLine(
        line: PlotLine, log: Boolean, wMin: Float, wMax: Float,
        xOf: (Double) -> Float, yOfT: (Double) -> Float,
        path: Path, fill: Path?, baseY: Float,
    ) {
        path.rewind()
        fill?.rewind()
        if (line.size == 0) return
        val a = max(0, line.lowerIndex(wMin) - 1)
        val b = min(line.size - 1, line.lowerIndex(wMax))
        if (b < a) return
        val ys = if (log) line.logValues else line.values
        val x0 = xOf(line.energies[a].toDouble())
        val x1 = xOf(line.energies[b].toDouble())
        // Steps when zoomed in far enough that individual bins are visible (> 4 px per bin); else a polyline.
        val pxPerBin = if (b > a) (x1 - x0) / (b - a) else 0f
        val steps = pxPerBin > 4f
        var first = true
        for (i in a..b) {
            val x = xOf(line.energies[i].toDouble())
            val y = yOfT(ys[i].toDouble())
            if (steps) {
                val half = if (i < b) (xOf(line.energies[i + 1].toDouble()) - x) / 2 else if (i > a) (x - xOf(line.energies[i - 1].toDouble())) / 2 else 0f
                val halfL = if (i > a) (x - xOf(line.energies[i - 1].toDouble())) / 2 else half
                if (first) {
                    path.moveTo(x - halfL, y); fill?.moveTo(x - halfL, baseY); fill?.lineTo(x - halfL, y); first = false
                } else {
                    path.lineTo(x - halfL, y); fill?.lineTo(x - halfL, y)
                }
                path.lineTo(x + half, y); fill?.lineTo(x + half, y)
            } else if (first) {
                path.moveTo(x, y); fill?.moveTo(x, baseY); fill?.lineTo(x, y); first = false
            } else {
                path.lineTo(x, y); fill?.lineTo(x, y)
            }
        }
        if (fill != null) {
            val lastX = if (steps && b > a) x1 + (x1 - xOf(line.energies[b - 1].toDouble())) / 2 else x1
            fill.lineTo(lastX, baseY)
            fill.close()
        }
    }

    private fun DrawScope.drawCrosshair(
        cur: Double, c: PlotContent, colors: SpectrumColors, measurer: TextMeasurer, tickStyle: TextStyle,
        plotLeft: Float, plotRight: Float, plotTop: Float, plotBottom: Float,
        xOf: (Double) -> Float, yOfT: (Double) -> Float,
    ) {
        val m = c.model
        val x = xOf(cur)
        val px1 = 1.dp.toPx()
        drawLine(colors.crosshair, Offset(x, plotTop), Offset(x, plotBottom), if (colors.highContrast) 2 * px1 else 1.25f * px1)
        val idx = m.main.nearestIndex(cur.toFloat())
        if (idx < 0) return
        val y = yOfT(if (c.log) m.main.logValues[idx].toDouble() else m.main.values[idx].toDouble())
        drawCircle(colors.bubble, 5.dp.toPx(), Offset(x, y))
        drawCircle(colors.trace, 3.5.dp.toPx(), Offset(x, y))

        val ch = m.calibration.channel(cur)?.roundToInt()?.coerceIn(0, m.rawCounts.size - 1)
        val e = m.main.energies[idx].toDouble()
        val line1 = if (ch != null) "${PlotMath.energyLabel(e, if (abs(e) < 100) 0.5 else 1.0)} keV · ch $ch" else "${e.roundToInt()} keV"
        val line2 = if (ch != null) {
            val raw = m.rawCounts[ch]
            val sig = m.rawSigma[ch]
            val cnt = if (m.subtracted) "net ${PlotMath.compactNumber(raw.roundToInt().toDouble())} ± ${PlotMath.compactNumber(sig.roundToInt().toDouble())}" else "${String.format(java.util.Locale.ROOT, "%,d", raw.roundToInt())} counts"
            if (m.unit == YUnit.CPS_PER_KEV) "$cnt · ${PlotMath.compactNumber(m.main.values[idx].toDouble())} cps/keV" else cnt
        } else PlotMath.compactNumber(m.main.values[idx].toDouble())
        val near = nearestLine(cur, c.resolution)
        val bubbleStyle = tickStyle.copy(color = colors.bubbleText)
        val l1 = measurer.measure(line1, bubbleStyle.copy(fontWeight = FontWeight.SemiBold))
        val l2 = measurer.measure(line2, bubbleStyle)
        val l3 = near?.let {
            val nearCol = SpectrumColors.seriesColor(it.series, !colors.dark)
            measurer.measure("≈ ${markerLabel(it)} · ${it.series.label}", bubbleStyle.copy(color = nearCol, fontWeight = FontWeight.Medium))
        }
        val pad = 8.dp.toPx()
        val w = max(l1.size.width, max(l2.size.width, l3?.size?.width ?: 0)) + 2 * pad
        val h = l1.size.height + l2.size.height + (l3?.size?.height ?: 0) + 2 * pad - 2.dp.toPx()
        val gap = 8.dp.toPx()
        var bx = x + gap
        if (bx + w > plotRight) bx = x - gap - w
        bx = bx.coerceIn(plotLeft, max(plotLeft, plotRight - w))
        val by = plotTop + 2.dp.toPx()
        drawRoundRect(colors.bubble, Offset(bx, by), Size(w, h), CornerRadius(12.dp.toPx()))
        var ty = by + pad - 1.dp.toPx()
        drawText(l1, topLeft = Offset(bx + pad, ty)); ty += l1.size.height
        drawText(l2, topLeft = Offset(bx + pad, ty)); ty += l2.size.height
        if (l3 != null) drawText(l3, topLeft = Offset(bx + pad, ty))
    }
}
