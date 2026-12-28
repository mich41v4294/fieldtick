package app.fieldtick.designsystem

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.SoundProfile
import app.fieldtick.model.SoundProfileIds

/**
 * How a quick sound profile looks, shared by the Live picker and the Settings editor so both name, describe and
 * mark a profile the same way.
 */

/** The user's own name, else the localised built-in one. */
@Composable
fun SoundProfile.displayName(): String = name.ifBlank { stringResource(builtInNameRes(id)) }

/** Whether [name] is the built-in name (no custom one). */
val SoundProfile.hasBuiltInName: Boolean get() = name.isBlank()

/** One line of what sounds under this profile, generated from its components so an edited profile stays truthful. */
@Composable
fun SoundProfile.summary(): String {
    val parts = buildList {
        if (ticks) add(stringResource(R.string.ft_ds_profile_part_ticks))
        if (voice) add(stringResource(R.string.ft_ds_profile_part_voice))
        add(alarmsLabel(alarms))
    }
    // "Nothing sounds" is only the right wording when not even an alarm may sound.
    return if (!ticks && !voice && alarms == AlarmSounds.OFF) stringResource(R.string.ft_ds_profile_part_nothing) else parts.joinToString(" · ")
}

@Composable
fun alarmsLabel(sounds: AlarmSounds): String = stringResource(
    when (sounds) {
        AlarmSounds.ALL -> R.string.ft_ds_profile_alarms_all
        AlarmSounds.CRITICAL -> R.string.ft_ds_profile_alarms_critical
        AlarmSounds.OFF -> R.string.ft_ds_profile_alarms_off
    },
)

/** The profile's icon: by identity, so renaming or editing it does not change what the user learned to look for. */
fun soundProfileIcon(id: String): ImageVector = when (id) {
    SoundProfileIds.SILENT -> Icons.AutoMirrored.Rounded.VolumeOff
    SoundProfileIds.ALERTS -> Icons.Rounded.NotificationsActive
    SoundProfileIds.TICKS -> Icons.Rounded.GraphicEq
    else -> Icons.Rounded.Hearing
}

private fun builtInNameRes(id: String): Int = when (id) {
    SoundProfileIds.SILENT -> R.string.ft_ds_profile_silent
    SoundProfileIds.ALERTS -> R.string.ft_ds_profile_alerts
    SoundProfileIds.TICKS -> R.string.ft_ds_profile_ticks
    else -> R.string.ft_ds_profile_ticks_voice
}
