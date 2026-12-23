package app.fieldtick.live

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AddLocationAlt
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.model.LinkState

/**
 * Expressive floating toolbar with the field actions: Mute, Announce, Set background, and
 * "Mark find" as the FAB (the action you want with the phone half out of the pocket, so it
 * gets the biggest target). Horizontal at the bottom, or vertical on the end edge in short
 * landscape layouts.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LiveToolbar(state: LiveUiState, actions: LiveActions, vertical: Boolean, modifier: Modifier = Modifier) {
    val tokens = LocalLiveTokens.current
    val colors = if (tokens.sunlight) {
        FloatingToolbarDefaults.standardFloatingToolbarColors(
            toolbarContainerColor = MaterialTheme.colorScheme.surface,
            toolbarContentColor = MaterialTheme.colorScheme.onSurface,
            fabContainerColor = MaterialTheme.colorScheme.onSurface,
            fabContentColor = MaterialTheme.colorScheme.surface,
        )
    } else FloatingToolbarDefaults.vibrantFloatingToolbarColors()
    val toolbarModifier = modifier.then(
        if (tokens.sunlight) Modifier.border(BorderStroke(tokens.outline, MaterialTheme.colorScheme.onSurface), FloatingToolbarDefaults.ContainerShape)
        else Modifier,
    )
    val markFind = stringResource(R.string.live_mark_find)
    val fab: @Composable () -> Unit = {
        val fabModifier = Modifier
            .size(if (tokens.glove) 80.dp else 64.dp)
            .semantics { contentDescription = markFind }
        val icon: @Composable () -> Unit = { Icon(Icons.Rounded.AddLocationAlt, null, Modifier.size(tokens.iconSize + 4.dp)) }
        if (tokens.sunlight) {
            FloatingToolbarDefaults.StandardFloatingActionButton(onClick = actions.onMarkFind, modifier = fabModifier, content = icon)
        } else {
            FloatingToolbarDefaults.VibrantFloatingActionButton(onClick = actions.onMarkFind, modifier = fabModifier, content = icon)
        }
    }
    if (vertical) {
        VerticalFloatingToolbar(expanded = true, floatingActionButton = fab, modifier = toolbarModifier, colors = colors) {
            ToolbarItems(state, actions)
        }
    } else {
        HorizontalFloatingToolbar(expanded = true, floatingActionButton = fab, modifier = toolbarModifier, colors = colors) {
            ToolbarItems(state, actions)
        }
    }
}

@Composable
private fun ToolbarItems(state: LiveUiState, actions: LiveActions) {
    val tokens = LocalLiveTokens.current
    val muted = state.audio.muted
    val muteLabel = stringResource(R.string.live_mute)
    FilledIconToggleButton(
        checked = muted,
        onCheckedChange = { actions.onToggleMute() },
        // Constant label; the toggle's on/off state tells TalkBack whether sound is muted.
        modifier = Modifier.size(tokens.touch).semantics { contentDescription = muteLabel },
        colors = IconButtonDefaults.filledIconToggleButtonColors(
            containerColor = Color.Transparent,
            contentColor = LocalContentColor.current,
            checkedContainerColor = MaterialTheme.colorScheme.errorContainer,
            checkedContentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Icon(if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, null, Modifier.size(tokens.iconSize))
    }
    ToolbarAction(Icons.Rounded.RecordVoiceOver, stringResource(R.string.live_announce), actions.onAnnounce)
    ToolbarAction(
        Icons.Rounded.Landscape,
        stringResource(R.string.live_set_background),
        actions.onSetBackground,
        enabled = state.background.phase != BackgroundPhase.CAPTURING && state.link.state == LinkState.CONNECTED,
    )
}

@Composable
private fun ToolbarAction(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    val tokens = LocalLiveTokens.current
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(tokens.touch)) {
        Icon(icon, label, Modifier.size(tokens.iconSize))
    }
}
