@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.graphics.Shape

/**
 * Dropdown menu of the app: the Material 3 menu with the sunlight outline (a white menu on a white page would
 * disappear). Fill it with [FtMenuItem]s; separate groups with `HorizontalDivider()`.
 */
@Composable
fun FtMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    shape: Shape = MenuDefaults.shape,
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        offset = offset,
        shape = shape,
        border = ftSunlightBorder(),
        content = content,
    )
}

/**
 * One entry of an [FtMenu]: a label, an optional leading icon (decorative, pass `contentDescription = null`) and an
 * optional trailing hint. [destructive] paints label and icon in the error colour (delete, remove); the item keeps
 * the 48 dp (56 dp in glove mode) touch target.
 */
@Composable
fun FtMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
) {
    val error = MaterialTheme.colorScheme.error
    DropdownMenuItem(
        text = text,
        onClick = onClick,
        modifier = modifier.ftTouchTarget(),
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        enabled = enabled,
        colors = if (destructive) MenuDefaults.itemColors(textColor = error, leadingIconColor = error, trailingIconColor = error) else MenuDefaults.itemColors(),
        interactionSource = interactionSource,
    )
}

/**
 * Dialog around a date or date-range picker. The buttons are the caller's [FtDialogConfirmButton] and
 * [FtDialogDismissButton] (pill buttons); [content] is a `DatePicker` or `DateRangePicker`.
 */
@Composable
fun FtDatePickerDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    DatePickerDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        colors = DatePickerDefaults.colors(),
        content = content,
    )
}
