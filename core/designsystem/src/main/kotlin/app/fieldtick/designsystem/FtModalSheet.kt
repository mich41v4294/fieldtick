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
import kotlinx.coroutines.launch

/**
 * The standard modal bottom sheet (scrim, drag handle, swipe down or back to dismiss): fully expanded as soon as it opens,
 * the content scrolls when it is taller than the screen, same chrome as [FtMapSheet] (handle, container, header), system-bar insets handled by the sheet.
 * Use it for pickers, forms and settings panels. Map windows that must leave the map usable use [FtMapSheet] instead.
 *
 * @param title optional heading, announced as a heading
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FtModalSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        containerColor = FtSheetChrome.containerColor,
        tonalElevation = FtElevation.tonal,
        dragHandle = {
            FtSheetHandle(
                label = stringResource(R.string.ft_ds_sheet_pull_down),
                onClick = { scope.launch { sheetState.hide() }.invokeOnCompletion { onDismissRequest() } },
            )
        },
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = FtSpacing.l)) {
            if (title != null) FtSheetHeader(onClose = null, closeLabel = "") { FtSheetTitle(title) }
            Column(Modifier.padding(horizontal = FtSheetChrome.sidePadding)) { content() }
        }
    }
}
