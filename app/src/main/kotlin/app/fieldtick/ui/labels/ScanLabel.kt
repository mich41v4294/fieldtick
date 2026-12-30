package app.fieldtick.ui.labels

import app.fieldtick.designsystem.FtAlertDialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.qr.FindScan
import app.fieldtick.qr.FindScanOutcome
import app.fieldtick.qr.QrScannerScreen
import app.fieldtick.qr.ScanVerdict
import app.fieldtick.ui.records.RecordsStore
import kotlinx.coroutines.launch
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

/**
 * "Scan label": the camera scanner for FieldTick sample labels. A valid label opens its find, a label whose find is
 * not on this phone explains that (a friend's sample, or deleted), anything else is ignored with a short notice.
 * A label ID can also be typed (no camera, or a worn-out QR code).
 *
 * @param findIdForUuid database id of the find with that UUID, or null.
 * @param allFindUuids database id to UUID of every find (typed lookup).
 * @param onOpenFind called once with the database id; the caller leaves the scanner.
 */
@Composable
fun ScanLabelScreen(
    findIdForUuid: suspend (String) -> Long?,
    allFindUuids: suspend () -> Map<Long, String>,
    onOpenFind: (Long) -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val lookup by rememberUpdatedState(findIdForUuid)
    val all by rememberUpdatedState(allFindUuids)
    val open by rememberUpdatedState(onOpenFind)
    var notHere by remember { mutableStateOf<String?>(null) }
    var typing by rememberSaveable { mutableStateOf(false) }
    var ambiguous by remember { mutableStateOf(false) }
    // Bumped to start scanning again after a "not on this phone" notice.
    var session by remember { mutableIntStateOf(0) }
    val notLabel = stringResource(R.string.lbl_not_a_label)

    fun handle(outcome: FindScanOutcome?) {
        when (outcome) {
            is FindScanOutcome.Open -> open(outcome.findId)
            is FindScanOutcome.NotOnThisPhone -> notHere = outcome.labelId
            is FindScanOutcome.Ambiguous -> ambiguous = true
            else -> Unit
        }
    }

    QrScannerScreen(
        title = stringResource(R.string.lbl_scan_title),
        hint = stringResource(R.string.lbl_scan_hint),
        onClose = onClose,
        scanSession = session,
        onDecoded = { text ->
            // Only a well-formed FieldTick label is ever acted on; a stranger's QR code is told "not a label".
            val verdict = FindScan.verdict(text, notLabel)
            if (verdict == ScanVerdict.Accept) scope.launch { handle(FindScan.resolve(text) { lookup(it) }) }
            verdict
        },
        extraActions = {
            FilledTonalButton(onClick = { typing = true }, modifier = Modifier.heightIn(min = 72.dp)) {
                Icon(Icons.Rounded.Keyboard, null, Modifier.size(24.dp))
                Text(stringResource(R.string.lbl_type_id), modifier = Modifier.padding(start = 8.dp))
            }
        },
    )

    notHere?.let { label ->
        LabelNotHereDialog(label, onScanAgain = { notHere = null; session++ }, onClose = { notHere = null; onClose() })
    }
    if (ambiguous) {
        FtAlertDialog(
            onDismissRequest = { ambiguous = false; session++ },
            text = { Text(stringResource(R.string.lbl_ambiguous)) },
            confirmButton = { FtDialogConfirmButton(onClick = { ambiguous = false; session++ }) { Text(stringResource(R.string.lbl_ok)) } },
        )
    }
    if (typing) {
        TypeLabelDialog(
            onDismiss = { typing = false },
            onSubmit = { text, onInvalid ->
                scope.launch {
                    val outcome = FindScan.resolveTyped(text, all())
                    if (outcome == null) {
                        onInvalid()
                    } else {
                        typing = false
                        handle(outcome)
                    }
                }
            },
        )
    }
}

/** "This find isn't on this phone": a friend's sample, or one deleted here. Shared by the scanner and deep links. */
@Composable
fun LabelNotHereDialog(labelId: String, onScanAgain: (() -> Unit)?, onClose: () -> Unit) {
    FtAlertDialog(
        onDismissRequest = onScanAgain ?: onClose,
        icon = { Icon(Icons.Rounded.QrCode2, null) },
        title = { Text(stringResource(R.string.lbl_not_here_title)) },
        text = { Text(stringResource(R.string.lbl_not_here_body, labelId)) },
        confirmButton = {
            if (onScanAgain != null) {
                FtDialogConfirmButton(onClick = onScanAgain) { Text(stringResource(R.string.lbl_scan_again)) }
            } else {
                FtTonalButton(onClick = onClose) { Text(stringResource(R.string.lbl_ok)) }
            }
        },
        dismissButton = if (onScanAgain != null) ({ FtDialogDismissButton(onClick = onClose) { Text(stringResource(R.string.lbl_close)) } }) else null,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TypeLabelDialog(onDismiss: () -> Unit, onSubmit: (text: String, onInvalid: () -> Unit) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lbl_type_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(24); invalid = false },
                    singleLine = true,
                    isError = invalid,
                    label = { Text(stringResource(R.string.lbl_type_label)) },
                    placeholder = { Text("FT-7K3P-Q9XM") },
                    supportingText = if (invalid) ({ Text(stringResource(R.string.lbl_type_invalid)) }) else null,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.lbl_type_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { FtDialogConfirmButton(onClick = { onSubmit(text) { invalid = true } }, enabled = text.isNotBlank()) { Text(stringResource(R.string.lbl_type_open)) } },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.lbl_cancel)) } },
    )
}

/** The scanner route over the process-wide records store. */
@Composable
fun ScanLabelRoute(onOpenFind: (Long) -> Unit, onClose: () -> Unit) {
    val store: RecordsStore = app.fieldtick.ui.records.rememberRecordsDeps().store
    ScanLabelScreen(
        findIdForUuid = { store.findIdForUuid(it) },
        allFindUuids = { store.findUuids() },
        onOpenFind = onOpenFind,
        onClose = onClose,
    )
}
