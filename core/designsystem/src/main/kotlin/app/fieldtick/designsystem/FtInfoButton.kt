package app.fieldtick.designsystem

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * The "what does this mean?" affordance for jargon (σ, χ², "net at contact"): a small info icon next to the term that opens
 * a short plain-language explanation in a dialog. The icon is a full 48 dp target and is announced as "What does <term>
 * mean?". Keep [body] to one or two sentences.
 *
 * @param title the term, also the dialog title
 */
@Composable
fun FtInfoButton(title: String, body: String, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = modifier) {
        Icon(
            Icons.Rounded.Info,
            contentDescription = stringResource(R.string.ft_ds_info_about, title),
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = { FtDialogConfirmButton(onClick = { open = false }) { Text(stringResource(R.string.ft_ds_info_close)) } },
        )
    }
}
