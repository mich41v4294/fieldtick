@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** A secondary (outlined pill) action of an [FtBanner], shown left of the primary one. */
class FtBannerAction(val label: String, val onClick: () -> Unit)

/**
 * Inline message with an optional action and dismiss button. Errors are announced to TalkBack as
 * they appear. Use for state that needs attention while the user stays on the screen; use a snackbar
 * for transient confirmation. [icon] defaults to the tone's icon; pass `null` for a plain info line.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FtBanner(
    message: String,
    modifier: Modifier = Modifier,
    tone: FtTone = FtTone.Neutral,
    title: String? = null,
    icon: ImageVector? = ftToneIcon(tone),
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryActions: List<FtBannerAction> = emptyList(),
    onDismiss: (() -> Unit)? = null,
) {
    val colors = ftToneColors(tone)
    Surface(
        modifier = modifier.fillMaxWidth().then(
            if (tone == FtTone.Error || tone == FtTone.Warn) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        ),
        shape = MaterialTheme.shapes.large,
        color = colors.container,
        contentColor = colors.content,
        border = ftSunlightBorder(),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            // Leading icon and dismiss button are centred on the first text line (20 dp line height).
            if (icon != null) {
                Icon(
                    icon, contentDescription = null, tint = colors.accent,
                    modifier = Modifier.padding(start = FtSpacing.l, top = FtSpacing.m).size(FtSize.iconSmall),
                )
            }
            Column(
                Modifier.weight(1f).padding(start = if (icon != null) FtSpacing.m else FtSpacing.l, end = FtSpacing.s, top = FtSpacing.m, bottom = FtSpacing.m),
                verticalArrangement = Arrangement.spacedBy(FtSpacing.xs),
            ) {
                if (title != null) Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
                Text(message, style = MaterialTheme.typography.bodyMedium)
                if ((actionLabel != null && onAction != null) || secondaryActions.isNotEmpty()) {
                    // Pill buttons in the banner's own on-container colours (contrast checked by FtButtonDefaultsContrastTest);
                    // they wrap to a second row instead of overflowing the card.
                    FlowRow(
                        Modifier.fillMaxWidth().padding(top = FtSpacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(FtSpacing.s, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(FtSpacing.xs),
                    ) {
                        secondaryActions.forEach { a ->
                            FtOnContainerOutlinedButton(
                                onClick = a.onClick, container = colors.container, onContainer = colors.content,
                            ) { Text(a.label, fontWeight = FontWeight.Medium) }
                        }
                        if (actionLabel != null && onAction != null) {
                            FtOnContainerButton(onClick = onAction, container = colors.container, onContainer = colors.content) {
                                Text(actionLabel, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
            if (onDismiss != null) {
                IconButton(onClick = onDismiss, modifier = Modifier.padding(top = FtSpacing.xs, end = FtSpacing.xs).size(FtSize.compactButton)) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.ft_ds_dismiss), modifier = Modifier.size(FtSize.iconSmall))
                }
            }
        }
    }
}

/** Stacks banners with the standard 8 dp gap. */
@Composable
fun FtBannerStack(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(FtSpacing.s), content = content)
}
