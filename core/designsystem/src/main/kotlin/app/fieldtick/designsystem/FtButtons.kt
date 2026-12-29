@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription

/** Emphasis of a button in an [FtButtonRow]; [Text] is a plain text button (lowest emphasis, no container). */
enum class FtButtonKind { Filled, Tonal, Outlined, Text }

/** One action of an [FtButtonRow]. */
data class FtAction(
    val label: String,
    val onClick: () -> Unit,
    val kind: FtButtonKind = FtButtonKind.Tonal,
    val icon: ImageVector? = null,
    val enabled: Boolean = true,
)

/**
 * Related actions in an expressive [ButtonGroup]: buttons that squash their neighbours while pressed
 * and spill into an overflow menu when they do not fit (large fonts, narrow screens).
 */
@Composable
fun FtButtonRow(actions: List<FtAction>, modifier: Modifier = Modifier) {
    ButtonGroup(
        overflowIndicator = { menuState ->
            IconButton(onClick = { if (menuState.isShowing) menuState.dismiss() else menuState.show() }) {
                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.ft_ds_more_actions))
            }
        },
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween.coerceAtLeast(FtSpacing.s)),
    ) {
        actions.forEach { action ->
            customItem(
                buttonGroupContent = {
                    val source = remember { MutableInteractionSource() }
                    val m = Modifier.animateWidth(source)
                    val content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
                        if (action.icon != null) {
                            Icon(action.icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                            androidx.compose.foundation.layout.Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        }
                        Text(action.label, maxLines = 1)
                    }
                    when (action.kind) {
                        FtButtonKind.Filled -> Button(action.onClick, m, enabled = action.enabled, interactionSource = source, content = content)
                        FtButtonKind.Tonal -> FilledTonalButton(action.onClick, m, enabled = action.enabled, interactionSource = source, content = content)
                        FtButtonKind.Outlined -> OutlinedButton(action.onClick, m, enabled = action.enabled, interactionSource = source, content = content)
                        FtButtonKind.Text -> TextButton(action.onClick, m, enabled = action.enabled, interactionSource = source, content = content)
                    }
                },
                menuContent = { state ->
                    DropdownMenuItem(
                        text = { Text(action.label) },
                        enabled = action.enabled,
                        onClick = { action.onClick(); state.dismiss() },
                    )
                },
            )
        }
    }
}
