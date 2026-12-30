@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.components

import app.fieldtick.designsystem.FtAlertDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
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
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtOnContainerButton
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
        NoticeKind.INFO -> Icons.Rounded.Info
        NoticeKind.SUCCESS -> Icons.Rounded.CheckCircle
        NoticeKind.WARNING -> Icons.Rounded.WarningAmber
        NoticeKind.ERROR -> Icons.Rounded.ErrorOutline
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
      CompositionLocalProvider(LocalNoticeColors provides (container to content)) {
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
                    // Pill buttons, right-aligned and wrapping, like FtBanner (see [NoticeButton]).
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) { actions() }
                }
            }
        }
      }
    }
}

private val LocalNoticeColors = compositionLocalOf<Pair<Color, Color>?> { null }

/** Primary action of a [NoticeCard]: a filled pill in the card's own on-container colours (contrast-checked like FtBanner). */
@Composable
fun NoticeButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val (container, onContainer) = LocalNoticeColors.current
        ?: (MaterialTheme.colorScheme.surface to MaterialTheme.colorScheme.onSurface)
    FtOnContainerButton(onClick, container, onContainer, modifier, enabled, content)
}

/** Secondary action of a [NoticeCard]: outlined pill in the card's own on-container colours, 48 dp high. */
@Composable
fun NoticeTextButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val (container, onContainer) = LocalNoticeColors.current
        ?: (MaterialTheme.colorScheme.surface to MaterialTheme.colorScheme.onSurface)
    app.fieldtick.designsystem.FtOnContainerOutlinedButton(onClick, container, onContainer, modifier, content = content)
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
    icon: ImageVector? = Icons.Rounded.WarningAmber,
) {
    FtAlertDialog(
        onDismissRequest = onDismiss,
        icon = icon?.let { { Icon(it, contentDescription = null) } },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            FtDialogConfirmButton(onClick = { onConfirm(); onDismiss() }, destructive = destructive) { Text(confirmLabel) }
        },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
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
    val parsed = parsedNumber(text, parse)
    val error = when {
        text.isBlank() -> null
        parsed == null -> stringResource(R.string.error_not_a_number)
        else -> validate(parsed)
    }
    FtAlertDialog(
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
            FtDialogConfirmButton(
                onClick = { parsed?.let { onConfirm(it); onDismiss() } },
                enabled = parsed != null && error == null,
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * [parse] of [text], but only a finite result: "NaN" and "1e999" parse as doubles yet pass every `v < lo || v > hi`
 * range check (comparisons with NaN are false), so they must count as not a number.
 */
internal fun parsedNumber(text: String, parse: (String) -> Double?): Double? = parse(text)?.takeIf { it.isFinite() }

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
    /** Returns an error message for text that must not be saved yet; null when it is fine. */
    validate: (String) -> String? = { null },
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val error = validate(text.trim())
    FtAlertDialog(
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
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            FtDialogConfirmButton(onClick = { onConfirm(text.trim()); onDismiss() }, enabled = error == null) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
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
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
