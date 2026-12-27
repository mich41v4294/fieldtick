package app.fieldtick.community.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.community.R
import app.fieldtick.community.data.RouteSample
import app.fieldtick.community.data.StationSample
import app.fieldtick.community.data.CommunityColors
import app.fieldtick.community.data.CommunityImageLoader
import app.fieldtick.community.data.CommunitySpectrum
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

/** Photo loader used by [CommunityImage]. The route installs the caching loader; tests install a fake. */
val LocalCommunityImageLoader = staticCompositionLocalOf<CommunityImageLoader> { CommunityImageLoader { _, _ -> null } }

private sealed interface Img {
    data object Loading : Img
    data class Ok(val bmp: ImageBitmap) : Img
    data object Failed : Img
}

@Composable
fun CommunityImage(url: String, maxPx: Int, contentDescription: String?, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val loader = LocalCommunityImageLoader.current
    val state by produceState<Img>(Img.Loading, url, maxPx, loader) {
        value = loader.load(url, maxPx)?.let { Img.Ok(it.asImageBitmap()) } ?: Img.Failed
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        when (val s = state) {
            is Img.Ok -> Image(s.bmp, contentDescription, Modifier.fillMaxSize(), contentScale = contentScale)
            Img.Loading -> Icon(Icons.Rounded.Image, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(32.dp))
            Img.Failed -> Icon(Icons.Rounded.BrokenImage, contentDescription, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(32.dp))
        }
    }
}

/** Station history: area + line, coloured by the latest value; min/max labels. */
@Composable
fun StationHistoryChart(samples: List<StationSample>, colors: CommunityColors, modifier: Modifier = Modifier) {
    if (samples.size < 2) return
    val tm = rememberTextMeasurer()
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant
    val c = Color(colors.argb(samples.last().microSvH))
    Canvas(modifier) {
        val t0 = samples.first().timeMs.toDouble()
        val t1 = max(samples.last().timeMs.toDouble(), t0 + 1)
        val lo = samples.minOf { it.microSvH }
        val hi = max(samples.maxOf { it.microSvH }, lo + 1e-3)
        val pad = (hi - lo) * 0.15
        val yLo = (lo - pad).coerceAtLeast(0.0)
        val yHi = hi + pad
        val band = 16.sp.toPx()
        fun x(t: Long) = ((t - t0) / (t1 - t0) * size.width).toFloat()
        fun y(v: Double) = (size.height - band - (v - yLo) / (yHi - yLo) * (size.height - 2 * band)).toFloat()
        for (i in 1..3) drawLine(grid, Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4), strokeWidth = 1f)
        val line = Path()
        val area = Path()
        samples.forEachIndexed { i, s ->
            val px = x(s.timeMs)
            val py = y(s.microSvH)
            if (i == 0) { line.moveTo(px, py); area.moveTo(px, size.height); area.lineTo(px, py) } else { line.lineTo(px, py); area.lineTo(px, py) }
        }
        area.lineTo(size.width, size.height)
        area.close()
        drawPath(area, c.copy(alpha = 0.18f))
        drawPath(line, c, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
        drawLabel(tm, CommunityFormat.dose(hi), Offset(4f, 2f), label)
        drawLabel(tm, CommunityFormat.dose(lo), Offset(4f, size.height - 16.sp.toPx()), label)
    }
}

/**
 * Dose profile along a route (sample index on x, log dose on y), coloured per segment. Tap places
 * the scrubber (tap again clears it) and a horizontal drag moves it, like the session dose-rate
 * chart; the scrubbed sample is published through [onScrubChange] so the map can show that exact
 * point on the route.
 */
@Composable
fun RouteProfileChart(
    samples: List<RouteSample>,
    colors: CommunityColors,
    modifier: Modifier = Modifier,
    onScrubChange: (RouteScrubHit?) -> Unit = {},
) {
    val samples = samples.filter { it.microSvH.isFinite() && it.microSvH >= 0 }
    val scrubCallback by rememberUpdatedState(onScrubChange)
    if (samples.size < 2) {
        LaunchedEffect(Unit) { scrubCallback(null) }
        return
    }
    val tm = rememberTextMeasurer()
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant
    var scrubX by remember { mutableStateOf<Float?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val n = samples.size
    // Use the same point for the drawn scrubber, the accessibility text and the map marker.
    val scrubHit = remember(scrubX, samples, canvasSize) {
        scrubX?.let { x ->
            val width = canvasSize.width.toFloat().coerceAtLeast(1f)
            val index = ((x / width) * (n - 1)).roundToInt().coerceIn(0, n - 1)
            RouteScrubHit(index, samples[index])
        }
    }
    LaunchedEffect(scrubHit) { scrubCallback(scrubHit) }
    val chartDescription = stringResource(R.string.cm_route_profile_cd)
    val scrubLabel = scrubHit?.let { (i, s) ->
        stringResource(R.string.cm_route_scrub, CommunityFormat.dose(s.microSvH), i + 1, n)
    }
    Canvas(
        modifier
            .onSizeChanged { canvasSize = it }
            .semantics { contentDescription = listOfNotNull(chartDescription, scrubLabel).joinToString(". ") }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { scrubX = if (scrubX == null) it.x else null })
            }
            .pointerInput(Unit) {
                // Horizontal only, so vertical swipes still scroll the detail sheet.
                detectHorizontalDragGestures(
                    onDragStart = { scrubX = it.x },
                    onDragEnd = { },
                    onDragCancel = { scrubX = null },
                ) { change, _ -> scrubX = change.position.x }
            },
    ) {
        val lo = max(samples.minOf { it.microSvH }, 0.01)
        val hi = max(samples.maxOf { it.microSvH }, lo * 1.5)
        val a = log10(lo) - 0.05
        val b = log10(hi) + 0.05
        val band = 16.sp.toPx()
        fun y(v: Double) = (size.height - band - (log10(max(v, 0.005)) - a) / (b - a) * (size.height - 2 * band)).toFloat()
        for (i in 1..3) drawLine(grid, Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4), strokeWidth = 1f)
        // Downsample to ~2 px per step.
        val step = max(1, n / (size.width / 2f).toInt().coerceAtLeast(1))
        var prev: Offset? = null
        var i = 0
        while (i < n) {
            val chunkEnd = minOf(n, i + step)
            var m = samples[i].microSvH
            for (j in i until chunkEnd) m = max(m, samples[j].microSvH)
            val p = Offset(i.toFloat() / (n - 1) * size.width, y(m))
            prev?.let { drawLine(Color(colors.argb(m)), it, p, strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round) }
            prev = p
            i = chunkEnd
        }
        drawLabel(tm, CommunityFormat.dose(hi), Offset(4f, 2f), label)
        drawLabel(tm, CommunityFormat.dose(lo), Offset(4f, size.height - 16.sp.toPx()), label)
        // Scrubber: the callback above publishes this exact sample to the map.
        scrubHit?.let { (si, s) ->
            val xx = si.toFloat() / (n - 1) * size.width
            val yy = y(s.microSvH)
            drawLine(label.copy(alpha = 0.7f), Offset(xx, 0f), Offset(xx, size.height), strokeWidth = 1.5.dp.toPx())
            val c = Color(colors.argb(s.microSvH))
            drawCircle(Color.White, 5.dp.toPx(), Offset(xx, yy))
            drawCircle(c, 3.5.dp.toPx(), Offset(xx, yy))
            val dose = CommunityFormat.dose(s.microSvH)
            val m = tm.measure(dose, TextStyle(color = label, fontSize = 11.sp))
            val lx = (xx + 8.dp.toPx()).coerceAtMost(max(0f, size.width - m.size.width - 2f))
            drawLabel(tm, dose, Offset(lx, 2f), label)
        }
    }
}

/** Lines worth marking on a U/Th prospecting spectrum (keV, label). */
internal val SPECTRUM_MARKERS = listOf(
    186.0 to "²²⁶Ra", 238.6 to "²¹²Pb", 352.0 to "²¹⁴Pb", 583.2 to "²⁰⁸Tl", 609.3 to "²¹⁴Bi",
    911.2 to "²²⁸Ac", 1120.3 to "²¹⁴Bi", 1460.8 to "⁴⁰K", 1764.5 to "²¹⁴Bi", 2614.5 to "²⁰⁸Tl",
)

/** Spectrum: log counts over energy, with U/Th/K line markers inside the energy range. */
@Composable
fun SpectrumChart(s: CommunitySpectrum, modifier: Modifier = Modifier) {
    if (s.counts.size < 8) return
    val tm = rememberTextMeasurer()
    val lineColor = MaterialTheme.colorScheme.primary
    val markerColor = MaterialTheme.colorScheme.tertiary
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier) {
        val e0 = s.energiesKeV.first()
        val e1 = max(s.energiesKeV.last(), e0 + 1)
        val maxC = s.counts.maxOrNull()?.takeIf { it > 0 } ?: return@Canvas
        val top = ln(maxC + 1)
        fun x(e: Double) = ((e - e0) / (e1 - e0) * size.width).toFloat()
        fun y(c: Double) = (size.height - ln(max(c, 0.0) + 1) / top * size.height * 0.92).toFloat()
        for ((e, name) in SPECTRUM_MARKERS) {
            if (e < e0 || e > e1) continue
            drawLine(markerColor.copy(alpha = 0.45f), Offset(x(e), 0f), Offset(x(e), size.height), strokeWidth = 1.5f)
            drawLabel(tm, name, Offset(x(e) + 3f, 2f), markerColor, 9.sp)
        }
        val path = Path()
        for (i in s.counts.indices) {
            val px = x(s.energiesKeV[i])
            val py = y(s.counts[i])
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        drawPath(path, lineColor, style = Stroke(width = 1.6.dp.toPx()))
        drawLabel(tm, "${e1.toInt()} keV", Offset(size.width - 64.dp.toPx(), size.height - 16.sp.toPx()), label)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawLabel(
    tm: TextMeasurer,
    text: String,
    at: Offset,
    color: Color,
    sizeSp: androidx.compose.ui.unit.TextUnit = 11.sp,
) {
    drawText(tm, text, at, style = TextStyle(color = color, fontSize = sizeSp))
}
