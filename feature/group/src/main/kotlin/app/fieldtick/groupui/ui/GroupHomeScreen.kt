@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.SignalWifiOff
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAvatar
import app.fieldtick.designsystem.FtIconButton
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtSectionHeader
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.groupui.R
import app.fieldtick.groupui.model.GroupAvailability
import app.fieldtick.groupui.model.GroupSummaryUi
import app.fieldtick.groupui.vm.GroupHomeUiState
import app.fieldtick.designsystem.FtTonalButton

/** Group home: your groups, create, join. Also the explanation when Nearby is missing or the build has no group mode. */
@Composable
fun GroupHomeScreen(
    state: GroupHomeUiState,
    onBack: () -> Unit,
    onCreate: () -> Unit,
    onJoin: () -> Unit,
    onOpenGroup: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    /** A past group's leaderboards (by its pseudonymous key). */
    onOpenPast: (groupKey: String) -> Unit = {},
    /** The answers to "Delete friends' data from this group?" (by group id). */
    onKeepFriendsData: (groupId: String) -> Unit = {},
    onDeleteFriendsData: (groupId: String) -> Unit = {},
) {
    var asking by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
    asking?.let { id ->
        FriendsDataDialog(
            onKeep = { asking = null; onKeepFriendsData(id) },
            onDelete = { asking = null; onDeleteFriendsData(id) },
            onDismiss = { asking = null },
        )
    }
    GroupScaffold(
        title = stringResource(R.string.ft_grp_title),
        onBack = onBack,
        modifier = modifier,
        actions = {
            FtIconButton(Icons.Rounded.Settings, stringResource(R.string.ft_grp_settings_title), onClick = onOpenSettings)
        },
    ) { pad ->
        LazyColumn(
            modifier = Modifier.padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp),
        ) {
            if (state.availability == GroupAvailability.NOT_IN_BUILD) {
                item { InfoCard { Text(stringResource(R.string.ft_grp_not_ready), style = MaterialTheme.typography.bodyLarge) } }
                return@LazyColumn
            }
            items(state.notices, key = { "n" + it.groupKey }) { g ->
                PastGroupNotice(g, onKeep = { g.id?.let(onKeepFriendsData) }, onDelete = { g.id?.let(onDeleteFriendsData) })
            }
            item { IntroCard(showFull = state.groups.isEmpty() && state.pastGroups.isEmpty()) }
            if (state.nearbyMissing) item { NearbyMissingCard() }
            item {
                Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FtPrimaryButton(onClick = onCreate, modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 56.dp)) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.ft_grp_create), modifier = Modifier.padding(start = 8.dp))
                    }
                    FtTonalButton(onClick = onJoin, modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 56.dp)) {
                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.ft_grp_join), modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
            if (state.groups.isNotEmpty()) item { FtSectionHeader(stringResource(R.string.ft_grp_your_groups), padding = PaddingValues(vertical = FtSpacing.s)) }
            items(state.groups, key = { it.id }) { g -> GroupRow(g, onClick = { onOpenGroup(g.id) }) }
            if (state.pastGroups.isNotEmpty()) item {
                PastGroupsSection(state.pastGroups, onOpen = { onOpenPast(it.groupKey) }, onDelete = { g -> asking = g.id })
            }
        }
    }
}

@Composable
private fun IntroCard(showFull: Boolean) {
    var more by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    InfoCard(container = MaterialTheme.colorScheme.primaryContainer) {
        val on = MaterialTheme.colorScheme.onPrimaryContainer
        Text(stringResource(R.string.ft_grp_intro_title), style = MaterialTheme.typography.titleLarge, color = on)
        IntroPoint(Icons.Rounded.CloudOff, R.string.ft_grp_intro_p1, on)
        IntroPoint(Icons.Rounded.Lock, R.string.ft_grp_intro_p2, on)
        IntroPoint(Icons.Rounded.SignalWifiOff, R.string.ft_grp_intro_p3, on)
        if (more) {
            Text(stringResource(R.string.ft_grp_intro_body), style = MaterialTheme.typography.bodyMedium, color = on)
        }
        app.fieldtick.designsystem.FtOnContainerOutlinedButton(
            onClick = { more = !more },
            container = MaterialTheme.colorScheme.primaryContainer,
            onContainer = on,
        ) { Text(stringResource(if (more) R.string.ft_grp_intro_less else R.string.ft_grp_intro_more)) }
    }
}

@Composable
private fun IntroPoint(icon: androidx.compose.ui.graphics.vector.ImageVector, text: Int, tint: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(icon, contentDescription = null, tint = tint)
        Text(stringResource(text), style = MaterialTheme.typography.bodyLarge, color = tint)
    }
}

/** "Nearby needs Google Play services": explains the Wi-Fi / hotspot route for GrapheneOS and similar phones. */
@Composable
internal fun NearbyMissingCard(modifier: Modifier = Modifier) {
    InfoCard(modifier, container = MaterialTheme.colorScheme.secondaryContainer) {
        Text(stringResource(R.string.ft_grp_nearby_missing_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
        Text(stringResource(R.string.ft_grp_nearby_missing_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

@Composable
private fun GroupRow(g: GroupSummaryUi, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).semantics { role = Role.Button },
    ) {
        ListItem(
            headlineContent = { Text(g.name, maxLines = 1) },
            supportingContent = {
                Column {
                    Text(pluralStringResource(R.plurals.ft_grp_members_count, g.memberCount, g.memberCount))
                    g.activeOutingName?.let { Text(stringResource(R.string.ft_grp_outing_running, it), color = MaterialTheme.colorScheme.primary) }
                }
            },
            leadingContent = {
                FtAvatar(
                    initials = g.name.trim().take(1).uppercase().ifEmpty { "?" }, color = MaterialTheme.colorScheme.secondaryContainer,
                    size = 48.dp, shapeSeed = g.id.hashCode(),
                )
            },
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        )
    }
}
