package app.fieldtick.designsystem

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Fades the edge of a horizontally scrolling [androidx.compose.foundation.lazy.LazyRow] (filter chip rows) on the side
 * that has more content, so the clipped chip reads as "scroll for more" instead of a layout bug.
 */
fun Modifier.ftHorizontalEdgeFade(state: LazyListState, width: Dp = 24.dp): Modifier =
    ftEdgeFade(width, { state.canScrollBackward }, { state.canScrollForward })

/** Same for a `Row(Modifier.horizontalScroll(state))`; apply it BEFORE `horizontalScroll` so the fade stays fixed on the viewport. */
fun Modifier.ftHorizontalEdgeFade(state: ScrollState, width: Dp = 24.dp): Modifier =
    ftEdgeFade(width, { state.canScrollBackward }, { state.canScrollForward })

private fun Modifier.ftEdgeFade(width: Dp, back: () -> Boolean, forward: () -> Boolean): Modifier =
    graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
        drawContent()
        val w = width.toPx().coerceAtMost(size.width / 2)
        if (back()) {
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), 0f, w), size = androidx.compose.ui.geometry.Size(w, size.height), blendMode = BlendMode.DstIn)
        }
        if (forward()) {
            drawRect(
                Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - w, size.width),
                topLeft = androidx.compose.ui.geometry.Offset(size.width - w, 0f),
                size = androidx.compose.ui.geometry.Size(w, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
    }
