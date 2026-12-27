@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.fieldtick.groupui.R
import app.fieldtick.groupui.model.GroupPalette
import app.fieldtick.groupui.vm.CreateGroupUiState

/** Create a group: its name, your display name and colour, and what is shared (consent copy). */
@Composable
fun CreateGroupScreen(
    state: CreateGroupUiState,
    onBack: () -> Unit,
    onGroupName: (String) -> Unit,
    onDisplayName: (String) -> Unit,
    onColour: (Int) -> Unit,
    onCreate: () -> Unit,
    onCreated: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(state.createdGroupId) { state.createdGroupId?.let(onCreated) }
    GroupScaffold(stringResource(R.string.ft_grp_create_title), onBack, modifier) { pad ->
        Column(
            Modifier.padding(pad).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            OutlinedTextField(
                value = state.groupName, onValueChange = onGroupName, singleLine = true,
                label = { Text(stringResource(R.string.ft_grp_group_name)) },
                supportingText = { Text(stringResource(R.string.ft_grp_group_name_hint)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            IdentityFields(state.displayName, state.colourArgb, onDisplayName, onColour)
            ConsentCard()
            if (state.error) Text(stringResource(R.string.ft_grp_create_failed), color = MaterialTheme.colorScheme.error)
            Button(onClick = onCreate, enabled = state.canCreate, modifier = Modifier.fillMaxWidth()) {
                if (state.busy) LoadingIndicator(Modifier.size(24.dp)) else Text(stringResource(R.string.ft_grp_create_action))
            }
        }
    }
}

/** Display name and colour (used by create, join and settings). */
@Composable
internal fun IdentityFields(name: String, colourArgb: Int, onName: (String) -> Unit, onColour: (Int) -> Unit, modifier: Modifier = Modifier, nameEnabled: Boolean = true) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = name, onValueChange = onName, singleLine = true, enabled = nameEnabled,
            label = { Text(stringResource(R.string.ft_grp_display_name)) },
            supportingText = { Text(stringResource(R.string.ft_grp_display_name_hint)) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(R.string.ft_grp_colour), style = MaterialTheme.typography.titleSmall)
        ColourPicker(colourArgb, onColour)
    }
}

@Composable
internal fun ColourPicker(selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GroupPalette.colours.forEachIndexed { i, argb ->
            val c = Color(argb)
            val isSel = argb == selected
            val label = stringResource(R.string.ft_grp_colour_n, i + 1)
            Box(
                Modifier.size(48.dp).clip(CircleShape)
                    .clickable(onClick = { onSelect(argb) })
                    .semantics { role = Role.RadioButton; this.selected = isSel; contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(36.dp).clip(CircleShape).background(c)
                        .border(BorderStroke(if (isSel) 3.dp else 1.dp, if (isSel) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSel) Icon(Icons.Outlined.Check, contentDescription = null, tint = if (c.luminance() > 0.5f) Color.Black else Color.White)
                }
            }
        }
    }
}

/** What is shared, with whom, when, and how to stop (design section 10). */
@Composable
internal fun ConsentCard(modifier: Modifier = Modifier) {
    InfoCard(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.ft_grp_consent_title), style = MaterialTheme.typography.titleSmall)
            }
            Text(stringResource(R.string.ft_grp_consent_what), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.ft_grp_consent_who), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.ft_grp_consent_when), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.ft_grp_consent_stop), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
