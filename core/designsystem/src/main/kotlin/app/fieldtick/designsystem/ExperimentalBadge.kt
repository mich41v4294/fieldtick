package app.fieldtick.designsystem

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp

/**
 * Small tertiary-container label that marks a detector driver (or capability) as experimental, for pickers
 * and list rows. Long-pressing it shows [contentDescription] as a tooltip. [contentDescription] replaces the visible word for TalkBack so the
 * row reads e.g. "Experimental support, not yet verified on real hardware" instead of a bare "Experimental".
 * Stable detectors get no badge at all.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExperimentalBadge(
    text: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    /** When set the badge is a button (for example "Not working? Request support"); it still shows the tooltip on long press. */
    onClick: (() -> Unit)? = null,
) {
    TooltipBox(
        modifier = modifier,
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(contentDescription) } },
        state = rememberTooltipState(),
    ) {
        val label: @Composable () -> Unit = {
            Text(text, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
        }
        if (onClick == null) {
            Surface(
                modifier = Modifier.clearAndSetSemantics { this.contentDescription = contentDescription },
                shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                content = label,
            )
        } else {
            Surface(
                onClick = onClick,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clearAndSetSemantics {
                        this.contentDescription = contentDescription
                        role = Role.Button
                    },
                shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                content = label,
            )
        }
    }
}
