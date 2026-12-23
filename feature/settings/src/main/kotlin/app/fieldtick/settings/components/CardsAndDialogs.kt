@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.fieldtick.settings.R

enum class NoticeKind { INFO, SUCCESS, WARNING, ERROR }

/**
 * A tonal card explaining something (hint, warning, error). Colours come from the theme so the
 * sunlight scheme stays high-contrast.
 */
@Composable
fun NoticeCard(
    kind: NoticeKind,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    icon: ImageVector = when (kind) {
        NoticeKind.INFO -> Icons.Outlined.Info
        NoticeKind.SUCCESS -> Icons.Outlined.CheckCircle
        NoticeKind.WARNING -> Icons.Outlined.WarningAmber
        NoticeKind.ERROR -> Icons.Outlined.ErrorOutline
    },
    actions: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val (container, content) = when (kind) {
        NoticeKind.INFO -> cs.secondaryContainer to cs.onSecondaryContainer
        NoticeKind.SUCCESS -> cs.primaryContainer to cs.onPrimaryContainer
        NoticeKind.WARNING -> cs.tertiaryContainer to cs.onTertiaryContainer
        NoticeKind.ERROR -> cs.errorContainer to cs.onErrorContainer
    }
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (body != null) {
                    Spacer(Modifier.size(4.dp))
                    Text(body, style = MaterialTheme.typography.bodyMedium)
                }
                if (actions != null) {
                    Spacer(Modifier.size(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
                }
            }
        }
    }
}

/** Confirmation for destructive or irreversible actions. */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = true,
    icon: ImageVector? = Icons.Outlined.WarningAmber,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = icon?.let { { Icon(it, contentDescription = null) } },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(); onDismiss() },
                colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.textButtonColors(),
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * Numeric input dialog. [validate] receives the parsed value and returns an error message or
 * null; the dialog only confirms valid input. Accepts both decimal comma and point.
 */
@Composable
fun NumberInputDialog(
    title: String,
    initial: String,
    unit: String?,
    parse: (String) -> Double?,
    validate: (Double) -> String?,
    onConfirm: (Double) -> Unit,
    onDismiss: () -> Unit,
    supporting: String? = null,
    decimal: Boolean = true,
) {
    // The current value starts selected, so typing replaces it (the cursor used to sit before it).
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(selectedAll(initial)) }
    val text = field.text
    val parsed = parse(text)
    val error = when {
        text.isBlank() -> null
        parsed == null -> stringResource(R.string.error_not_a_number)
        else -> validate(parsed)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                if (supporting != null) {
                    Text(supporting, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.size(12.dp))
                }
                NumberField(field, { field = it }, unit, error, decimal)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { parsed?.let { onConfirm(it); onDismiss() } },
                enabled = parsed != null && error == null,
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** [text] with all of it selected. */
internal fun selectedAll(text: String) = TextFieldValue(text, selection = TextRange(0, text.length))

/** The number field of [NumberInputDialog]: focused on first show, so the selected value is replaced by typing. */
@Composable
internal fun NumberField(field: TextFieldValue, onChange: (TextFieldValue) -> Unit, unit: String?, error: String?, decimal: Boolean) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    OutlinedTextField(
        value = field,
        onValueChange = onChange,
        singleLine = true,
        suffix = unit?.let { { Text(it) } },
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
}

@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    supporting: String? = null,
    placeholder: String? = null,
    maxLength: Int = 60,
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                if (supporting != null) {
                    Text(supporting, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.size(12.dp))
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.length <= maxLength) text = it },
                    singleLine = true,
                    placeholder = placeholder?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text.trim()); onDismiss() }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Radio-list dialog for longer single-choice lists (TTS engine, language). */
@Composable
fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    selected: T?,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    supporting: (@Composable (T) -> String?)? = null,
    enabled: (T) -> Boolean = { true },
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(options) { option ->
                    val on = enabled(option)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .selectable(
                                selected = option == selected,
                                enabled = on,
                                role = Role.RadioButton,
                                onClick = { onSelect(option); onDismiss() },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = option == selected, onClick = null, enabled = on)
                        Spacer(Modifier.size(12.dp))
                        Column {
                            Text(
                                label(option),
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (on) Color.Unspecified else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                            )
                            val sub = supporting?.invoke(option)
                            if (sub != null) {
                                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
