package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign

/**
 * Compact empty state for sheets, cards and short lists: a 24 dp icon and a sentence next to each other, no illustration.
 * Use [FtEmptyState] for a whole screen. Say what to do next ("Add a printer"), not just what is missing.
 */
@Composable
fun FtEmptyHint(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Rounded.Inbox,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = FtSpacing.l, vertical = FtSpacing.m),
        horizontalArrangement = Arrangement.spacedBy(FtSpacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(FtSize.icon))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
    }
}

/**
 * Something failed: an error icon, the [message] (what happened and what to do) and, when [onRetry] is given,
 * one pill button. Announced to TalkBack as it appears. The loading counterpart is [FtLoadingRow] (inline) or a centred [FtLoadingIndicator].
 */
@Composable
fun FtErrorState(
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    retryLabel: String = stringResource(R.string.ft_ds_retry),
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = FtSpacing.xl, vertical = FtSpacing.xl).semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(FtSpacing.m),
    ) {
        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(FtSize.iconLarge))
        Text(message, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        if (onRetry != null) FtTonalButton(onClick = onRetry) { Text(retryLabel) }
    }
}
