package app.fieldtick.ui.map.layers

import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.fieldtick.designsystem.ftHorizontalEdgeFade
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.designsystem.LocalGloveMode

/**
 * One tap from the map: the pinned layers as filter chips (selected = on, with a check so colour is never the only cue) and a
 * trailing button that opens the Prospecting page. Scrolls sideways, never wraps. Draw it only when [chips] is not empty.
 */
@Composable
internal fun QuickChipRow(
    controls: LayerControls,
    chips: List<ProspectingLayer>,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val glove = LocalGloveMode.current
    val height = if (glove) 56.dp else 40.dp
    val rowLabel = stringResource(R.string.ft_map_quick_row)
    val listState = rememberLazyListState()
    // The chip that was just switched on (or the first one that is on at start) is brought into view if it was clipped.
    var previousOn by remember { mutableStateOf<Set<ProspectingLayer>?>(null) }
    val on = controls.snapshot.on
    LaunchedEffect(on, chips) {
        val before = previousOn
        previousOn = on
        val target = chips.indexOfFirst { it in on && (before == null || it !in before) }
        if (target < 0) return@LaunchedEffect
        // Layout is not ready on the first frame; wait until the row reports its items.
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }
        val info = listState.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == target }
        val clipped = item == null || item.offset < info.viewportStartOffset || item.offset + item.size > info.viewportEndOffset
        if (clipped) listState.animateScrollToItem(target)
    }
    Row(
        modifier.semantics { contentDescription = rowLabel },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LazyRow(
            state = listState,
            modifier = Modifier.weight(1f, fill = false).ftHorizontalEdgeFade(listState),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(chips, key = { it.name }) { layer ->
                val selected = layer in on
                FilterChip(
                    selected = selected,
                    onClick = { controls.onToggle(layer, !selected) },
                    label = { Text(layer.label(), maxLines = 1) },
                    leadingIcon = if (selected) ({ Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) }) else null,
                    // Opaque when off: a transparent chip lets roads and labels run through its text on the map.
                    colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    modifier = Modifier.heightIn(min = height),
                )
            }
        }
        // Pinned outside the scrolling row, so it is always fully visible.
        val more = stringResource(R.string.ft_map_quick_more)
        AssistChip(
            onClick = onMore,
            label = { Text(more, maxLines = 1) },
            leadingIcon = { Icon(Icons.Rounded.Tune, null, Modifier.size(18.dp)) },
            colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            modifier = Modifier.heightIn(min = height),
        )
    }
}
