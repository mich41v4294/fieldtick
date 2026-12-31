package app.fieldtick.live

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtMenu
import app.fieldtick.designsystem.FtMenuItem
import app.fieldtick.designsystem.FtStatusGlyph
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.displayName
import app.fieldtick.designsystem.soundProfileIcon
import app.fieldtick.designsystem.summary
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.SoundProfile
import app.fieldtick.model.SoundProfiles

/**
 * The sound chip of the status row: its icon shows the active quick sound profile, a tap opens the picker (a menu
 * anchored to the chip), a long press mutes or unmutes the ticks (the old one-tap Mute, kept for muscle memory; the
 * same action is the menu's first item and a TalkBack custom action, because long presses are hard with gloves).
 *
 * Mute stays what it always was: a temporary, unsaved switch that silences the ticks and tones only. Picking a profile
 * clears it. The profile is the lasting choice.
 */
@Composable
internal fun SoundProfileChip(
    audio: AudioUiState,
    onSelect: (String) -> Unit,
    onToggleMute: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val profile = audio.activeProfile()
    val warn = audio.muted || profile.alarms == AlarmSounds.OFF
    val icon = if (audio.muted) Icons.AutoMirrored.Rounded.VolumeOff else soundProfileIcon(profile.id)
    val description = stringResource(
        if (audio.muted) R.string.live_sound_chip_muted else R.string.live_sound_chip,
        profile.displayName(), audioRouteText(audio),
    )
    Box {
        FtStatusGlyph(
            icon, description,
            tint = if (warn) MaterialTheme.colorScheme.error else null,
            onTap = { open = true }, onClickLabel = stringResource(R.string.live_sound_choose),
            onLongTap = onToggleMute,
            onLongClickLabel = stringResource(if (audio.muted) R.string.live_sound_unmute else R.string.live_sound_mute),
        )
        FtMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.widthIn(min = 260.dp, max = 340.dp)) {
            SoundProfileMenuItems(
                audio = audio,
                onSelect = { open = false; onSelect(it) },
                onToggleMute = { open = false; onToggleMute() },
                onOpenSettings = { open = false; onOpenSettings() },
            )
        }
    }
}

internal fun AudioUiState.activeProfile(): SoundProfile =
    profiles.firstOrNull { it.id == profileId } ?: SoundProfiles.defaults().first { it.id == profileId }

/** The existing "Audio on ..." phrases of the old sound chip: where the sound goes right now. */
@Composable
private fun audioRouteText(a: AudioUiState): String = when {
    a.muted -> stringResource(R.string.live_status_audio_muted)
    a.route == AudioRoute.BLUETOOTH -> stringResource(R.string.live_status_audio_bt, a.routeName ?: stringResource(R.string.live_bluetooth))
    a.route == AudioRoute.WIRED -> stringResource(R.string.live_status_audio_wired)
    a.route == AudioRoute.PHONE_SPEAKER -> stringResource(R.string.live_status_audio_speaker)
    else -> stringResource(R.string.live_status_audio_none)
}

private fun routeIcon(a: AudioUiState): ImageVector = when {
    a.muted -> Icons.AutoMirrored.Rounded.VolumeOff
    a.route == AudioRoute.BLUETOOTH -> Icons.Rounded.Headphones
    a.route == AudioRoute.WIRED -> Icons.Rounded.Headset
    a.route == AudioRoute.PHONE_SPEAKER -> Icons.AutoMirrored.Rounded.VolumeUp
    else -> Icons.Rounded.VolumeOff
}

/**
 * The menu: where the sound goes now, one row per profile (name, what sounds, check on the active one), then Mute and
 * Sound settings. Separate from the popup so tests and screenshots can render it.
 */
@Composable
internal fun SoundProfileMenuItems(
    audio: AudioUiState,
    onSelect: (String) -> Unit,
    onToggleMute: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val tokens = LocalLiveTokens.current
    val rowHeight = maxOf(56.dp, tokens.touch)
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(routeIcon(audio), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            audioRouteText(audio),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    audio.profiles.forEach { p ->
        val active = p.id == audio.profileId
        FtMenuItem(
            text = {
                Column {
                    Text(
                        p.displayName(),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    Text(
                        p.summary(),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (p.alarms == AlarmSounds.OFF) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            onClick = { onSelect(p.id) },
            leadingIcon = { Icon(soundProfileIcon(p.id), null, tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) },
            trailingIcon = if (active) {
                { Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) }
            } else null,
            modifier = Modifier.heightIn(min = rowHeight).semantics(mergeDescendants = true) {
                role = Role.RadioButton
                selected = active
            },
        )
    }
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
    FtMenuItem(
        text = { Text(stringResource(if (audio.muted) R.string.live_sound_unmute else R.string.live_sound_mute)) },
        leadingIcon = { Icon(if (audio.muted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff, null) },
        onClick = onToggleMute,
        modifier = Modifier.heightIn(min = tokens.touch),
    )
    FtMenuItem(
        text = { Text(stringResource(R.string.live_sound_settings)) },
        leadingIcon = { Icon(Icons.Rounded.Settings, null) },
        onClick = onOpenSettings,
        modifier = Modifier.heightIn(min = tokens.touch),
    )
}

/**
 * Persistent warning while no alarm can sound: the active profile has alarm sounds off (reachable only by editing a
 * profile), or the user muted everything ([muted]; the button then unmutes).
 * Says exactly what stays: banners, the alarm notification and the watch.
 */
@Composable
internal fun SoundAlarmsOffCard(profile: SoundProfile, onChange: () -> Unit, modifier: Modifier = Modifier, muted: Boolean = false) {
    val tokens = LocalLiveTokens.current
    val palette = levelPalette(AlarmLevel.WARNING)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = palette.soft,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(if (tokens.sunlight) tokens.outline else 1.dp, palette.strong),
    ) {
        // Text first, full width next to the icon; the action sits below it (text, then button, for TalkBack).
        Column(Modifier.padding(horizontal = tokens.pad, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.AutoMirrored.Rounded.VolumeOff, null, Modifier.size(24.dp), tint = palette.strong)
                Text(
                    if (muted) stringResource(R.string.live_sound_muted_warning) else stringResource(R.string.live_sound_alarms_off, profile.displayName()),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            FtTonalButton(onClick = onChange, modifier = Modifier.align(Alignment.End).heightIn(min = tokens.touch)) {
                // Muted: one tap brings the sound back.
                Text(stringResource(if (muted) R.string.live_sound_unmute else R.string.live_sound_alarms_off_fix))
            }
        }
    }
}
