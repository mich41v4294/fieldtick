package app.fieldtick.sessions.spectra

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import app.fieldtick.designsystem.FtCard
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtChartStroke
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.connectedToggleButtonShapes
import app.fieldtick.designsystem.rememberFtChartStyle
import app.fieldtick.designsystem.FtLoadingIndicator
import app.fieldtick.model.chart.Series
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.playback.SessionPlayback
import app.fieldtick.designsystem.FtSectionHeader
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import app.fieldtick.signal.spectrum.Spectrogram
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The spectrum along the walk, as a waterfall under the dose chart: time to the right (the same axis as the chart and the
 * scrubber), energy upwards, brightness the count rate on a log scale. Tap or drag moves the playback cursor (and the map's
 * marker); the spectrum of the cursor's slice is drawn below. "Pick a stretch" (or Start here / End here at the cursor) marks a
 * range whose summed spectrum opens in [StretchSheet]. The same card switches the map's track colour between dose rate and U / Th / K.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun SpectrogramBlock(
    spectra: SessionSpectraUi,
    playback: SessionPlayback,
    fromMs: Long,
    toMs: Long,
    hasTrack: Boolean,
    colour: TrackColour,
    onColour: (TrackColour) -> Unit,
    onOpenInSpectrum: (fromMs: Long, toMs: Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (spectra.isEmpty) return
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val grid by produceState<Spectrogram?>(null, spectra) {
        value = withContext(Dispatchers.Default) { Spectrogram.build(spectra.slices, bins = BINS) }
    }
    var picking by rememberSaveable { mutableStateOf(false) }
    var stretchFrom by rememberSaveable { mutableStateOf<Long?>(null) }
    var stretchTo by rememberSaveable { mutableStateOf<Long?>(null) }
    var sheet by rememberSaveable { mutableStateOf(false) }
    val stretch = if (stretchFrom != null && stretchTo != null) minOf(stretchFrom!!, stretchTo!!)..maxOf(stretchFrom!!, stretchTo!!) else null
    val cursor = playback.cursorMs

    Column(modifier) {
        FtSectionHeader(stringResource(R.string.swalk_title), padding = PaddingValues(start = 0.dp, end = 0.dp, top = FtSpacing.xl - FtSpacing.xs, bottom = FtSpacing.s))
        FtCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(start = 8.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.swalk_summary, spectra.slices.size, spectra.typicalSliceS),
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp),
                )
                val g = grid
                if (g != null) {
                    SpectrogramCanvas(
                        grid = g, fromMs = fromMs, toMs = toMs, cursorMs = cursor, stretch = stretch, picking = picking,
                        onSeek = { playback.seek(it) },
                        onScrubbing = { playback.scrubbing = it },
                        onPick = { a, b -> stretchFrom = a; stretchTo = b },
                        description = stringResource(R.string.swalk_a11y, g.rows.size, spectra.typicalSliceS, g.maxKeV.toInt()),
                    )
                    RampLegend(Modifier.padding(start = 48.dp))
                    Text(
                        stringResource(if (picking) R.string.swalk_pick_hint else R.string.swalk_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                    CursorSpectrum(g, cursor, locale, zone, Modifier.padding(start = 8.dp))
                } else {
                    Box(Modifier.fillMaxWidth().height(CANVAS_HEIGHT).testTag(LOADING_TAG), contentAlignment = Alignment.Center) {
                        FtLoadingIndicator()
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(start = 8.dp),
                ) {
                    ToggleButton(
                        checked = picking, onCheckedChange = { picking = it },
                        modifier = Modifier.heightIn(min = 40.dp),
                    ) { Text(stringResource(R.string.swalk_pick), style = MaterialTheme.typography.labelLarge) }
                    if (cursor != null) {
                        FtTonalButton(onClick = { stretchFrom = cursor; if (stretchTo == null || stretchTo!! < cursor) stretchTo = toMs.coerceAtLeast(cursor) }) {
                            Text(stringResource(R.string.swalk_start_here))
                        }
                        FtTonalButton(onClick = { stretchTo = cursor; if (stretchFrom == null || stretchFrom!! > cursor) stretchFrom = fromMs.coerceAtMost(cursor) }) {
                            Text(stringResource(R.string.swalk_end_here))
                        }
                    }
                    val range = stretch
                    if (range != null) {
                        FtTonalButton(onClick = { sheet = true }) { Text(stringResource(R.string.swalk_open_stretch)) }
                        FtTonalButton(onClick = { stretchFrom = null; stretchTo = null; picking = false }) { Text(stringResource(R.string.swalk_clear)) }
                    } else {
                        FtTonalButton(onClick = { stretchFrom = fromMs; stretchTo = toMs; sheet = true }) { Text(stringResource(R.string.swalk_whole)) }
                    }
                }
                if (hasTrack) {
                    ColourToggle(colour, onColour, Modifier.padding(start = 8.dp, top = 4.dp))
                }
            }
        }
    }
    val range = stretch
    if (sheet && range != null) {
        StretchSheet(spectra, range.first, range.last, onOpenInSpectrum = { a, b -> sheet = false; onOpenInSpectrum(a, b) }, onDismiss = { sheet = false })
    }
}

/** The map's track colouring: dose rate (always) or the U / Th / K mix of the walk's spectra, with its colour key. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ColourToggle(colour: TrackColour, onColour: (TrackColour) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.swalk_colour_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            ToggleButton(
                checked = colour == TrackColour.DOSE, onCheckedChange = { onColour(TrackColour.DOSE) },
                shapes = connectedToggleButtonShapes(0, 2, if (colour == TrackColour.DOSE) 0 else 1), modifier = Modifier.heightIn(min = 40.dp),
            ) { Text(stringResource(R.string.swalk_colour_dose), style = MaterialTheme.typography.labelLarge) }
            ToggleButton(
                checked = colour == TrackColour.CHAIN, onCheckedChange = { onColour(TrackColour.CHAIN) },
                shapes = connectedToggleButtonShapes(1, 2, if (colour == TrackColour.DOSE) 0 else 1), modifier = Modifier.heightIn(min = 40.dp),
            ) { Text(stringResource(R.string.swalk_colour_chain), style = MaterialTheme.typography.labelLarge) }
        }
        if (colour == TrackColour.CHAIN) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Key(ChainColours.K, stringResource(R.string.swalk_chain_k))
                Key(ChainColours.U, stringResource(R.string.swalk_chain_u))
                Key(ChainColours.TH, stringResource(R.string.swalk_chain_th))
                Key(ChainColours.UNKNOWN, stringResource(R.string.swalk_colour_grey))
            }
            Text(stringResource(R.string.swalk_colour_hint), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Key(argb: Int, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 18.dp, height = 6.dp).clip(CircleShape).background(Color(argb)))
        Spacer(Modifier.size(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RampLegend(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.swalk_low), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(6.dp))
        Box(
            Modifier.width(96.dp).height(8.dp).clip(CircleShape)
                .background(Brush.horizontalGradient(List(RAMP_STEPS) { Color(Ramp.argb(it / (RAMP_STEPS - 1f))) })),
        )
        Spacer(Modifier.size(6.dp))
        Text(stringResource(R.string.swalk_high), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The spectrum of the slice under the cursor, with its time, length and counts. */
@Composable
private fun CursorSpectrum(g: Spectrogram, cursorMs: Long?, locale: java.util.Locale, zone: java.time.ZoneId, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.swalk_moment_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val row = if (cursorMs == null) -1 else g.rowAt(cursorMs)
        if (row < 0) {
            Text(stringResource(R.string.swalk_no_moment), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return
        }
        val s = g.rows[row]
        Text(
            stringResource(
                R.string.swalk_moment,
                SessionFormat.time(s.midMs, locale, zone), Math.round(s.liveTimeS).toInt(),
                java.text.NumberFormat.getIntegerInstance(locale).format(s.totalCounts),
            ),
            style = MaterialTheme.typography.bodyMedium.tabular(),
        )
        SpectrumMiniPlot(DoubleArray(s.channels) { s.counts[it].toDouble() }, s.calibration, Modifier.fillMaxWidth().height(110.dp))
    }
}

@Composable
private fun SpectrogramCanvas(
    grid: Spectrogram,
    fromMs: Long,
    toMs: Long,
    cursorMs: Long?,
    stretch: LongRange?,
    picking: Boolean,
    onSeek: (Long) -> Unit,
    onScrubbing: (Boolean) -> Unit,
    onPick: (Long, Long) -> Unit,
    description: String,
) {
    val span = max(toMs - fromMs, 1L)
    val bitmap = remember(grid, fromMs, toMs) { renderBitmap(grid, fromMs, toMs) }
    val measurer = rememberTextMeasurer()
    val chart = rememberFtChartStyle()
    val axis = chart.axisText
    val bg = MaterialTheme.colorScheme.surfaceContainerHighest
    val cursorColor = MaterialTheme.colorScheme.primary
    val edge = MaterialTheme.colorScheme.tertiary
    val shade = chart.band(edge)
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val labelFrom = remember(fromMs, locale, zone) { SessionFormat.time(fromMs, locale, zone) }
    val labelTo = remember(toMs, locale, zone) { SessionFormat.time(toMs, locale, zone) }
    var width by remember { mutableStateOf(1f) }
    val plotLeft = with(androidx.compose.ui.platform.LocalDensity.current) { LEFT_AXIS.toPx() }
    val plotRight = with(androidx.compose.ui.platform.LocalDensity.current) { RIGHT_MARGIN.toPx() }
    fun timeAt(x: Float): Long = (fromMs + ((x - plotLeft) / max(width - plotLeft - plotRight, 1f)).coerceIn(0f, 1f) * span).toLong()
    var dragStart by remember { mutableStateOf<Long?>(null) }

    Canvas(
        Modifier.fillMaxWidth().height(CANVAS_HEIGHT)
            .semantics { contentDescription = description }
            .pointerInput(picking, fromMs, toMs) {
                if (picking) {
                    detectDragGestures(
                        onDragStart = { dragStart = timeAt(it.x); onScrubbing(true) },
                        onDragEnd = { dragStart = null; onScrubbing(false) },
                        onDragCancel = { dragStart = null; onScrubbing(false) },
                    ) { change, _ ->
                        change.consume()
                        val a = dragStart ?: return@detectDragGestures
                        onPick(minOf(a, timeAt(change.position.x)), maxOf(a, timeAt(change.position.x)))
                    }
                } else {
                    detectDragGestures(
                        onDragStart = { onScrubbing(true); onSeek(timeAt(it.x)) },
                        onDragEnd = { onScrubbing(false) },
                        onDragCancel = { onScrubbing(false) },
                    ) { change, _ -> change.consume(); onSeek(timeAt(change.position.x)) }
                }
            }
            .pointerInput(fromMs, toMs) { detectTapGestures { onSeek(timeAt(it.x)) } },
    ) {
        width = size.width
        val top = 4.dp.toPx()
        val bottom = 18.dp.toPx()
        val plotW = size.width - plotLeft - plotRight
        val plotH = size.height - top - bottom
        drawRect(bg, Offset(plotLeft, top), Size(plotW, plotH))
        drawImage(
            bitmap.asImageBitmap(), srcOffset = IntOffset.Zero, srcSize = IntSize(bitmap.width, bitmap.height),
            dstOffset = IntOffset(plotLeft.toInt(), top.toInt()), dstSize = IntSize(plotW.toInt(), plotH.toInt()), filterQuality = FilterQuality.None,
        )
        // Energy ticks.
        val step = if (grid.maxKeV > 1800) 500 else 250
        var e = 0
        while (e <= grid.maxKeV) {
            val y = top + plotH * (1f - (e / grid.maxKeV).toFloat())
            label(measurer, axis, e.toString(), Offset(plotLeft - 4.dp.toPx(), y), alignRight = true, centerY = true)
            drawLine(Color.White.copy(alpha = 0.12f), Offset(plotLeft, y), Offset(plotLeft + plotW, y), FtChartStroke.hairline.toPx())
            e += step
        }
        label(measurer, axis, "keV", Offset(plotLeft - 4.dp.toPx(), top + plotH + 2.dp.toPx()), alignRight = true)
        label(measurer, axis, labelFrom, Offset(plotLeft, top + plotH + 2.dp.toPx()))
        label(measurer, axis, labelTo, Offset(plotLeft + plotW, top + plotH + 2.dp.toPx()), alignRight = true)
        stretch?.let { r ->
            val x0 = plotLeft + plotW * ((r.first - fromMs).toFloat() / span).coerceIn(0f, 1f)
            val x1 = plotLeft + plotW * ((r.last - fromMs).toFloat() / span).coerceIn(0f, 1f)
            drawRect(shade, Offset(x0, top), Size(max(x1 - x0, 2.dp.toPx()), plotH))
            drawLine(edge, Offset(x0, top), Offset(x0, top + plotH), FtChartStroke.marker.toPx())
            drawLine(edge, Offset(x1, top), Offset(x1, top + plotH), FtChartStroke.marker.toPx())
        }
        cursorMs?.let { c ->
            val x = plotLeft + plotW * ((c - fromMs).toFloat() / span).coerceIn(0f, 1f)
            drawLine(cursorColor, Offset(x, top), Offset(x, top + plotH), 2.dp.toPx())
        }
    }
}

private fun DrawScope.label(m: TextMeasurer, style: TextStyle, text: String, at: Offset, alignRight: Boolean = false, centerY: Boolean = false) {
    val r = m.measure(text, style)
    val x = if (alignRight) at.x - r.size.width else at.x
    val y = if (centerY) at.y - r.size.height / 2f else at.y
    drawText(r, topLeft = Offset(x.coerceAtLeast(0f), y.coerceIn(0f, (size.height - r.size.height).coerceAtLeast(0f))))
}

/** Pixels of the waterfall: [COLUMNS] time columns × [BINS] energy rows, low energy at the bottom, gaps transparent. */
internal fun renderBitmap(grid: Spectrogram, fromMs: Long, toMs: Long, columns: Int = COLUMNS): Bitmap {
    val span = max(toMs - fromMs, 1L).toDouble()
    val pixels = IntArray(columns * grid.bins)
    val slice = Series.upperMedian(LongArray(grid.rows.size) { grid.rows[it].endMs - grid.rows[it].startMs })
    var hint = 0
    for (c in 0 until columns) {
        val t = fromMs + ((c + 0.5) / columns * span).toLong()
        // Rows are sorted: walk from the last hit instead of scanning all of them.
        while (hint + 1 < grid.rows.size && grid.rows[hint + 1].startMs <= t) hint++
        while (hint > 0 && grid.rows[hint].startMs > t) hint--
        val r = grid.rows[hint]
        val covered = t >= r.startMs - slice / 2 && t <= r.endMs + slice / 2
        for (b in 0 until grid.bins) {
            pixels[(grid.bins - 1 - b) * columns + c] = if (covered) Ramp.argb(grid.value(hint, b)) else 0
        }
    }
    return Bitmap.createBitmap(pixels, columns, grid.bins, Bitmap.Config.ARGB_8888)
}

/** Dark-to-bright ramp (perceptually ordered; brightness alone carries the value, so it also reads in greyscale). */
internal object Ramp {
    private val STOPS = intArrayOf(0xFF0B0B1E.toInt(), 0xFF3B1F6B.toInt(), 0xFF8A2A6F.toInt(), 0xFFD6483E.toInt(), 0xFFF59E1B.toInt(), 0xFFFCEFA0.toInt())

    fun argb(v: Float): Int {
        val x = v.coerceIn(0f, 1f) * (STOPS.size - 1)
        val i = min(x.toInt(), STOPS.size - 2)
        val f = x - i
        fun ch(shift: Int) = (((STOPS[i] shr shift) and 0xFF) * (1 - f) + ((STOPS[i + 1] shr shift) and 0xFF) * f).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/**
 * A spectrum as a filled curve: energy (keV, from the calibration) across, counts per merged channel group on a log scale
 * (log10 of 1 + counts) up. Channels are merged so the curve is not a comb at the low counts of a short slice.
 */
@Composable
fun SpectrumMiniPlot(counts: DoubleArray, calibration: app.fieldtick.signal.spectrum.EnergyCalibration, modifier: Modifier = Modifier) {
    val fill = MaterialTheme.colorScheme.primary
    val chart = rememberFtChartStyle()
    val axis = chart.axis
    val measurer = rememberTextMeasurer()
    val style = chart.axisText
    val total = counts.sum()
    val maxKeV = calibration.energyKeV(counts.size - 1).coerceAtLeast(1.0)
    val description = stringResource(R.string.swalk_plot_a11y, maxKeV.toInt(), java.text.NumberFormat.getIntegerInstance().format(total.toLong()))
    Canvas(modifier.semantics { contentDescription = description }) {
        val left = 4.dp.toPx(); val bottom = 16.dp.toPx(); val top = 2.dp.toPx()
        val w = size.width - left; val h = size.height - bottom - top
        val groups = (w / 3.dp.toPx()).toInt().coerceIn(16, 400)
        val per = max(counts.size / groups, 1)
        val sums = DoubleArray(groups) { g -> (g * per until min((g + 1) * per, counts.size)).sumOf { counts[it] } }
        val peak = sums.max().coerceAtLeast(1.0)
        val denom = ln(1.0 + peak)
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(left, top + h)
            for (g in 0 until groups) {
                val y = top + h * (1f - (ln(1.0 + sums[g]) / denom).toFloat())
                lineTo(left + w * g / groups, y)
                lineTo(left + w * (g + 1) / groups, y)
            }
            lineTo(left + w, top + h)
            close()
        }
        drawPath(path, fill.copy(alpha = 0.55f))
        drawLine(axis, Offset(left, top + h), Offset(left + w, top + h), FtChartStroke.hairline.toPx())
        var e = 0
        val step = if (maxKeV > 1800) 500 else 250
        while (e <= maxKeV) {
            val x = left + w * (e / maxKeV).toFloat()
            drawLine(axis, Offset(x, top + h), Offset(x, top + h + 3.dp.toPx()), FtChartStroke.hairline.toPx())
            val r = measurer.measure(e.toString(), style)
            drawText(r, topLeft = Offset((x - r.size.width / 2f).coerceIn(0f, size.width - r.size.width), top + h + 3.dp.toPx()))
            e += step
        }
    }
}

private const val BINS = 192
private const val COLUMNS = 600
private const val RAMP_STEPS = 12
private val CANVAS_HEIGHT = 170.dp
private val LEFT_AXIS = 44.dp
private val RIGHT_MARGIN = 6.dp

/** Test tag of the placeholder shown while the spectrogram is built on a background thread (tests wait for it to go). */
internal const val LOADING_TAG = "spectrogram_loading"
