package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import kotlin.math.roundToInt

/**
 * One stop of an [FtTimeline]: [label] is the short text on the stop ("1953", "1876–1880"), [supporting] a second line
 * ("Orthophoto"), [description] what a screen reader announces ("1953, orthophoto"; defaults to label and supporting).
 */
@Immutable
data class FtTimelineStop(
    val label: String,
    val supporting: String? = null,
    val description: String = if (supporting.isNullOrBlank()) label else "$label, $supporting",
)

/** From this font scale on the compact [FtTimeline] stacks its year above the scrubber instead of putting them side by side. */
private const val TIMELINE_STACK_FONT_SCALE = 1.15f

/**
 * A horizontal timeline of discrete stops (the years an imagery set exists for): pick one by tapping its chip, dragging the
 * scrubber, or with TalkBack's adjust gestures (the scrubber is an [FtSlider], so it ticks on every stop and announces the
 * selected stop's [FtTimelineStop.description]). Stops are equally spaced, in the order given (oldest first).
 *
 * The full form (a sheet row) shows every stop as a scrolling chip row above the scrubber, and keeps the selected chip in
 * view. The [compact] form is a floating pill for over the map: the selected stop's label and the scrubber, and an optional
 * [trailing] control (a close button). [title] names the scrubber for TalkBack ("Historic imagery year").
 */
@Composable
fun FtTimeline(
    stops: List<FtTimelineStop>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    title: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    if (stops.isEmpty()) return
    val index = selectedIndex.coerceIn(0, stops.lastIndex)
    if (compact) CompactTimeline(stops, index, onSelect, title, trailing, modifier) else FullTimeline(stops, index, onSelect, title, modifier)
}

@Composable
private fun TimelineScrubber(stops: List<FtTimelineStop>, index: Int, onSelect: (Int) -> Unit, title: String?, modifier: Modifier = Modifier) {
    if (stops.size < 2) return
    FtSlider(
        value = index.toFloat(),
        onValueChange = { onSelect(it.roundToInt().coerceIn(0, stops.lastIndex)) },
        modifier = modifier,
        valueRange = 0f..stops.lastIndex.toFloat(),
        steps = stops.size - 2,
        description = title,
        valueDescription = stops[index].description,
    )
}

@Composable
private fun FullTimeline(stops: List<FtTimelineStop>, index: Int, onSelect: (Int) -> Unit, title: String?, modifier: Modifier) {
    val haptics = rememberFtHaptics()
    val listState = rememberLazyListState()
    // Keep the selected stop in view when the scrubber (or the map control) moves it.
    LaunchedEffect(index) { listState.animateScrollToItem((index - 1).coerceAtLeast(0)) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
        LazyRow(state = listState, horizontalArrangement = Arrangement.spacedBy(FtSpacing.s), verticalAlignment = Alignment.CenterVertically) {
            itemsIndexed(stops, key = { i, s -> "$i-${s.label}" }) { i, stop ->
                FtFilterChip(
                    selected = i == index,
                    onClick = { if (i != index) { haptics.tick(); onSelect(i) } },
                    label = {
                        Column {
                            Text(stop.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            if (!stop.supporting.isNullOrBlank()) {
                                Text(stop.supporting, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    },
                    modifier = Modifier.semantics { contentDescription = stop.description },
                )
            }
        }
        TimelineScrubber(stops, index, onSelect, title)
    }
}

@Composable
private fun CompactTimeline(
    stops: List<FtTimelineStop>,
    index: Int,
    onSelect: (Int) -> Unit,
    title: String?,
    trailing: (@Composable () -> Unit)?,
    modifier: Modifier,
) {
    val stack = LocalDensity.current.fontScale > TIMELINE_STACK_FONT_SCALE
    val stop = stops[index]
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(FtSpacing.xl + FtSpacing.xs),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = FtElevation.floating,
        border = ftSunlightBorder(),
    ) {
        val label = @Composable {
            Column {
                Text(stop.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                if (!stop.supporting.isNullOrBlank()) {
                    Text(
                        stop.supporting, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (stack) {
            Column(Modifier.padding(start = FtSpacing.l, end = FtSpacing.xs, top = FtSpacing.xs, bottom = FtSpacing.xs)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { label() }
                    trailing?.invoke()
                }
                TimelineScrubber(stops, index, onSelect, title, Modifier.padding(end = FtSpacing.l))
            }
        } else {
            Row(
                Modifier.padding(start = FtSpacing.l, end = FtSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FtSpacing.s),
            ) {
                label()
                TimelineScrubber(stops, index, onSelect, title, Modifier.weight(1f))
                trailing?.invoke()
            }
        }
    }
}
