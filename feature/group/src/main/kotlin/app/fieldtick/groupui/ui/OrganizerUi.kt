package app.fieldtick.groupui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.fieldtick.groupui.R
import app.fieldtick.groupui.model.HistoryChoice
import app.fieldtick.groupui.model.MemberUi
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/** Organizer actions on one member (GROUP_MODE.md 16), each confirmed in plain words before it runs. */
enum class OrganizerAction { PROMOTE, DEMOTE, STEP_DOWN, HAND_OVER }

/** The member-menu entries an organizer gets for [m] (none for a member who is not an organizer, or for somebody gone). */
@Composable
internal fun organizerMenu(m: MemberUi, iAmOrganizer: Boolean, organizerCount: Int, onPick: (OrganizerAction) -> Unit): List<Pair<String, () -> Unit>> {
    if (!iAmOrganizer || !m.active) return emptyList()
    return buildList {
        if (m.isMe) {
            // never the last organizer: it must make someone else organizer first (the guard of 16.1)
            if (organizerCount > 1) add(stringResource(R.string.ft_grp_step_down) to { onPick(OrganizerAction.STEP_DOWN) })
        } else if (m.isOrganizer) {
            add(stringResource(R.string.ft_grp_demote) to { onPick(OrganizerAction.DEMOTE) })
        } else {
            add(stringResource(R.string.ft_grp_promote) to { onPick(OrganizerAction.PROMOTE) })
            add(stringResource(R.string.ft_grp_hand_over) to { onPick(OrganizerAction.HAND_OVER) })
        }
    }
}

@Composable
internal fun OrganizerConfirm(action: OrganizerAction, m: MemberUi, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val (title, body, confirm) = when (action) {
        OrganizerAction.PROMOTE -> Triple(stringResource(R.string.ft_grp_promote_title, m.name), stringResource(R.string.ft_grp_promote_body, m.name), stringResource(R.string.ft_grp_promote))
        OrganizerAction.DEMOTE -> Triple(stringResource(R.string.ft_grp_demote_title, m.name), stringResource(R.string.ft_grp_demote_body, m.name), stringResource(R.string.ft_grp_demote))
        OrganizerAction.STEP_DOWN -> Triple(stringResource(R.string.ft_grp_step_down_title), stringResource(R.string.ft_grp_step_down_body), stringResource(R.string.ft_grp_step_down))
        OrganizerAction.HAND_OVER -> Triple(stringResource(R.string.ft_grp_hand_over_title, m.name), stringResource(R.string.ft_grp_hand_over_body, m.name), stringResource(R.string.ft_grp_hand_over_confirm))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { FtDialogConfirmButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.ft_grp_cancel)) } },
    )
}

/** "Organizers: Alex, Jana" under the member list header. */
@Composable
internal fun OrganizersLine(names: List<String>) {
    if (names.isEmpty()) return
    Text(
        stringResource(R.string.ft_grp_organizers_line, names.joinToString(", ")),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

/**
 * What a new member may read of the group's past (history sharing, GROUP_MODE.md 16.5): only from now on, the last day / 7 / 30 days,
 * a custom number of days or outings, or everything. Radio rows (one choice), a custom row with a number and a days/outings switch.
 */
@Composable
internal fun HistoryChoiceSelector(title: String, choice: HistoryChoice, onChoice: (HistoryChoice) -> Unit, onColor: Color = MaterialTheme.colorScheme.onSurface) {
    val custom = choice is HistoryChoice.Outings || (choice is HistoryChoice.Days && choice !in HistoryChoice.presets)
    var customDays by rememberSaveable { mutableStateOf(choice !is HistoryChoice.Outings) }
    var customText by rememberSaveable { mutableStateOf(when (choice) { is HistoryChoice.Days -> choice.days.toString(); is HistoryChoice.Outings -> choice.count.toString(); else -> "3" }) }
    fun customChoice(days: Boolean = customDays, text: String = customText): HistoryChoice {
        val n = text.filter { it.isDigit() }.take(3).toIntOrNull()?.coerceIn(1, HistoryChoice.MAX_CUSTOM) ?: 1
        return if (days) HistoryChoice.Days(n) else HistoryChoice.Outings(n)
    }
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = onColor)
        val rows = listOf(
            HistoryChoice.None to stringResource(R.string.ft_grp_history_none),
            HistoryChoice.Days(1) to stringResource(R.string.ft_grp_history_day),
            HistoryChoice.Days(7) to stringResource(R.string.ft_grp_history_week),
            HistoryChoice.Days(30) to stringResource(R.string.ft_grp_history_month),
            HistoryChoice.All to stringResource(R.string.ft_grp_history_all),
        )
        for ((c, label) in rows) ChoiceRow(label, selected = !custom && choice == c, onColor = onColor) { onChoice(c) }
        ChoiceRow(stringResource(R.string.ft_grp_history_custom), selected = custom, onColor = onColor) { onChoice(customChoice()) }
        if (custom) Row(Modifier.fillMaxWidth().padding(start = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = customText, singleLine = true,
                onValueChange = { t -> customText = t.filter { it.isDigit() }.take(3); onChoice(customChoice(text = customText)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                label = { Text(stringResource(R.string.ft_grp_history_number)) },
                modifier = Modifier.weight(1f),
            )
            SingleChoiceSegmentedButtonRow(Modifier.weight(1.4f)) {
                SegmentedButton(selected = customDays, onClick = { customDays = true; onChoice(customChoice(days = true)) }, shape = SegmentedButtonDefaults.itemShape(0, 2)) {
                    Text(stringResource(R.string.ft_grp_history_unit_days))
                }
                SegmentedButton(selected = !customDays, onClick = { customDays = false; onChoice(customChoice(days = false)) }, shape = SegmentedButtonDefaults.itemShape(1, 2)) {
                    Text(stringResource(R.string.ft_grp_history_unit_outings))
                }
            }
        }
        if (custom) Text(
            when (val c = choice) {
                is HistoryChoice.Outings -> pluralStringResource(R.plurals.ft_grp_history_custom_outings, c.count, c.count)
                is HistoryChoice.Days -> pluralStringResource(R.plurals.ft_grp_history_custom_days, c.days, c.days)
                HistoryChoice.None, HistoryChoice.All -> "" // not "custom": never shown
            },
            style = MaterialTheme.typography.bodySmall, color = onColor, modifier = Modifier.padding(start = 48.dp),
        )
        Text(stringResource(R.string.ft_grp_history_note), style = MaterialTheme.typography.bodySmall, color = onColor)
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, onColor: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = selected, onClick = onClick, role = Role.RadioButton),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge, color = onColor, modifier = Modifier.padding(start = 12.dp))
    }
}
