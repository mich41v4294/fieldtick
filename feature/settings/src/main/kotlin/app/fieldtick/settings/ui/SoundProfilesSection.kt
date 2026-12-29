@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.alarmsLabel
import app.fieldtick.designsystem.displayName
import app.fieldtick.designsystem.soundProfileIcon
import app.fieldtick.designsystem.summary
import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.SoundProfile
import app.fieldtick.model.SoundProfiles
import app.fieldtick.settings.R
import app.fieldtick.settings.components.GroupScope
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.RowIcon

/**
 * The "Quick profiles" rows of Settings › Sound and speech: pick the active profile and edit what each one switches on
 * (ticks, voice readings, alarm sounds), its name, order and whether the Live picker lists it. Profiles only mask the
 * settings below; see [SoundProfiles.effective].
 */
internal fun GroupScope.soundProfileRows(au: AudioConfig, set: (AudioConfig) -> Unit, onEdit: (String) -> Unit) {
    val all = SoundProfiles.all(au)
    val active = SoundProfiles.resolve(au).id
    all.forEach { p ->
        row { shapes ->
            SegmentedListItem(
                selected = p.id == active,
                onClick = { set(au.copy(soundProfile = p.id)) },
                shapes = shapes,
                leadingContent = { RadioButton(selected = p.id == active, onClick = null) },
                trailingContent = {
                    IconButton(onClick = { onEdit(p.id) }) {
                        Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.sound_profile_edit, p.displayName()))
                    }
                },
                supportingContent = {
                    Text(
                        if (p.hidden) stringResource(R.string.sound_profile_summary_hidden, p.summary()) else p.summary(),
                        color = if (p.alarms == AlarmSounds.OFF) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            ) { Text(p.displayName()) }
        }
    }
    row { shapes ->
        NavRow(
            shapes, stringResource(R.string.sound_profiles_reset),
            onClick = { set(au.copy(soundProfiles = "")) },
            summary = stringResource(R.string.sound_profiles_reset_summary),
            leading = { RowIcon(Icons.Rounded.RestartAlt) },
            enabled = au.soundProfiles.isNotEmpty(),
            showChevron = false,
        )
    }
}

/** Applies an edit of [updated] (and a move of [move] places) to the stored profile list. */
internal fun AudioConfig.withEditedProfile(updated: SoundProfile, move: Int): AudioConfig {
    val list = SoundProfiles.all(this).toMutableList()
    val from = list.indexOfFirst { it.id == updated.id }
    if (from < 0) return this
    list.removeAt(from)
    list.add((from + move).coerceIn(0, list.size), updated)
    return SoundProfiles.update(this, list)
}

@Composable
internal fun SoundProfileDialog(au: AudioConfig, id: String, onSave: (SoundProfile, Int) -> Unit, onDismiss: () -> Unit) {
    val all = SoundProfiles.all(au)
    val index = all.indexOfFirst { it.id == id }
    val original = all.getOrNull(index) ?: return
    var name by rememberSaveable(id) { mutableStateOf(original.name) }
    var ticks by rememberSaveable(id) { mutableStateOf(original.ticks) }
    var voice by rememberSaveable(id) { mutableStateOf(original.voice) }
    var alarms by rememberSaveable(id) { mutableStateOf(original.alarms) }
    var shown by rememberSaveable(id) { mutableStateOf(!original.hidden) }
    var move by rememberSaveable(id) { mutableIntStateOf(0) }
    val position = index + move
    val builtIn = original.copy(name = "").displayName()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sound_profile_dialog_title)) },
        text = {
            // Scrolls: at large font sizes the editor is taller than a phone in landscape.
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= SoundProfiles.MAX_NAME) name = it.filter { c -> c != '|' && c != '\n' && c != '\t' } },
                    singleLine = true,
                    label = { Text(stringResource(R.string.sound_profile_name)) },
                    placeholder = { Text(builtIn) },
                    supportingText = { Text(stringResource(R.string.sound_profile_name_hint, builtIn)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                ProfileSwitch(stringResource(R.string.sound_profile_ticks), stringResource(R.string.sound_profile_ticks_summary), ticks) { ticks = it }
                ProfileSwitch(stringResource(R.string.sound_profile_voice), stringResource(R.string.sound_profile_voice_summary), voice) { voice = it }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.sound_profile_alarms), style = MaterialTheme.typography.bodyLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AlarmSounds.entries.reversed().forEach { option ->
                            FilterChip(
                                selected = alarms == option,
                                onClick = { alarms = option },
                                label = { Text(alarmsLabel(option)) },
                                leadingIcon = if (alarms == option) {
                                    { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                                } else null,
                            )
                        }
                    }
                    Text(
                        stringResource(if (alarms == AlarmSounds.OFF) R.string.sound_profile_alarms_off_warning else R.string.sound_profile_alarms_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (alarms == AlarmSounds.OFF) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ProfileSwitch(stringResource(R.string.sound_profile_show), stringResource(R.string.sound_profile_show_summary), shown) { shown = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.sound_profile_order), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    IconButton(onClick = { move -= 1 }, enabled = position > 0) {
                        Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = stringResource(R.string.sound_profile_move_up))
                    }
                    IconButton(onClick = { move += 1 }, enabled = position < all.lastIndex) {
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(R.string.sound_profile_move_down))
                    }
                }
            }
        },
        confirmButton = {
            FtDialogConfirmButton(onClick = {
                onSave(original.copy(name = SoundProfiles.sanitizeName(name), ticks = ticks, voice = voice, alarms = alarms, hidden = !shown), move)
                onDismiss()
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun ProfileSwitch(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.semantics { role = Role.Switch })
    }
}
