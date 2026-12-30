package app.fieldtick.live

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AddLocationAlt
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.model.LinkState
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/**
 * Expressive floating toolbar with the field actions: Mute, Announce, Set background, and
 * "Mark find" as the FAB (the action you want with the phone half out of the pocket, so it
 * gets the biggest target). Horizontal at the bottom, or vertical on the end edge in short
 * landscape layouts.
 *
 * While a survey runs, a "Stop survey" FAB of exactly the same size and shape as "Mark find"
 * sits right after it on the same line (portrait: to its right; vertical landscape toolbar:
 * directly below it). It asks for confirmation, since it is a small icon next to a button that
 * gets tapped constantly, often with gloves.
 *
 * [compact] (narrow phones in portrait, short landscape) trims glove-mode sizes so the whole
 * group still fits on a 360 dp wide screen.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun LiveToolbar(
    state: LiveUiState,
    actions: LiveActions,
    vertical: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val tokens = LocalLiveTokens.current
    val colors = if (tokens.sunlight) {
        FloatingToolbarDefaults.standardFloatingToolbarColors(
            toolbarContainerColor = MaterialTheme.colorScheme.surface,
            toolbarContentColor = MaterialTheme.colorScheme.onSurface,
            fabContainerColor = MaterialTheme.colorScheme.onSurface,
            fabContentColor = MaterialTheme.colorScheme.surface,
        )
    } else FloatingToolbarDefaults.vibrantFloatingToolbarColors()
    val toolbarModifier = if (tokens.sunlight) {
        Modifier.border(BorderStroke(tokens.outline, MaterialTheme.colorScheme.onSurface), FloatingToolbarDefaults.ContainerShape)
    } else Modifier
    // Glove mode enlarges everything; on tight layouts the secondary actions drop back to the
    // 48 dp minimum and the two FABs to 72 dp so [toolbar][Mark find][Stop survey] still fits.
    val fabSize = if (!tokens.glove) 64.dp else if (compact) 72.dp else 80.dp
    val itemSize = if (tokens.glove && compact) 48.dp else tokens.touch
    val markFind = stringResource(R.string.live_mark_find)
    // The toolbar decides the size of its FAB (it clamps the requested one), so Stop survey copies the size the
    // Mark find FAB actually got instead of assuming [fabSize].
    var markFindSize by remember { mutableStateOf(IntSize.Zero) }
    val fab: @Composable () -> Unit = {
        val fabModifier = Modifier
            .size(fabSize)
            .onSizeChanged { markFindSize = it }
            .semantics { contentDescription = markFind }
        val icon: @Composable () -> Unit = { Icon(Icons.Rounded.AddLocationAlt, null, Modifier.size(tokens.iconSize + 4.dp)) }
        if (tokens.sunlight) {
            FloatingToolbarDefaults.StandardFloatingActionButton(onClick = actions.onMarkFind, modifier = fabModifier, content = icon)
        } else {
            FloatingToolbarDefaults.VibrantFloatingActionButton(onClick = actions.onMarkFind, modifier = fabModifier, content = icon)
        }
    }
    var confirmStop by remember { mutableStateOf(false) }
    // A destructive button must not sit within a missed tap of "Mark find": extra room while a survey runs.
    val stopGap = if (!state.surveying) ToolbarGap else if (compact) StopGapCompact else StopGap
    val toolbar: @Composable () -> Unit = {
        if (vertical) {
            VerticalFloatingToolbar(expanded = true, floatingActionButton = fab, modifier = toolbarModifier, colors = colors) {
                ToolbarItems(state, actions, itemSize)
            }
        } else {
            HorizontalFloatingToolbar(expanded = true, floatingActionButton = fab, modifier = toolbarModifier, colors = colors) {
                ToolbarItems(state, actions, itemSize)
            }
        }
    }
    val stop: @Composable () -> Unit = {
        if (state.surveying) {
            StopSurveyFab(
                onClick = { confirmStop = true },
                width = with(LocalDensity.current) { markFindSize.width.takeIf { it > 0 }?.toDp() } ?: fabSize,
                height = with(LocalDensity.current) { markFindSize.height.takeIf { it > 0 }?.toDp() } ?: fabSize,
                sunlight = tokens.sunlight,
                tooltipPosition = if (vertical) TooltipAnchorPosition.Start else TooltipAnchorPosition.Above,
            )
        }
    }
    if (vertical) {
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(stopGap)) {
            toolbar()
            stop()
        }
    } else {
        Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(stopGap)) {
            toolbar()
            stop()
        }
    }
    if (confirmStop && state.surveying) {
        FtAlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(stringResource(R.string.live_stop_survey_confirm_title)) },
            text = { Text(stringResource(R.string.live_stop_survey_confirm_body)) },
            confirmButton = {
                FtDialogConfirmButton(onClick = { confirmStop = false; actions.onStopSurvey() }) {
                    Text(stringResource(R.string.live_stop_survey_confirm))
                }
            },
            dismissButton = {
                FtDialogDismissButton(onClick = { confirmStop = false }) { Text(stringResource(R.string.live_cancel)) }
            },
        )
    }
}

private val ToolbarGap = 8.dp
private val StopGap = 24.dp
private val StopGapCompact = 14.dp

/**
 * Icon-only "Stop survey" FAB: same size and shape as the toolbar's "Mark find" FAB (it is the
 * same [FloatingToolbarDefaults] FAB with error colour roles). The label is the content
 * description and a long-press tooltip.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun StopSurveyFab(onClick: () -> Unit, width: Dp, height: Dp, sunlight: Boolean, tooltipPosition: TooltipAnchorPosition) {
    val tokens = LocalLiveTokens.current
    val label = stringResource(R.string.live_stop_survey)
    val scheme = MaterialTheme.colorScheme
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(tooltipPosition),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        FloatingToolbarDefaults.StandardFloatingActionButton(
            onClick = onClick,
            modifier = Modifier.size(width, height).semantics { contentDescription = label },
            // Sunlight: the strongest error pair for contrast; otherwise the tonal container.
            containerColor = if (sunlight) scheme.error else scheme.errorContainer,
            contentColor = if (sunlight) scheme.onError else scheme.onErrorContainer,
        ) {
            // Not the square "stop" of the recording button: this one disconnects the detector too.
            Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(tokens.iconSize + 4.dp))
        }
    }
}

@Composable
private fun ToolbarItems(state: LiveUiState, actions: LiveActions, itemSize: Dp) {
    val tokens = LocalLiveTokens.current
    val muted = state.audio.muted
    val muteLabel = stringResource(R.string.live_mute)
    FilledIconToggleButton(
        checked = muted,
        onCheckedChange = { actions.onToggleMute() },
        // Constant label; the toggle's on/off state tells TalkBack whether sound is muted.
        modifier = Modifier.size(itemSize).semantics { contentDescription = muteLabel },
        colors = IconButtonDefaults.filledIconToggleButtonColors(
            containerColor = Color.Transparent,
            contentColor = LocalContentColor.current,
            checkedContainerColor = MaterialTheme.colorScheme.errorContainer,
            checkedContentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Icon(if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, null, Modifier.size(tokens.iconSize))
    }
    val connected = state.link.state == LinkState.CONNECTED
    // Announce speaks the live reading and Set background samples the live detector: both need a connection.
    ToolbarAction(Icons.Rounded.RecordVoiceOver, stringResource(R.string.live_announce), actions.onAnnounce, itemSize, enabled = connected)
    ToolbarAction(
        Icons.Rounded.Landscape,
        stringResource(R.string.live_set_background),
        actions.onSetBackground,
        itemSize,
        enabled = state.background.phase != BackgroundPhase.CAPTURING && connected,
    )
}

@Composable
private fun ToolbarAction(icon: ImageVector, label: String, onClick: () -> Unit, size: Dp, enabled: Boolean = true) {
    val tokens = LocalLiveTokens.current
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(size).semantics { contentDescription = label },
    ) {
        Icon(icon, null, Modifier.size(tokens.iconSize))
    }
}
