package app.fieldtick.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp

/**
 * The map's control column where only [maxHeight] is free between the top bar (search, chips, group strip) and the cards at the
 * bottom: the full column when it fits, else the compact one ([content] with `compact = true`: compass and locate only; pinch
 * zoom and the layers sheet still work), else nothing. A big bottom card (a running sweep, a member's callout) used to push the
 * column up over the group strip (e2e round 2). Null [maxHeight] = not measured yet: the full column.
 */
@Composable
internal fun FitControls(maxHeight: Dp?, modifier: Modifier = Modifier, content: @Composable (compact: Boolean) -> Unit) {
    SubcomposeLayout(modifier) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity)
        val limit = maxHeight?.roundToPx()
        val full = subcompose(false) { content(false) }.map { it.measure(loose) }
        val chosen = when {
            limit == null || (full.maxOfOrNull { it.height } ?: 0) <= limit -> full
            else -> subcompose(true) { content(true) }.map { it.measure(loose) }.takeIf { c -> (c.maxOfOrNull { it.height } ?: 0) <= limit }.orEmpty()
        }
        val w = chosen.maxOfOrNull { it.width } ?: 0
        val h = chosen.maxOfOrNull { it.height } ?: 0
        layout(w, h) { chosen.forEach { it.place(w - it.width, h - it.height) } }
    }
}

/** Free height for the control column in the stacked (phone portrait) layout; pure, so it is unit-tested. */
internal object MapControlsSpace {
    /** [boxHeight] minus what the top stack ([topBottom], its lower edge) and the bottom cards ([bottomCards]) take, minus [gaps]. */
    fun free(boxHeight: Float, topBottom: Float, bottomCards: Float, gaps: Float): Float = (boxHeight - topBottom - bottomCards - gaps).coerceAtLeast(0f)
}
