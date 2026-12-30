package app.fieldtick.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp

/**
 * The look shared by [FtModalSheet] (modal, scrim) and [FtMapSheet] (non-modal over the map): container colour, side
 * padding, drag handle and header. Only behaviour differs between the two: the modal sheet is dismissed by the system,
 * the map sheet draws its own shadow (nothing dims the map behind it) and its own pull-down gesture.
 */
internal object FtSheetChrome {
    /** Side padding of the header, body and actions. */
    val sidePadding: Dp = FtSpacing.l
    /** Container colour of both sheets. */
    val containerColor: Color
        @Composable get() = MaterialTheme.colorScheme.surfaceContainerLow
}

/** The drag handle bar in a full-width strip of [ftMinTouchTarget] (48 dp, 56 dp in glove mode) height; [onClick] (when set) makes it a button that closes the sheet, [label] is its TalkBack text.
 * [onTap] is a touch-only tap handler without semantics, for [FtModalSheet]: Material3 already wraps the drag handle slot in
 * its own clickable node (expand/collapse/dismiss actions), and a second clickable of the same bounds would fail the accessibility duplicate-bounds check. */
@Composable
internal fun FtSheetHandle(label: String, onClick: (() -> Unit)?, modifier: Modifier = Modifier, onTap: (() -> Unit)? = null) {
    Box(
        modifier
            .fillMaxWidth()
            .height(ftMinTouchTarget())
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .let { if (onTap != null) it.pointerInput(onTap) { detectTapGestures { onTap() } } else it }
            .semantics {
                contentDescription = label
                if (onClick != null) role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier.size(width = FtSize.sheetHandleWidth, height = FtSize.sheetHandleHeight),
        ) {}
    }
}

/** The close button of a sheet (48 dp, 56 dp in glove mode). */
@Composable
internal fun FtSheetCloseButton(onClick: () -> Unit, label: String, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier.size(ftMinTouchTarget())) {
        Icon(Icons.Rounded.Close, contentDescription = label)
    }
}

/** Header row: your [content] (usually [FtSheetTitle]), then the close button when [onClose] is set. */
@Composable
internal fun FtSheetHeader(onClose: (() -> Unit)?, closeLabel: String, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = FtSheetChrome.sidePadding, end = if (onClose != null) FtSpacing.s else FtSheetChrome.sidePadding),
        verticalAlignment = Alignment.Top,
    ) {
        content()
        if (onClose != null) FtSheetCloseButton(onClose, closeLabel)
    }
}

/** Standard header content: optional [leading] glyph, [title] (a heading, two lines at most) and [subtitle]. */
@Composable
internal fun RowScope.FtSheetTitle(title: String, subtitle: String? = null, leading: (@Composable () -> Unit)? = null) {
    if (leading != null) {
        Box(Modifier.padding(top = FtSpacing.xs, end = FtSpacing.m)) { leading() }
    }
    Column(
        Modifier.weight(1f).padding(top = FtSpacing.xs + FtSpacing.xxs, bottom = FtSpacing.xs).semantics(mergeDescendants = true) { heading() },
        verticalArrangement = Arrangement.spacedBy(FtSpacing.xxs),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
