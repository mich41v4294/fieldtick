package app.fieldtick.sessions.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.fieldtick.export.KeptRange
import app.fieldtick.export.ShareTrim
import app.fieldtick.export.TrimSpec
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.TrimCut
import app.fieldtick.sessions.model.TrimMapWalk
import app.fieldtick.sessions.model.trackHasExtent
import app.fieldtick.sessions.model.TrimWalk
import app.fieldtick.sessions.model.TrimWalkSource
import app.fieldtick.sessions.ui.common.currentLocale
import kotlin.math.cos

/** Draws the walks of a trim choice on a real map (the app passes its MapLibre preview); null = the plain sketch below. */
typealias TrimMapSlot = @Composable (walks: List<TrimMapWalk>, modifier: Modifier) -> Unit

/**
 * The "Trim start and end" choice of one share: the walks (loaded from [TrimWalkSource]) and the range the user kept of each.
 * Until the user moves a handle, a walk's range is where the Settings rule ([default]) cuts it.
 */
@Stable
class ShareTrimState internal constructor(val default: TrimSpec, private val saved: MutableMap<Long, KeptRange>) {
    var walks by mutableStateOf<List<TrimWalk>?>(null)
        internal set
    private val ranges = mutableStateMapOf<Long, KeptRange>().apply { putAll(saved) }

    fun range(w: TrimWalk): KeptRange = ranges[w.sessionId] ?: initial.getOrPut(w.sessionId) { w.initialRange(default) }

    fun set(w: TrimWalk, r: KeptRange) { ranges[w.sessionId] = r; saved[w.sessionId] = r }

    /** The user has not moved this walk's handles yet. */
    fun untouched(w: TrimWalk): Boolean = w.sessionId !in ranges

    // Worked out once per range: the summary, the Share buttons and the map all ask while a handle moves.
    private val initial = HashMap<Long, KeptRange>()
    private val cuts = HashMap<Long, Pair<KeptRange, TrimCut>>()
    private val parts = HashMap<Long, Pair<KeptRange, TrimMapWalk>>()

    fun cut(w: TrimWalk): TrimCut {
        val r = range(w)
        cuts[w.sessionId]?.takeIf { it.first == r }?.let { return it.second }
        return w.cut(r).also { cuts[w.sessionId] = r to it }
    }

    fun mapPart(w: TrimWalk): TrimMapWalk {
        val r = range(w)
        parts[w.sessionId]?.takeIf { it.first == r }?.let { return it.second }
        return w.mapPart(r).also { parts[w.sessionId] = r to it }
    }

    /**
     * The Settings rule would trim this walk away entirely and the user has not chosen a part yet: nothing is shared until they
     * do (fail closed; the handles start on the whole walk).
     */
    fun waitsForChoice(w: TrimWalk): Boolean = untouched(w) && w.defaultLeavesNothing(default)

    /** What the export applies: every loaded walk's range, and the Settings rule for anything else (friends' tracks, a share made before loading). */
    val choice: ShareTrim get() = ShareTrim(default, walks.orEmpty().filter { !it.isEmpty }.associate { it.sessionId to range(it) })

    /** Some walk would keep too little to share: Share and Save wait until the handles move apart. */
    val blocked: Boolean get() = walks.orEmpty().any { !it.isEmpty && (cut(it).blocked || waitsForChoice(it)) }
}

/** A [ShareTrimState] for the walks [source] loads, starting on [default]; the user's ranges survive rotation. */
@Composable
fun rememberShareTrimState(default: TrimSpec, source: TrimWalkSource?): ShareTrimState {
    val saved = rememberSaveable(saver = RangesSaver) { HashMap<Long, KeptRange>() }
    val state = remember(default, source) { ShareTrimState(default, saved) }
    LaunchedEffect(state, source) {
        state.walks = if (source == null) emptyList() else runCatching { source() }.getOrDefault(emptyList())
    }
    return state
}

private val RangesSaver = androidx.compose.runtime.saveable.Saver<HashMap<Long, KeptRange>, LongArray>(
    save = { m -> LongArray(m.size * 3).also { a -> m.entries.forEachIndexed { i, (k, v) -> a[3 * i] = k; a[3 * i + 1] = v.fromMs; a[3 * i + 2] = v.toMs } } },
    restore = { a -> HashMap<Long, KeptRange>().also { m -> for (i in 0 until a.size / 3) m[a[3 * i]] = KeptRange(a[3 * i + 1], a[3 * i + 2]) } },
)

/**
 * "Trim start and end": a two-handle slider along each walk's time, and a map that shows live what is cut (the left-out start
 * and end dashed grey, the new start and end marked exactly where the shared track begins and ends), with a line saying how
 * much goes ("Cuts 340 m / 4 min from the start and 210 m / 2 min from the end. 1 find is not shared."). The same control in
 * every share and export sheet of a walk; it never lets everything go (the handles keep a minimum part between them).
 */
@Composable
fun TrimStartEndSection(state: ShareTrimState, mapSlot: TrimMapSlot? = null, modifier: Modifier = Modifier) {
    val walks = state.walks
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.st_trim_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.st_trim_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (walks == null) {
            Text(stringResource(R.string.st_trim_loading), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        val shown = walks.filter { !it.isEmpty }
        if (shown.isEmpty()) {
            Text(stringResource(R.string.st_trim_no_data), style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        val parts = shown.map { state.mapPart(it) }
        val drawn = parts.flatMap { w -> w.all.map { it.lat to it.lon } }
        if (drawn.isNotEmpty() && !trackHasExtent(drawn)) {
            app.fieldtick.designsystem.FtEmptyState(title = stringResource(R.string.st_no_track), message = stringResource(R.string.st_trim_no_track_hint))
        } else if (drawn.isNotEmpty()) {
            val mapCd = stringResource(R.string.st_trim_map_cd)
            val mapModifier = Modifier.fillMaxWidth().height(200.dp).clip(MaterialTheme.shapes.large).clearAndSetSemantics { contentDescription = mapCd }
            if (mapSlot != null) mapSlot(parts, mapModifier) else TrimTrackSketch(parts, mapModifier)
            TrimLegend()
        }
        for (w in shown) {
            if (shown.size > 1) Text(w.title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
            TrimSlider(state, w)
            if (state.waitsForChoice(w)) {
                Text(stringResource(R.string.st_trim_default_nothing), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            val cut = state.cut(w)
            Text(
                trimSummary(cut),
                style = MaterialTheme.typography.bodyMedium,
                color = if (cut.blocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrimSlider(state: ShareTrimState, w: TrimWalk) {
    val haptic = LocalHapticFeedback.current
    val r = state.range(w)
    val first = w.firstMs
    val durS = ((w.lastMs - first) / 1000f).coerceAtLeast(1f)
    val startName = stringResource(R.string.st_trim_thumb_start)
    val endName = stringResource(R.string.st_trim_thumb_end)
    val startState = stringResource(R.string.st_trim_thumb_start_state, SessionFormat.duration(r.fromMs - first))
    val endState = stringResource(R.string.st_trim_thumb_end_state, SessionFormat.duration(w.lastMs - r.toMs))
    val sliderState = remember(w.sessionId, durS) { androidx.compose.material3.RangeSliderState(0f, durS, 0, 0f..durS) }
    // The handles follow the chosen range (the slider reports moves, the range decides where the handles are).
    val startV = ((r.fromMs - first) / 1000f).coerceIn(0f, durS)
    val endV = ((r.toMs - first) / 1000f).coerceIn(startV, durS)
    // Start never passes end inside the state: move the one that makes room first.
    if (startV > sliderState.endValue) { sliderState.endValue = endV; sliderState.startValue = startV } else { sliderState.startValue = startV; sliderState.endValue = endV }
    // One rule for drags and for TalkBack / keyboard: whole seconds, never closer than the minimum kept part (the moving handle stops).
    fun apply(startS: Float, endS: Float) {
        val minGap = w.minKeptMs
        var a = first + (startS * 1000).toLong()
        var b = first + (endS * 1000).toLong()
        a -= (a - first) % 1000
        b -= (b - first) % 1000
        if (b - a < minGap) {
            if (a != r.fromMs) a = (b - minGap).coerceAtLeast(first) else b = (a + minGap).coerceAtMost(w.lastMs)
            if (b - a < minGap) { a = r.fromMs; b = r.toMs }
        }
        a = a.coerceIn(first, w.lastMs)
        b = b.coerceIn(a, w.lastMs)
        // A tick each whole minute a handle passes: easy to cut "about 5 minutes" without looking.
        if ((a - first) / 60_000 != (r.fromMs - first) / 60_000 || (w.lastMs - b) / 60_000 != (w.lastMs - r.toMs) / 60_000) {
            haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        }
        if (a != r.fromMs || b != r.toMs) state.set(w, KeptRange(a, b))
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        RangeSlider(
            state = sliderState,
            onValueChange = { v: ClosedFloatingPointRange<Float> -> apply(v.start, v.endInclusive) },
            // The slider's own handle semantics would read the raw value ("240.0"): the two handles below speak instead.
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics { },
        )
        val handle = 48.dp
        val span = maxWidth - handle
        for ((value, name, desc) in listOf(Triple(startV, startName, startState), Triple(endV, endName, endState))) {
            val isStart = name == startName
            Box(
                Modifier.align(Alignment.CenterStart).offset(x = span * (value / durS)).size(handle).semantics {
                    contentDescription = name
                    stateDescription = desc
                    progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..durS)
                    setProgress { v -> if (isStart) apply(v, endV) else apply(startV, v); true }
                },
            )
        }
    }
}

/** "Cuts 340 m / 4 min from the start and 210 m / 2 min from the end. 1 find is not shared." */
@Composable
fun trimSummary(cut: TrimCut): String {
    if (cut.blocked) return stringResource(R.string.st_trim_blocked)
    if (!cut.trimmed) return stringResource(R.string.st_trim_none)
    val locale = currentLocale()
    var text = stringResource(
        R.string.st_trim_cut,
        SessionFormat.distance(cut.startCutM, locale), SessionFormat.duration(cut.startCutMs),
        SessionFormat.distance(cut.endCutM, locale), SessionFormat.duration(cut.endCutMs),
    )
    if (cut.droppedFinds > 0) text += " " + pluralStringResource(R.plurals.st_trim_finds, cut.droppedFinds, cut.droppedFinds)
    return text
}

@Composable
private fun TrimLegend() {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        LegendItem(Color(TRIM_START_ARGB), CircleShape, stringResource(R.string.st_trim_legend_start))
        LegendItem(Color(TRIM_END_ARGB), RoundedCornerShape(2.dp), stringResource(R.string.st_trim_legend_end))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.width(20.dp).height(4.dp)) {
                drawLine(Color(TRIM_CUT_ARGB), Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = size.height,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f)))
            }
            Spacer(Modifier.size(6.dp))
            Text(stringResource(R.string.st_trim_legend_cut), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LegendItem(color: Color, shape: androidx.compose.ui.graphics.Shape, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(shape).background(color))
        Spacer(Modifier.size(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The same colours as the map overlay (`TrimMapPlugin`). */
const val TRIM_START_ARGB: Int = 0xFF2E7D32.toInt()
const val TRIM_END_ARGB: Int = 0xFFC62828.toInt()
const val TRIM_CUT_ARGB: Int = 0xFF8A8F98.toInt()

/** The walks drawn without a base map (previews, tests, or when the map is off): kept track solid, cut parts dashed grey. */
@Composable
fun TrimTrackSketch(walks: List<TrimMapWalk>, modifier: Modifier = Modifier) {
    val kept = MaterialTheme.colorScheme.primary
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Canvas(Modifier.fillMaxWidth().height(200.dp).padding(16.dp)) {
            val all = walks.flatMap { it.all }
            if (all.isEmpty()) return@Canvas
            val minLat = all.minOf { it.lat }; val maxLat = all.maxOf { it.lat }
            val minLon = all.minOf { it.lon }; val maxLon = all.maxOf { it.lon }
            val k = cos(Math.toRadians((minLat + maxLat) / 2))
            val wDeg = ((maxLon - minLon) * k).coerceAtLeast(1e-6)
            val hDeg = (maxLat - minLat).coerceAtLeast(1e-6)
            val scale = minOf(size.width / wDeg, size.height / hDeg).toFloat()
            val ox = (size.width - wDeg.toFloat() * scale) / 2
            val oy = (size.height - hDeg.toFloat() * scale) / 2
            fun at(p: app.fieldtick.sessions.model.TrimMapPoint) =
                Offset(ox + ((p.lon - minLon) * k).toFloat() * scale, oy + ((maxLat - p.lat)).toFloat() * scale)
            fun line(pts: List<app.fieldtick.sessions.model.TrimMapPoint>, color: Color, dashed: Boolean) {
                if (pts.size < 2) return
                val path = Path().apply { moveTo(at(pts[0]).x, at(pts[0]).y); for (p in pts.drop(1)) lineTo(at(p).x, at(p).y) }
                drawPath(path, color, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(10f, 10f)) else null))
            }
            for (w in walks) {
                line(w.cutStart, Color(TRIM_CUT_ARGB), dashed = true)
                line(w.cutEnd, Color(TRIM_CUT_ARGB), dashed = true)
                line(w.kept, kept, dashed = false)
                for (p in listOfNotNull(w.realStart, w.realEnd)) {
                    drawCircle(Color.White, 4.dp.toPx(), at(p)); drawCircle(Color(TRIM_CUT_ARGB), 4.dp.toPx(), at(p), style = Stroke(2.dp.toPx()))
                }
                w.newStart?.let { drawCircle(Color.White, 8.dp.toPx(), at(it)); drawCircle(Color(TRIM_START_ARGB), 6.dp.toPx(), at(it)) }
                w.newEnd?.let {
                    val c = at(it); val r = 6.dp.toPx()
                    drawRect(Color.White, Offset(c.x - r - 2, c.y - r - 2), androidx.compose.ui.geometry.Size(2 * r + 4, 2 * r + 4))
                    drawRect(Color(TRIM_END_ARGB), Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(2 * r, 2 * r))
                }
            }
        }
    }
}
