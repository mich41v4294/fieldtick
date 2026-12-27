package app.fieldtick.ui.adaptive

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Tabletop posture (a foldable half-open on a horizontal hinge) splits the window into a half above the hinge and a
 * half below it. These helpers let any screen put its viewing content (map, readout) above and its controls below,
 * without knowing about the fold itself. Both are no-ops in every other posture.
 *
 * The hinge is in window pixels; the screen's own offset is measured, so they work inside padded or inset containers.
 */
@Composable
fun Modifier.aboveHinge(): Modifier {
    val info = LocalAdaptiveInfo.current
    val hinge = info.hinge
    if (!info.isTabletop || hinge == null) return this
    var originPx by remember { mutableFloatStateOf(0f) }
    val maxHeight = (hinge.top - originPx).toInt().coerceAtLeast(0)
    return this
        .onGloballyPositioned { originPx = it.positionInWindow().y }
        .layout { measurable, constraints ->
            val limit = minOf(constraints.maxHeight, maxHeight)
            val placeable = measurable.measure(constraints.copy(minHeight = minOf(constraints.minHeight, limit), maxHeight = limit))
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
}

/**
 * Height of the half below the hinge (from its lower edge to the bottom of the safe drawing area), or 0.dp when the
 * window is not in tabletop. Controls placed at the bottom of a full-height container stay inside that half; a sheet
 * limited to it never reaches over the hinge.
 */
@Composable
fun rememberBelowHingeHeight(): Dp {
    val info = LocalAdaptiveInfo.current
    val hinge = info.hinge
    if (!info.isTabletop || hinge == null) return 0.dp
    val density = LocalDensity.current
    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val bottomInsetPx = WindowInsets.safeDrawing.getBottom(density)
    return with(density) { (windowHeightPx - bottomInsetPx - hinge.bottom).coerceAtLeast(0f).toDp() }
}
