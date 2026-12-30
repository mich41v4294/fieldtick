package app.fieldtick.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Test tags of [FtMapSheet]. */
object FtMapSheetTags {
    const val SHEET = "ft_map_sheet"
    const val HANDLE = "ft_map_sheet_handle"
}

/**
 * The one window for everything that opens over the map (a find, an imported point, a community place, a geology unit, a
 * friend, a navigation target): a **non-modal** bottom card, so the map stays pannable behind it (a modal sheet would put a
 * scrim over it). Drag handle, pull down (or a quick fling) to close, a close button for TalkBack and mouse users, an
 * enter / exit slide, and a body that scrolls inside [maxHeight]. Styled like [FtModalSheet].
 *
 * Layout: handle, then a header row (your [header], then the close button), the scrolling [content], and an [actions]
 * row of pill buttons. Prefer [FtMapDetailSheet] (title, subtitle, optional leading icon); use this directly for a custom
 * header. With no [header] the close button floats over the top-end corner (panels that draw their own header).
 *
 * @param onClose null makes the card stay (no handle, no close button, no pull down): a navigation target the user must stop
 *   explicitly
 * @param draggable false for a card that must not be closed by accident (a live navigation): no handle, no pull down; the
 *   close button (when [onClose] is set) stays the only way to close it
 * @param actionsArrangement how the [actions] row lays out its buttons (default: start-aligned like every map sheet)
 * @param scrollContent false when [content] scrolls itself (a lazy list)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FtMapSheet(
    onClose: (() -> Unit)?,
    modifier: Modifier = Modifier,
    maxHeight: Dp = Dp.Unspecified,
    closeLabel: String = stringResource(R.string.ft_ds_sheet_close),
    header: (@Composable RowScope.() -> Unit)? = null,
    actions: (@Composable FlowRowScope.() -> Unit)? = null,
    scrollContent: Boolean = header != null,
    draggable: Boolean = true,
    actionsArrangement: Arrangement.Horizontal = Arrangement.spacedBy(FtSpacing.s),
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val enterPx = with(density) { FtSize.touch.toPx() }
    val exitPx = with(density) { (FtSpacing.xxl * 5).toPx() }
    val dismissPx = with(density) { (FtSpacing.xl * 4).toPx() }
    val inspection = LocalInspectionMode.current
    val enter = remember { Animatable(if (inspection) 1f else 0f) }
    val drag = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (enter.value < 1f) enter.animateTo(1f, tween(240)) }
    fun dismiss() {
        if (closing || onClose == null) return
        closing = true
        scope.launch {
            drag.animateTo(exitPx, tween(150))
            onClose()
            // A caller that ignores onClose keeps the sheet in composition: bring it back instead of leaving it invisible.
            // (When the caller removes it, this scope is cancelled before the delay ends.)
            delay(500)
            drag.snapTo(0f)
            closing = false
        }
    }
    val dragState = rememberDraggableState { delta -> if (!closing && onClose != null && draggable) scope.launch { drag.snapTo((drag.value + delta).coerceAtLeast(0f)) } }
    val pullLabel = stringResource(R.string.ft_ds_sheet_pull_down)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = FtSpacing.s)
            .heightIn(max = maxHeight)
            .graphicsLayer { translationY = (1f - enter.value) * enterPx + drag.value }
            .alpha(enter.value * (1f - (drag.value / exitPx).coerceIn(0f, 1f)))
            .semantics { testTag = FtMapSheetTags.SHEET },
        shape = MaterialTheme.shapes.extraLarge,
        color = FtSheetChrome.containerColor,
        tonalElevation = FtElevation.tonal,
        // Non-modal: no scrim separates it from the map, so it casts a shadow (the modal sheet does not need one).
        shadowElevation = FtElevation.sheet,
    ) {
        Box {
            Column(Modifier.fillMaxWidth()) {
                Column(
                    if (onClose == null || !draggable) Modifier else Modifier.draggable(
                        orientation = Orientation.Vertical,
                        state = dragState,
                        onDragStopped = { velocity ->
                            if (drag.value > dismissPx || velocity > 1_000f) dismiss() else scope.launch { drag.animateTo(0f, tween(150)) }
                        },
                    ),
                ) {
                    if (onClose == null || !draggable) Spacer(Modifier.height(FtSpacing.m)) else FtSheetHandle(
                        label = pullLabel,
                        onClick = ::dismiss,
                        modifier = Modifier.semantics { testTag = FtMapSheetTags.HANDLE },
                    )
                    if (header != null) FtSheetHeader(onClose = if (onClose != null) ::dismiss else null, closeLabel = closeLabel, content = header)
                }
                val body = Modifier.weight(1f, fill = false).let { if (scrollContent) it.verticalScroll(rememberScrollState()) else it }
                Column(body) { content() }
                if (actions != null) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(start = FtSheetChrome.sidePadding, end = FtSheetChrome.sidePadding, top = FtSpacing.s, bottom = FtSpacing.l),
                        horizontalArrangement = actionsArrangement,
                        verticalArrangement = Arrangement.spacedBy(FtSpacing.xs),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) { actions() }
                }
            }
            if (header == null && onClose != null) FtSheetCloseButton(::dismiss, closeLabel, Modifier.align(Alignment.TopEnd).padding(FtSpacing.xs + FtSpacing.xxs))
        }
    }
}

/**
 * [FtMapSheet] with the standard header: optional [leading] glyph, [title] (a heading, two lines at most), [subtitle], then
 * the close button; [content] below it, [actions] (pill buttons, wrapping) at the bottom. [closeLabel] defaults to "Close".
 */
@Composable
fun FtMapDetailSheet(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    maxHeight: Dp = Dp.Unspecified,
    closeLabel: String = stringResource(R.string.ft_ds_sheet_close),
    actions: (@Composable FlowRowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    FtMapSheet(
        onClose = onClose,
        modifier = modifier,
        maxHeight = maxHeight,
        closeLabel = closeLabel,
        actions = actions,
        header = { FtSheetTitle(title, subtitle, leading) },
    ) {
        Column(Modifier.padding(start = FtSheetChrome.sidePadding, end = FtSheetChrome.sidePadding, top = FtSpacing.xs), verticalArrangement = Arrangement.spacedBy(FtSpacing.s)) { content() }
    }
}
