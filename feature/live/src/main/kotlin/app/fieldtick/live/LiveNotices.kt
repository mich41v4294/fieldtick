package app.fieldtick.live

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Situational cards (battery advice, background hints, car-mode suggestion, cps note) used to stack above the tiles
 * and push them off the screen. One card shows as it is; two or more collapse into a single "N notices" row that
 * expands on tap. (Alarms, the connect button and the recording card are never folded into it.)
 *
 * The notices are subcomposed once to count the cards that actually show something; collapsed they are not placed.
 */
@Composable
internal fun NoticeStack(modifier: Modifier = Modifier, gap: Dp = LocalLiveTokens.current.gap, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    SubcomposeLayout(modifier.fillMaxWidth()) { constraints ->
        val loose = constraints.copy(minHeight = 0)
        val notices = subcompose("notices", content).map { it.measure(loose) }.filter { it.height > 0 }
        val count = notices.size
        val gapPx = gap.roundToPx()
        val collapse = count >= 2
        val header = if (collapse) {
            subcompose("header") { NoticeSummary(count, expanded) { expanded = !expanded } }.map { it.measure(loose) }
        } else emptyList()
        val shown = if (!collapse || expanded) notices else emptyList()
        val parts = header + shown
        val height = parts.sumOf { it.height } + gapPx * (parts.size - 1).coerceAtLeast(0)
        layout(constraints.maxWidth, if (parts.isEmpty()) 0 else height) {
            var y = 0
            parts.forEach { p ->
                p.place(0, y)
                y += p.height + gapPx
            }
        }
    }
}

@Composable
private fun NoticeSummary(count: Int, expanded: Boolean, onToggle: () -> Unit) {
    val tokens = LocalLiveTokens.current
    val label = pluralStringResource(R.plurals.live_notices, count, count)
    val state = stringResource(if (expanded) R.string.live_notices_hide else R.string.live_notices_show)
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { stateDescription = state },
        onClick = onToggle,
        shape = MaterialTheme.shapes.extraLarge,
        color = if (tokens.sunlight) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = if (tokens.sunlight) BorderStroke(tokens.outline, MaterialTheme.colorScheme.onSurface) else null,
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Outlined.Info, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(state, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Icon(if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}
