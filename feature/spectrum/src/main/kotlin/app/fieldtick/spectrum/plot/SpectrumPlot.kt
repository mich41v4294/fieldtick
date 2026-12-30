package app.fieldtick.spectrum.plot

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.res.stringResource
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
import app.fieldtick.designsystem.ftNumeric
import app.fieldtick.signal.spectrum.EnergyResolution
import app.fieldtick.signal.spectrum.GammaLine
import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.IsotopeHint
import app.fieldtick.signal.spectrum.IsotopeLibrary
import app.fieldtick.signal.spectrum.Peak
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.signal.spectrum.StandardWindows
import app.fieldtick.spectrum.R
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

/** Localised words drawn inside the plot (axis units, crosshair bubble); English defaults for tests. */
internal class PlotStrings(
    val axisCounts: String = "counts / ch",
    val axisNetCounts: String = "net counts / ch",
    val axisCps: String = "cps / keV",
    val axisNetCps: String = "net cps / keV",
    /** %1$s energy, %2$s channel. */
    val energyChannel: String = "%1\$s keV · ch %2\$s",
    /** %1$s count. */
    val counts: String = "%1\$s counts",
    /** %1$s net count, %2$s its 1σ. */
    val net: String = "net %1\$s ± %2\$s",
    val seriesU238: String = "U-238 series",
    val seriesTh232: String = "Th-232 series",
    /** x-axis unit of an uncalibrated spectrum (channel numbers). */
    val channelUnit: String = "ch",
    /** %1$s channel, for the readout of an uncalibrated spectrum. */
    val channelCross: String = "ch %1\$s",
    /** Locale of the digits on the axes and in the cursor bubble: the numbers are built with ROOT, then localised by [app.fieldtick.spectrum.Fmt.decimal]. */
    val locale: java.util.Locale = java.util.Locale.ROOT,
) {
    fun series(s: Series): String = when (s) {
        Series.U238 -> seriesU238
        Series.TH232 -> seriesTh232
        else -> s.label
    }

    fun format(template: String, vararg args: Any): String = String.format(java.util.Locale.ROOT, template, *args)

    /** Decimal point of the UI language ("0.5" becomes "0,5" in Czech and Slovak). */
    fun decimal(text: String): String = app.fieldtick.spectrum.Fmt.decimal(text, locale)
}

@Composable
private fun rememberPlotStrings(): PlotStrings {
    val axisCounts = stringResource(R.string.sp_axis_counts)
    val axisNetCounts = stringResource(R.string.sp_axis_net_counts)
    val axisCps = stringResource(R.string.sp_axis_cps)
    val axisNetCps = stringResource(R.string.sp_axis_net_cps)
    val energyChannel = stringResource(R.string.sp_cross_energy_channel)
    val counts = stringResource(R.string.sp_cross_counts)
    val net = stringResource(R.string.sp_cross_net)
    val u = stringResource(R.string.sp_series_u238)
    val th = stringResource(R.string.sp_series_th232)
    val channelUnit = stringResource(R.string.sp_axis_channel_unit)
    val channelCross = stringResource(R.string.sp_cross_channel)
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0] ?: java.util.Locale.ROOT
    return remember(axisCounts, axisNetCounts, axisCps, axisNetCps, energyChannel, counts, net, u, th, channelUnit, channelCross, locale) {
        PlotStrings(axisCounts, axisNetCounts, axisCps, axisNetCps, energyChannel, counts, net, u, th, channelUnit, channelCross, locale)
    }
}

internal fun peakLabel(p: Peak, line: GammaLine?): String = line?.let { markerLabel(it) } ?: "${p.energyKeV.roundToInt()} keV"

/**
 * Series the isotope hint supports: components fitted with ≥ 3σ (plus U-235 with U-238, and Am-241, which
 * the hint does not model). Null when there is no hint (then peaks are labelled by plain library match);
 * empty (except Am-241) when the hint says there is not enough data.
 */
internal fun supportedSeries(hint: IsotopeHint?): Set<Series>? {
    if (hint == null) return null
    val out = HashSet<Series>()
    out += Series.AM241
    if (hint.confidence == HintConfidence.INSUFFICIENT) return out
    for (c in hint.components) if (c.amplitude > 0 && c.significance >= 3.0) out += c.series
    if (Series.U238 in out) out += Series.U235
    return out
}

/**
 * Which library line a peak is attributed to. Peaks often match several lines (CsI resolution: 911/934,
 * 583/609, 338/352); the first match whose series the fitted hint supports wins, so a uranium ore's
 * Bi-214 934 peak isn't shown as thorium's Ac-228 911. No supported match → no attribution.
 */
internal fun resolvePeakLine(p: Peak, supported: Set<Series>?): GammaLine? =
    if (supported == null) p.bestMatch else p.matches.firstOrNull { it.series in supported }

/**
 * Which markers are confirmed by a found peak, and which peaks still need their own label.
 * A peak attributed to a shown marker line "lights up" that marker instead of getting a duplicate label;
 * other peaks (unattributed, or attributed to a line that isn't shown) keep their own label.
 */
internal class MarkerMatch(val detected: BooleanArray, val peakNeedsLabel: BooleanArray, val peakLine: Array<GammaLine?>)

internal fun matchMarkers(markers: List<MarkerLine>, peaks: List<Peak>, supported: Set<Series>? = null, lightMarkers: Boolean = true): MarkerMatch {
    val detected = BooleanArray(markers.size)
    val needs = BooleanArray(peaks.size) { true }
    val lines = arrayOfNulls<GammaLine>(peaks.size)
    for ((pi, p) in peaks.withIndex()) {
        val best = resolvePeakLine(p, supported) ?: continue
        lines[pi] = best
        val mi = if (lightMarkers) markers.indexOfFirst { it.line == best } else -1
        if (mi >= 0) {
            detected[mi] = true
            needs[pi] = false
        }
    }
    return MarkerMatch(detected, needs, lines)
}

/**
 * Most plausible library line within 1.5 FWHM of [keV] (closeness at the detector resolution × line
 * intensity, see [IsotopeLibrary.match]), or null.
 */
internal fun nearestLine(keV: Double, resolution: EnergyResolution): GammaLine? =
    IsotopeLibrary.match(keV, 1.5 * resolution.fwhmKeV(keV), sigmaKeV = resolution.sigmaKeV(keV)).firstOrNull()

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
    /** The isotope hint, used to attribute ambiguous peaks (see [resolvePeakLine]). */
    val hint: IsotopeHint? = null,
) {
    /** Markers light up only when peaks are shown, so hiding peaks hides every peak-derived cue. */
    val match: MarkerMatch = matchMarkers(markers, peaks, supportedSeries(hint), lightMarkers = showPeaks)
}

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
    description: String = stringResource(R.string.sp_plot_cd_default),
    onNuclideTap: ((String) -> Unit)? = null,
) {
    val strings = rememberPlotStrings()
    val currentContent by rememberUpdatedState(content)
    val currentTap by rememberUpdatedState(onNuclideTap)
    val measurer = rememberTextMeasurer(cacheSize = 96)
    val typo = MaterialTheme.typography
    val tickStyle = remember(typo, colors) {
        typo.labelSmall.ftNumeric().copy(color = colors.axisText, fontWeight = if (colors.highContrast) FontWeight.SemiBold else FontWeight.Normal)
    }
    val painter = remember { PlotPainter() }
    LaunchedEffect(content.model.domainMinKeV, content.model.domainMaxKeV) {
        state.updateDomain(content.model.domainMinKeV, content.model.domainMaxKeV)
    }
    // Pre-measured static labels (markers, peaks, ROIs): measured once per content change, not per frame.
    val markerLayouts = remember(content.markers, tickStyle, colors, strings) {
        content.markers.map { m ->
            measurer.measure(strings.decimal(m.label), tickStyle.copy(color = colors.series(m.line.series), fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Clip)
        }
    }
    val peakLayouts = remember(content, tickStyle, colors, strings) {
        content.peaks.mapIndexed { i, p ->
            val line = content.match.peakLine[i]
            val c = line?.let { colors.series(it.series) } ?: colors.text
            measurer.measure(strings.decimal(peakLabel(p, line)), tickStyle.copy(color = c, fontWeight = FontWeight.SemiBold), maxLines = 1)
        }
    }
    val roiLayouts = remember(content.rois, tickStyle, colors, content.model.liveTimeS) {
        StandardRois.map { r ->
            val res = when (r.series) {
                Series.K40 -> content.rois?.potassium
                Series.U238 -> content.rois?.uranium
                else -> content.rois?.thorium
            }
            // Below 2σ the net rate is noise (and may be negative): say "≈ 0" rather than "-0.19 cps".
            val txt = when {
                res == null || !res.available -> r.name
                res.significance < 2.0 -> "${r.name} ≈ 0"
                else -> "${r.name} ${PlotMath.compactNumber(res.netCps(content.model.liveTimeS))} cps"
            }
            measurer.measure(txt, tickStyle.copy(color = colors.series(r.series), fontWeight = FontWeight.SemiBold), maxLines = 1)
        }
    }
    Canvas(
        modifier
            .semantics { contentDescription = description }
            .pointerInput(state) {
                detectTapGestures(
                    onTap = { pos ->
                        painter.keVAt(pos.x)?.let { state.cursorKeV = it }
                        // A tap on an identified peak or an isotope marker opens its info sheet.
                        val open = currentTap
                        val tol = painter.keVPerPixel() * NUCLIDE_TAP_RADIUS.toPx()
                        if (open != null) painter.keVAt(pos.x)?.let { keV -> nuclideNear(currentContent, keV, tol)?.let(open) }
                    },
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
            draw(content, state, colors, measurer, tickStyle, markerLayouts, peakLayouts, roiLayouts, this@Canvas, strings)
        }
    }
}

/** Touch radius around a peak or marker line that counts as a tap on it. */
private val NUCLIDE_TAP_RADIUS = 18.dp

/**
 * The nuclide of the identified peak or isotope marker closest to [keV] within [tolKeV] (peaks win ties: they are
 * what the measurement found, markers only what the library expects), or null. Peaks without an attributed line
 * (unknown energies) and hidden peaks never match.
 */
internal fun nuclideNear(content: PlotContent, keV: Double, tolKeV: Double): String? {
    if (!(tolKeV > 0)) return null
    var best: String? = null
    var bestDist = Double.MAX_VALUE
    fun consider(energyKeV: Double, nuclide: String) {
        val d = abs(energyKeV - keV)
        if (d <= tolKeV && d < bestDist) { best = nuclide; bestDist = d }
    }
    if (content.showPeaks) {
        for ((i, p) in content.peaks.withIndex()) content.match.peakLine[i]?.let { consider(p.energyKeV, it.nuclide) }
    }
    for (mk in content.markers) consider(mk.line.energyKeV, mk.line.nuclide)
    return best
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

    // Per-style text metrics (measured once per style, not per frame).
    private var metricsStyle: TextStyle? = null
    private var labelH = 0f
    private var digitsW = 0f
    private var unitLay: TextLayoutResult? = null

    // Tick caches: recomputed only when the axis range changes (zoom/pan), reused while scrubbing.
    private val yTickCache = TickCache()
    private val xTickCache = TickCache()

    // Fill gradient and strokes, rebuilt only when geometry/colours change.
    private var fillBrush: Brush? = null
    private var fillKey = 0L
    private var strokeKey = 0f
    private var strokeMain = Stroke(1f)
    private var strokeOverlay = Stroke(1f)
    private var strokeBg = Stroke(1f)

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
        strings: PlotStrings = PlotStrings(),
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
        if (metricsStyle !== tickStyle) {
            labelH = measurer.measure("0", tickStyle).size.height.toFloat()
            digitsW = measurer.measure("0000", tickStyle).size.width.toFloat()
            unitLay = measurer.measure("keV", tickStyle)
            metricsStyle = tickStyle
            yTickCache.invalidate(); xTickCache.invalidate()
        }
        val labelH = labelH
        val laneGap = 2.dp.toPx()
        val laneH = labelH + 4.dp.toPx()
        val lanes = if (c.markers.isEmpty()) 0 else 3
        val lanesTop = 2.dp.toPx()
        val plotTop = lanesTop + lanes * (laneH + laneGap) + if (lanes == 0) 6.dp.toPx() else 2.dp.toPx()
        val xLabelGap = 4.dp.toPx()
        val plotBottom = size.height - labelH - xLabelGap - 2.dp.toPx()
        // y ticks first: the gutter width depends on their labels.
        val yTicks = yTickCache.get(yLo, yHi, if (c.log) 1 else 0, if (c.log) max(2, ((plotBottom - plotTop) / (labelH * 2.6f)).toInt()) else max(2, ((plotBottom - plotTop) / (labelH * 3.2f)).toInt())) { lo, hi, mode, n ->
            val ticks = if (mode == 1) PlotMath.logTicks(10.0.pow(lo), 10.0.pow(hi), maxMajor = n) else PlotMath.linearTicks(lo, hi, targetMajor = n)
            ticks to ticks.map { if (it.major) measurer.measure(strings.decimal(PlotMath.compactNumber(it.value)), tickStyle) else null }
        }
        var gutter = 0f
        for (lay in yTicks.second) if (lay != null) gutter = max(gutter, lay.size.width.toFloat())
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
        for ((ti, t) in yTicks.first.withIndex()) {
            val tv = if (c.log) log10(t.value) else t.value
            val y = yOfT(tv)
            if (y < plotTop - 0.5f || y > plotBottom + 0.5f) continue
            if (t.major) {
                drawLine(colors.grid, Offset(plotLeft, y), Offset(plotRight, y), gridStroke)
                val lay = yTicks.second[ti]!!
                drawText(lay, topLeft = Offset(plotLeft - 4.dp.toPx() - lay.size.width, (y - lay.size.height / 2f).coerceIn(plotTop - lay.size.height / 2f, plotBottom - lay.size.height / 2f)))
            } else {
                drawLine(colors.grid, Offset(plotLeft, y), Offset(plotLeft + 4.dp.toPx(), y), gridStroke)
            }
        }
        val xTicks = xTickCache.get(wMin, wMax, 0, max(2, ((plotRight - plotLeft) / (digitsW * 1.7f)).toInt())) { lo, hi, _, n ->
            val ticks = PlotMath.linearTicks(lo, hi, targetMajor = n)
            val step = if (ticks.size >= 2) (ticks[1].value - ticks[0].value) * 2 else 100.0
            ticks to ticks.map { if (it.major) measurer.measure(strings.decimal(PlotMath.energyLabel(it.value, step)), tickStyle) else null }
        }
        var lastLabelRight = -Float.MAX_VALUE
        // keV, or channel numbers when the spectrum has no energy scale.
        val unitLay = if (m.uncalibrated) measurer.measure(strings.channelUnit, tickStyle) else unitLay!!
        for ((ti, t) in xTicks.first.withIndex()) {
            val x = xOf(t.value)
            if (x < plotLeft - 0.5f || x > plotRight + 0.5f) continue
            if (t.major) {
                drawLine(colors.grid, Offset(x, plotTop), Offset(x, plotBottom), gridStroke)
                val lay = xTicks.second[ti]!!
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
        val yUnitLay = measurer.measure(if (m.unit == YUnit.COUNTS) (if (m.subtracted) strings.axisNetCounts else strings.axisCounts) else (if (m.subtracted) strings.axisNetCps else strings.axisCps), tickStyle)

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
            // ±½ FWHM band: where the line's peak would sit. Faint for expected lines, stronger when confirmed.
            for ((mi, mk) in c.markers.withIndex()) {
                val e = mk.line.energyKeV
                if (e < wMin - mk.fwhmKeV || e > wMax + mk.fwhmKeV) continue
                val x0 = xOf(e - mk.fwhmKeV / 2)
                val x1 = xOf(e + mk.fwhmKeV / 2)
                val band = colors.seriesBand(mk.line.series)
                drawRect(if (c.match.detected[mi]) band else band.copy(alpha = band.alpha * 0.4f), Offset(x0, plotTop), Size(max(x1 - x0, px1), plotBottom - plotTop))
            }

            // ---- Overlays & main trace ------------------------------------------------------------
            val sk = density.density * (if (hc) -1 else 1)
            if (sk != strokeKey) {
                strokeKey = sk
                strokeMain = Stroke(if (hc) 2.5.dp.toPx() else 1.6.dp.toPx(), join = StrokeJoin.Round, cap = StrokeCap.Round)
                strokeOverlay = Stroke(if (hc) 2.dp.toPx() else 1.25.dp.toPx(), join = StrokeJoin.Round, cap = StrokeCap.Round)
                strokeBg = strokeOverlay
            }
            val fk = (plotTop.toBits().toLong() shl 32) xor plotBottom.toBits().toLong() xor (colors.traceFillTop.value.toLong() * 31)
            if (fillBrush == null || fk != fillKey) {
                fillKey = fk
                fillBrush = Brush.verticalGradient(listOf(colors.traceFillTop, colors.traceFillBottom), startY = plotTop, endY = plotBottom)
            }
            val ax = PlotAxes(wMin, wMax, plotLeft, plotRight, yLo, yHi, plotBottom, plotTop)
            if (c.showCompare && m.compare != null) {
                buildLine(m.compare, c.log, ax, cmpPath, null, plotBottom)
                drawPath(cmpPath, colors.compare, style = strokeOverlay)
            }
            buildLine(m.main, c.log, ax, mainPath, fillPath, if (c.log) plotBottom else yOfT(0.0).coerceIn(plotTop, plotBottom))
            drawPath(fillPath, fillBrush!!)
            if (c.showBackground && m.background != null) {
                buildLine(m.background, c.log, ax, bgPath, null, plotBottom)
                drawPath(bgPath, colors.background, style = strokeBg)
            }
            drawPath(mainPath, colors.trace, style = strokeMain)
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
                peakPlacer.place(2, -(labelH + 2.dp.toPx()), 2.dp.toPx(), plotLeft, plotRight, minTop = plotTop)
                for ((i, p) in c.peaks.withIndex()) {
                    val x = xOf(p.energyKeV)
                    if (x < plotLeft || x > plotRight) continue
                    val idx = m.main.nearestIndex(p.energyKeV.toFloat())
                    val apex = if (idx >= 0) yOfT(if (c.log) m.main.logValues[idx].toDouble() else m.main.values[idx].toDouble()) else plotBottom
                    val col = c.match.peakLine[i]?.let { colors.series(it.series) } ?: colors.text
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
            drawCrosshair(cur, c, colors, measurer, tickStyle, strings, plotLeft, plotRight, plotTop, plotBottom, ::xOf, ::yOfT)
        }
    }

    private val fillPathScratch = Path()

    /**
     * Projects the visible bins of [line] into [path] (and the closed area into [fill]). Primitive-only
     * arithmetic: no lambdas or boxing, so zooming doesn't allocate per bin.
     */
    private fun buildLine(line: PlotLine, log: Boolean, ax: PlotAxes, path: Path, fill: Path?, baseY: Float) {
        path.rewind()
        fill?.rewind()
        if (line.size == 0) return
        val a = max(0, line.lowerIndex(ax.wMin.toFloat()) - 1)
        val b = min(line.size - 1, line.lowerIndex(ax.wMax.toFloat()))
        if (b < a) return
        val ys = if (log) line.logValues else line.values
        val e = line.energies
        val sx = ((ax.right - ax.left) / (ax.wMax - ax.wMin)).toFloat()
        val ox = ax.left - (ax.wMin * sx).toFloat()
        val sy = ((ax.top - ax.bottom) / (ax.yHi - ax.yLo)).toFloat()
        val oy = ax.bottom - (ax.yLo * sy).toFloat()
        val x0 = ox + e[a] * sx
        val x1 = ox + e[b] * sx
        // Steps when zoomed in far enough that individual bins are visible (> 4 px per bin); else a polyline.
        val steps = b > a && (x1 - x0) / (b - a) > 4f
        for (i in a..b) {
            val x = ox + e[i] * sx
            val y = oy + ys[i] * sy
            if (steps) {
                val halfR = if (i < b) (e[i + 1] - e[i]) * sx / 2 else (e[i] - e[i - 1]) * sx / 2
                val halfL = if (i > a) (e[i] - e[i - 1]) * sx / 2 else halfR
                if (i == a) {
                    path.moveTo(x - halfL, y)
                    fill?.moveTo(x - halfL, baseY); fill?.lineTo(x - halfL, y)
                } else {
                    path.lineTo(x - halfL, y); fill?.lineTo(x - halfL, y)
                }
                path.lineTo(x + halfR, y); fill?.lineTo(x + halfR, y)
            } else if (i == a) {
                path.moveTo(x, y)
                fill?.moveTo(x, baseY); fill?.lineTo(x, y)
            } else {
                path.lineTo(x, y); fill?.lineTo(x, y)
            }
        }
        if (fill != null) {
            val lastX = if (steps) x1 + (e[b] - e[b - 1]) * sx / 2 else x1
            fill.lineTo(lastX, baseY)
            fill.close()
        }
    }

    private fun DrawScope.drawCrosshair(
        cur: Double, c: PlotContent, colors: SpectrumColors, measurer: TextMeasurer, tickStyle: TextStyle, strings: PlotStrings,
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
        // The energy is the cursor's own, formatted exactly like the readout line under the plot (PlotMath.cursorEnergy).
        val line1 = if (m.uncalibrated) strings.format(strings.channelCross, (ch ?: e.roundToInt()).toString())
        else strings.decimal(if (ch != null) strings.format(strings.energyChannel, PlotMath.cursorEnergy(cur), ch.toString()) else "${PlotMath.cursorEnergy(cur)} keV")
        val line2 = if (ch != null) {
            val raw = m.rawCounts[ch]
            val sig = m.rawSigma[ch]
            val cnt = if (m.subtracted) strings.format(strings.net, PlotMath.compactNumber(raw.roundToInt().toDouble()), PlotMath.compactNumber(sig.roundToInt().toDouble()))
                else strings.format(strings.counts, app.fieldtick.spectrum.Fmt.groupThousands(raw.roundToInt().toString()))
            if (m.unit == YUnit.CPS_PER_KEV) "$cnt · ${PlotMath.compactNumber(m.main.values[idx].toDouble())} cps/keV" else cnt
        } else PlotMath.compactNumber(m.main.values[idx].toDouble())
        val near = if (m.uncalibrated) null else nearestLine(cur, c.resolution) // library lines are keV: meaningless on a channel axis
        val bubbleStyle = tickStyle.copy(color = colors.bubbleText)
        val l1 = measurer.measure(line1, bubbleStyle.copy(fontWeight = FontWeight.SemiBold))
        val l2 = measurer.measure(strings.decimal(line2), bubbleStyle)
        val l3 = near?.let {
            val nearCol = SpectrumColors.seriesColor(it.series, !colors.dark)
            measurer.measure(strings.decimal("≈ ${markerLabel(it)} · ${strings.series(it.series)}"), bubbleStyle.copy(color = nearCol, fontWeight = FontWeight.Medium))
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

/** Data → pixel mapping of one frame (x: energy window → [left, right]; y: transformed value → [bottom, top]). */
internal class PlotAxes(
    val wMin: Double, val wMax: Double, val left: Float, val right: Float,
    val yLo: Double, val yHi: Double, val bottom: Float, val top: Float,
)

/** Memoises ticks and their label layouts for one axis until its range or density changes. */
internal class TickCache {
    private var lo = Double.NaN
    private var hi = Double.NaN
    private var mode = -1
    private var n = -1
    private var value: Pair<List<Tick>, List<TextLayoutResult?>>? = null

    fun invalidate() { value = null }

    inline fun get(
        lo: Double, hi: Double, mode: Int, n: Int,
        compute: (Double, Double, Int, Int) -> Pair<List<Tick>, List<TextLayoutResult?>>,
    ): Pair<List<Tick>, List<TextLayoutResult?>> {
        val v = value
        if (v != null && lo == this.lo && hi == this.hi && mode == this.mode && n == this.n) return v
        val r = compute(lo, hi, mode, n)
        set(lo, hi, mode, n, r)
        return r
    }

    @PublishedApi internal fun set(lo: Double, hi: Double, mode: Int, n: Int, r: Pair<List<Tick>, List<TextLayoutResult?>>) {
        this.lo = lo; this.hi = hi; this.mode = mode; this.n = n; value = r
    }
}
