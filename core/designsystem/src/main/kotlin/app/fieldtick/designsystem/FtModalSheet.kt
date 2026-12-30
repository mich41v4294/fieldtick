package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * The standard modal bottom sheet (scrim, drag handle, swipe down or back to dismiss): fully expanded as soon as it opens,
 * the content scrolls when it is taller than the screen, same chrome as [FtMapSheet] (handle, container, header), system-bar insets handled by the sheet.
 * Use it for pickers, forms and settings panels. Map windows that must leave the map usable use [FtMapSheet] instead.
 *
 * @param title optional heading, announced as a heading
 * @param scrollContent false when the content scrolls itself or pins actions below a scrolling body (`Modifier.weight(1f, fill = false)`
 *   inside [content] works then); the default wraps [content] in a vertical scroll
 * @param padContent false when the content already pads itself (shared "content" composables that screenshot tests draw on their own)
 * @param showHandle false only for landscape phones, where the handle row would waste scarce height
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FtModalSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    scrollContent: Boolean = true,
    padContent: Boolean = true,
    showHandle: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    FtModalSheet(
        onDismissRequest = onDismissRequest,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = modifier,
        title = title,
        scrollContent = scrollContent,
        padContent = padContent,
        showHandle = showHandle,
        content = content,
    )
}

/**
 * [FtModalSheet] with a caller-owned [sheetState], for the few sheets that must hide themselves with an animation before
 * leaving the composition or guard against dismissal (`confirmValueChange`). Needs the Material 3 opt-in because [SheetState] is experimental.
 */
@ExperimentalMaterial3Api
@Composable
fun FtModalSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    modifier: Modifier = Modifier,
    title: String? = null,
    scrollContent: Boolean = true,
    padContent: Boolean = true,
    showHandle: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        containerColor = FtSheetChrome.containerColor,
        tonalElevation = FtElevation.tonal,
        dragHandle = if (!showHandle) null else ({
            FtSheetHandle(
                label = stringResource(R.string.ft_ds_sheet_pull_down),
                onClick = null,
                onTap = { scope.launch { sheetState.hide() }.invokeOnCompletion { onDismissRequest() } },
            )
        }),
    ) {
        val outer = Modifier.weight(1f, fill = false).let { if (scrollContent) it.verticalScroll(rememberScrollState()) else it }
        Column(outer.padding(bottom = if (padContent) FtSpacing.l else 0.dp)) {
            if (title != null) FtSheetHeader(onClose = null, closeLabel = "") { FtSheetTitle(title) }
            Column(if (padContent) Modifier.padding(horizontal = FtSheetChrome.sidePadding) else Modifier) { content() }
        }
    }
}
