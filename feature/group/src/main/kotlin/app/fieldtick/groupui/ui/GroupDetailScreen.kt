@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui.ui

import app.fieldtick.designsystem.FtAlertDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtOnContainerButton
import app.fieldtick.designsystem.FtOnContainerOutlinedButton
import app.fieldtick.designsystem.FtNavRow
import app.fieldtick.designsystem.FtRowGroup
import app.fieldtick.designsystem.FtStatusChip
import app.fieldtick.designsystem.FtTone
import androidx.compose.material3.ButtonDefaults
import app.fieldtick.groupui.R
import app.fieldtick.groupui.model.Freshness
import app.fieldtick.groupui.model.GroupDetailUi
import app.fieldtick.groupui.model.GroupFormat
import app.fieldtick.groupui.model.MemberUi
import app.fieldtick.groupui.model.OutingPhase
import app.fieldtick.groupui.model.TransportKind
import app.fieldtick.groupui.model.TransportProblem
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.vm.GroupDetailScreenState
import app.fieldtick.groupui.vm.GroupMessage
import kotlinx.coroutines.flow.Flow
import app.fieldtick.designsystem.FtDestructiveButton
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

data class GroupDetailActions(
    val onBack: () -> Unit = {},
    val onInvite: () -> Unit = {},
    val onShowOnMap: (memberId: String?) -> Unit = {},
    val onStartOuting: (name: String, linkSession: Boolean) -> Unit = { _, _ -> },
    val onJoinOuting: (outingId: String, linkSession: Boolean) -> Unit = { _, _ -> },
    val onLeaveOuting: (outingId: String) -> Unit = {},
    val onOpenSession: (sessionId: Long) -> Unit = {},
    val onSharing: (Boolean) -> Unit = {},
    val onConfirmMember: (memberId: String) -> Unit = {},
    /** "Share my position" without a detector (a location foreground service); the route handles the permission. */
    val onObserver: (Boolean) -> Unit = {},
    val onRemoveMember: (memberId: String) -> Unit = {},
    /** Leave; the argument is the answer to "Delete friends' data from this group?", asked before. */
    val onLeaveGroup: (deleteFriendsData: Boolean) -> Unit = {},
    val onDissolve: (deleteFriendsData: Boolean) -> Unit = {},
    /** Opens the leaderboards of the group; with an outing id the running outing is shown first. */
    val onOpenLeaderboard: (outingId: String?) -> Unit = {},
    /** Opens the map with the list of sweep proposals I declined ("Not now"), where one can still be accepted. */
    val onOpenProposals: () -> Unit = {},
    /** "Try again" / close on the banner of a failed action. */
    val onRetry: () -> Unit = {},
    val onDismissFailure: () -> Unit = {},
    /** Asks for the Nearby devices permission (the sync card offers it when Nearby waits for it). */
    val onAllowNearby: () -> Unit = {},
    /** Organizer actions (GROUP_MODE.md 16): make a member organizer, take the role back (myself: step down), hand over. */
    val onPromote: (memberId: String) -> Unit = {},
    val onDemote: (memberId: String) -> Unit = {},
    val onHandOver: (memberId: String) -> Unit = {},
    /** Any organizer: end the running outing for everyone (asked first). */
    val onEndOutingForEveryone: (outingId: String) -> Unit = {},
)

/** Group detail: sync status, the outing (start / join / stop), members with their state, invite, leave. */
@Composable
fun GroupDetailScreen(
    state: GroupDetailScreenState,
    actions: GroupDetailActions,
    messages: Flow<GroupMessage>,
    modifier: Modifier = Modifier,
    /** The name suggested for a new outing (e.g. today's date); the user can change it. */
    suggestedOutingName: String = "",
    /** True when a local survey session is running, so "link it to the outing" is meaningful. */
    sessionRunning: Boolean = false,
    /** True while the position-only foreground service runs. */
    observerActive: Boolean = false,
) {
    val snackbar = remember { SnackbarHostState() }
    val texts = mapOf(
        GroupMessage.OUTING_STARTED to stringResource(R.string.ft_grp_msg_outing_started),
        GroupMessage.OUTING_JOINED to stringResource(R.string.ft_grp_msg_outing_joined),
        GroupMessage.OUTING_LEFT to stringResource(R.string.ft_grp_msg_outing_left),
        GroupMessage.MEMBER_REMOVED to stringResource(R.string.ft_grp_msg_member_removed),
        GroupMessage.MEMBER_CONFIRMED to stringResource(R.string.ft_grp_msg_confirmed),
        GroupMessage.LEFT_GROUP to stringResource(R.string.ft_grp_msg_left_group),
        GroupMessage.GROUP_DISSOLVED to stringResource(R.string.ft_grp_msg_dissolved),
        GroupMessage.GROUP_FULL to stringResource(R.string.ft_grp_msg_full),
        GroupMessage.NOT_ALLOWED to stringResource(R.string.ft_grp_msg_not_allowed),
        GroupMessage.FAILED to stringResource(R.string.ft_grp_msg_failed),
        GroupMessage.PROMOTED to stringResource(R.string.ft_grp_msg_promoted),
        GroupMessage.DEMOTED to stringResource(R.string.ft_grp_msg_demoted),
        GroupMessage.HANDED_OVER to stringResource(R.string.ft_grp_msg_handed_over),
        GroupMessage.LAST_ORGANIZER to stringResource(R.string.ft_grp_last_organizer),
        GroupMessage.OUTING_ENDED to stringResource(R.string.ft_grp_msg_outing_ended),
    )
    LaunchedEffect(messages) { messages.collect { m -> texts[m]?.let { snackbar.showSnackbar(it) } } }

    val detail = state.detail
    GroupScaffold(detail?.name ?: stringResource(R.string.ft_grp_title), actions.onBack, modifier, snackbar) { pad ->
        if (detail == null) {
            Column(Modifier.padding(pad).fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!state.loaded) LoadingIndicator(Modifier.size(48.dp)) else Text(stringResource(R.string.ft_grp_gone))
            }
            return@GroupScaffold
        }
        DetailList(detail, state.busy, actions, pad, suggestedOutingName, sessionRunning, observerActive, state.failed)
    }
}

@Composable
private fun DetailList(
    d: GroupDetailUi, busy: Boolean, a: GroupDetailActions, pad: PaddingValues, suggestedOutingName: String, sessionRunning: Boolean, observerActive: Boolean,
    failed: Boolean = false,
) {
    var removing by remember { mutableStateOf<MemberUi?>(null) }
    var roleChange by remember { mutableStateOf<Pair<OrganizerAction, MemberUi>?>(null) }
    var endForAll by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    var confirmDissolve by rememberSaveable { mutableStateOf(false) }
    var startDialog by rememberSaveable { mutableStateOf(false) }
    // After "Leave" / "Dissolve" is confirmed: the question about friends' data, then the action (the screen closes right after it).
    var askData by rememberSaveable { mutableStateOf<String?>(null) }
    // The other running outing whose "Join" was tapped while I take part in [GroupDetailUi.outing]: "Switch to …?" first.
    var switchTo by rememberSaveable { mutableStateOf<String?>(null) }
    val now = nowMs()

    LazyColumn(
        modifier = Modifier.padding(pad).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        if (failed) item {
            FtBanner(
                message = stringResource(R.string.ft_grp_msg_failed), tone = FtTone.Error,
                actionLabel = stringResource(R.string.ft_grp_try_again), onAction = a.onRetry, onDismiss = a.onDismissFailure,
            )
        }
        item { SyncCard(d, a) }
        if (d.rekeyNeeded && d.iAmOrganizer) item {
            InfoCard(container = MaterialTheme.colorScheme.tertiaryContainer) {
                Text(stringResource(R.string.ft_grp_rekey_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                Text(stringResource(R.string.ft_grp_rekey_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
            }
        }
        if (d.iAmOrganizer) items(d.suspects, key = { "s" + it.id }) { m ->
            FtBanner(
                title = stringResource(R.string.ft_grp_suspect_title, m.name),
                message = stringResource(R.string.ft_grp_suspect_body, m.name),
                tone = FtTone.Warn,
                actionLabel = stringResource(R.string.ft_grp_suspect_confirm),
                onAction = { a.onConfirmMember(m.id) },
            )
        }
        item { OutingCard(d, busy, a, sessionRunning, observerActive, onStart = { startDialog = true }) }
        // an organizer can end the outing for everyone, also from home (GROUP_MODE.md 16.1)
        d.outing?.takeIf { d.iAmOrganizer && it.phase == OutingPhase.ACTIVE }?.let { o ->
            item {
                FtOnContainerOutlinedButton(
                    onClick = { endForAll = o.id }, container = MaterialTheme.colorScheme.surface, onContainer = MaterialTheme.colorScheme.onSurface,
                    enabled = !busy, destructive = true, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.ft_grp_end_outing_all)) }
            }
        }
        // A split group runs two outings at once; a phone takes part in one at a time, so joining another is a switch (asked first).
        items(d.otherOutings, key = { "o" + it.id }) { o ->
            OtherOutingCard(o, busy, onJoin = { if (d.outing?.joined == true) switchTo = o.id else a.onJoinOuting(o.id, true) })
        }
        item {
            FtRowGroup {
                row { shapes ->
                    FtNavRow(
                        title = stringResource(R.string.ft_grp_lb_open), summary = stringResource(R.string.ft_grp_lb_summary),
                        onClick = { a.onOpenLeaderboard(d.outing?.id) }, shapes = shapes,
                    )
                }
                if (d.declinedProposals > 0) row { shapes ->
                    FtNavRow(
                        title = stringResource(R.string.ft_grp_proposals_row, d.declinedProposals),
                        summary = stringResource(R.string.ft_grp_proposals_row_summary),
                        onClick = a.onOpenProposals, shapes = shapes,
                    )
                }
            }
        }
        item { SectionLabel(pluralStringResource(R.plurals.ft_grp_members_header, d.members.size, d.members.size, d.maxMembers)) }
        item { OrganizersLine(d.organizers.map { it.name }) }
        items(d.members, key = { it.id }) { m ->
            MemberRow(
                m, now,
                canRemove = d.iAmOrganizer && !m.isMe,
                onClick = { a.onShowOnMap(m.id) },
                onRemove = { removing = m },
                extraActions = organizerMenu(m, d.iAmOrganizer, d.organizers.size) { act -> roleChange = act to m },
            )
        }
        item {
            FilledTonalButton(onClick = a.onInvite, enabled = !d.full, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(if (d.full) R.string.ft_grp_invite_full else R.string.ft_grp_invite), modifier = Modifier.padding(start = 8.dp))
            }
        }
        if (d.formerMembers.isNotEmpty()) {
            item { SectionLabel(stringResource(R.string.ft_grp_former_header)) }
            items(d.formerMembers, key = { "f" + it.id }) { m -> MemberRow(m, now, canRemove = false, onClick = null, onRemove = {}) }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!d.iAmOrganizer) FtDestructiveButton(onClick = { confirmLeave = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_grp_leave_group)) }
                else {
                    // the last organizer can only hand over first (member menu) or dissolve (GROUP_MODE.md 16.1)
                    if (d.lastOrganizer) Text(
                        stringResource(R.string.ft_grp_last_organizer), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp),
                    ) else FtDestructiveButton(onClick = { confirmLeave = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_grp_leave_group)) }
                    FtDestructiveButton(onClick = { confirmDissolve = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_grp_dissolve)) }
                }
            }
        }
    }

    endForAll?.let { id ->
        val o = d.outing?.takeIf { it.id == id }
        if (o == null) endForAll = null
        else ConfirmDialog(
            title = stringResource(R.string.ft_grp_end_outing_all_title, o.name),
            body = stringResource(R.string.ft_grp_end_outing_all_body),
            confirm = stringResource(R.string.ft_grp_end_outing_all_confirm),
            onConfirm = { endForAll = null; a.onEndOutingForEveryone(id) },
            onDismiss = { endForAll = null },
        )
    }
    roleChange?.let { (act, m) ->
        OrganizerConfirm(act, m, onDismiss = { roleChange = null }, onConfirm = {
            roleChange = null
            when (act) {
                OrganizerAction.PROMOTE -> a.onPromote(m.id)
                OrganizerAction.DEMOTE, OrganizerAction.STEP_DOWN -> a.onDemote(m.id)
                OrganizerAction.HAND_OVER -> a.onHandOver(m.id)
            }
        })
    }
    removing?.let { m ->
        ConfirmDialog(
            // removing an organizer also takes its role (the core demotes, then removes, 16.1): said in its own words
            title = stringResource(if (m.isOrganizer) R.string.ft_grp_remove_organizer_title else R.string.ft_grp_remove_title, m.name),
            body = stringResource(R.string.ft_grp_remove_body, m.name),
            confirm = stringResource(R.string.ft_grp_remove_confirm),
            onConfirm = { a.onRemoveMember(m.id); removing = null },
            onDismiss = { removing = null },
        )
    }
    if (confirmLeave) ConfirmDialog(
        title = stringResource(R.string.ft_grp_leave_title, d.name),
        body = stringResource(R.string.ft_grp_leave_body),
        confirm = stringResource(R.string.ft_grp_leave_group),
        onConfirm = { confirmLeave = false; askData = ASK_LEAVE },
        onDismiss = { confirmLeave = false },
    )
    if (confirmDissolve) ConfirmDialog(
        title = stringResource(R.string.ft_grp_dissolve_title, d.name),
        body = stringResource(R.string.ft_grp_dissolve_body),
        confirm = stringResource(R.string.ft_grp_dissolve),
        onConfirm = { confirmDissolve = false; askData = ASK_DISSOLVE },
        onDismiss = { confirmDissolve = false },
    )
    askData?.let { what ->
        FriendsDataDialog(
            onKeep = { askData = null; if (what == ASK_LEAVE) a.onLeaveGroup(false) else a.onDissolve(false) },
            onDelete = { askData = null; if (what == ASK_LEAVE) a.onLeaveGroup(true) else a.onDissolve(true) },
            onDismiss = { askData = null },
        )
    }
    switchTo?.let { id ->
        val target = d.otherOutings.firstOrNull { it.id == id }
        val current = d.outing
        if (target == null || current == null) switchTo = null
        else FtAlertDialog(
            onDismissRequest = { switchTo = null },
            title = { Text(stringResource(R.string.ft_grp_switch_title, target.name)) },
            text = { Text(stringResource(R.string.ft_grp_switch_body, current.name)) },
            confirmButton = { FtDialogConfirmButton(onClick = { switchTo = null; a.onJoinOuting(target.id, true) }) { Text(stringResource(R.string.ft_grp_switch_confirm)) } },
            dismissButton = { FtDialogDismissButton(onClick = { switchTo = null }) { Text(stringResource(R.string.ft_grp_cancel)) } },
        )
    }
    if (startDialog) StartOutingDialog(
        suggested = suggestedOutingName, sessionRunning = sessionRunning,
        onStart = { name, link -> startDialog = false; a.onStartOuting(name, link) },
        onDismiss = { startDialog = false },
    )
}

private const val ASK_LEAVE = "leave"
private const val ASK_DISSOLVE = "dissolve"

@Composable
private fun SyncCard(d: GroupDetailUi, a: GroupDetailActions) {
    val now = nowMs()
    InfoCard {
        val text = syncText(d.sync)
        val synced = d.sync.otherMembers > 0 && d.sync.reachableMembers > 0 && d.sync.pendingEvents == 0
        val catching = d.sync.pendingEvents > 0 && d.sync.reachableMembers > 0
        val offline = d.sync.otherMembers > 0 && d.sync.reachableMembers == 0
        // A polite live region: sync changes are announced calmly, never as an alarm.
        FtStatusChip(
            label = text,
            tone = when { synced -> FtTone.Ok; catching -> FtTone.Syncing; offline -> FtTone.Offline; else -> FtTone.Neutral },
            icon = when { synced -> Icons.Rounded.CloudDone; catching -> Icons.Rounded.CloudSync; offline -> Icons.Rounded.CloudOff; else -> Icons.Rounded.Cloud },
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        // "Last synced 1 min ago" next to "Synced with 2 of 2" read as if sync had stopped: shown only while not in sync now
        if (!synced) d.sync.lastSyncMs?.let { Text(stringResource(R.string.ft_grp_last_sync, ageText(it, now)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (d.sync.otherMembers > 0 && d.sync.reachableMembers == 0) {
            Text(stringResource(R.string.ft_grp_sync_offline_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Which way the phones look for each other when Nearby cannot be used (GrapheneOS without Play services): said plainly.
        transportSummaryText(d.sync.transports)?.let { res ->
            Text(stringResource(res), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Why friends' phones cannot be found right now, with the way out where the app has one.
        for (t in d.sync.transports) transportNoteText(t)?.let { res ->
            Text(stringResource(res), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // one "Allow" for both: the group's permission request covers Nearby and, on Android 17, the local network
        if (d.sync.transports.any { it.problem == TransportProblem.NEEDS_PERMISSION }) {
            FilledTonalButton(onClick = a.onAllowNearby, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_grp_nearby_allow)) }
        }
    }
}

/**
 * The line about Nearby being unavailable: "connecting over the local network" while the LAN transport can work, else the hint
 * to use Wi-Fi or a hotspot. Null while Nearby is available.
 */
internal fun transportSummaryText(transports: List<TransportStatusUi>): Int? {
    val nearby = transports.firstOrNull { it.kind == TransportKind.NEARBY } ?: return null
    if (nearby.problem != TransportProblem.NOT_AVAILABLE) return null
    val lan = transports.firstOrNull { it.kind == TransportKind.LAN }
    return if (lan?.problem == TransportProblem.NONE) R.string.ft_grp_lan_only_active else R.string.ft_grp_nearby_missing_short
}

/** The short line the sync card shows for a transport that cannot work now; null when there is nothing to say. */
internal fun transportNoteText(t: TransportStatusUi): Int? = when (t.problem) {
    TransportProblem.NEEDS_PERMISSION -> if (t.kind == TransportKind.NEARBY) R.string.ft_grp_transport_needs_permission else R.string.ft_grp_transport_lan_needs_permission
    TransportProblem.RADIO_OFF -> R.string.ft_grp_transport_radio_off
    TransportProblem.NO_NETWORK -> R.string.ft_grp_transport_no_network
    TransportProblem.ISOLATED -> R.string.ft_grp_transport_isolated
    TransportProblem.NONE, TransportProblem.NOT_AVAILABLE, TransportProblem.OFF_IN_SETTINGS -> null
}

@Composable
private fun OutingCard(d: GroupDetailUi, busy: Boolean, a: GroupDetailActions, sessionRunning: Boolean, observerActive: Boolean, onStart: () -> Unit) {
    val o = d.outing?.takeIf { it.phase == OutingPhase.ACTIVE }
    InfoCard(container = MaterialTheme.colorScheme.primaryContainer) {
        val onC = MaterialTheme.colorScheme.onPrimaryContainer
        if (o == null) {
            Text(stringResource(R.string.ft_grp_no_outing_title), style = MaterialTheme.typography.titleMedium, color = onC)
            Text(stringResource(R.string.ft_grp_no_outing_body), style = MaterialTheme.typography.bodyMedium, color = onC)
            FtOnContainerButton(onClick = onStart, container = MaterialTheme.colorScheme.primaryContainer, onContainer = onC, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.ft_grp_start_outing), modifier = Modifier.padding(start = 8.dp))
            }
        } else {
            Text(o.name, style = MaterialTheme.typography.titleMedium, color = onC)
            Text(
                stringResource(if (o.joined) R.string.ft_grp_outing_sharing else R.string.ft_grp_outing_started_by, o.startedByName),
                style = MaterialTheme.typography.bodyMedium, color = onC,
            )
            if (!o.joined) {
                FtOnContainerButton(onClick = { a.onJoinOuting(o.id, true) }, container = MaterialTheme.colorScheme.primaryContainer, onContainer = onC, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text(stringResource(R.string.ft_grp_join_outing))
                }
            } else {
                SharingRow(d.sharing, a.onSharing)
                // No survey on this phone (no detector): offer to share just the position.
                if (!sessionRunning) ObserverRow(observerActive, a.onObserver)
                o.localSessionId?.let { sid ->
                    // a pill like every action (style guide): an outline in the card's own on-colour, visible on the green card in dark mode too
                    FtOnContainerOutlinedButton(
                        onClick = { a.onOpenSession(sid) }, container = MaterialTheme.colorScheme.primaryContainer, onContainer = onC,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.ft_grp_open_session)) }
                }
                // Destructive but secondary: an error-tinted outline that stays visible on the green card (also in dark mode).
                FtOnContainerOutlinedButton(
                    onClick = { a.onLeaveOuting(o.id) }, container = MaterialTheme.colorScheme.primaryContainer, onContainer = onC,
                    enabled = !busy, destructive = true, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.ft_grp_stop_sharing), modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

/** Another outing of the group running at the same time (a split group), with "Join" (a switch when I am on another one). */
@Composable
private fun OtherOutingCard(o: app.fieldtick.groupui.model.OutingUi, busy: Boolean, onJoin: () -> Unit) {
    InfoCard(container = MaterialTheme.colorScheme.secondaryContainer) {
        val onC = MaterialTheme.colorScheme.onSecondaryContainer
        Text(stringResource(R.string.ft_grp_other_outing_title, o.name), style = MaterialTheme.typography.titleMedium, color = onC)
        Text(stringResource(R.string.ft_grp_outing_started_by, o.startedByName), style = MaterialTheme.typography.bodyMedium, color = onC)
        Text(stringResource(R.string.ft_grp_other_outing_note), style = MaterialTheme.typography.bodySmall, color = onC)
        FtOnContainerOutlinedButton(
            onClick = onJoin, container = MaterialTheme.colorScheme.secondaryContainer, onContainer = onC,
            enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) { Text(stringResource(R.string.ft_grp_join_this_outing)) }
    }
}

/** Opt-in position sharing without a detector: runs a location foreground service until switched off. */
@Composable
private fun ObserverRow(active: Boolean, onChange: (Boolean) -> Unit) {
    val onC = MaterialTheme.colorScheme.onPrimaryContainer
    val stateText = stringResource(if (active) R.string.ft_grp_observer_on else R.string.ft_grp_observer_off)
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { role = Role.Switch; stateDescription = stateText }
            .clickable { onChange(!active) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.ft_grp_observer_title), style = MaterialTheme.typography.titleSmall, color = onC)
            Text(stringResource(R.string.ft_grp_observer_body), style = MaterialTheme.typography.bodySmall, color = onC)
        }
        Switch(checked = active, onCheckedChange = null, colors = onContainerSwitchColors())
    }
}

/** "Share my position" / Ghost: always visible while in an outing (acceptance criterion 10). */
@Composable
private fun SharingRow(sharing: Boolean, onChange: (Boolean) -> Unit) {
    val onC = MaterialTheme.colorScheme.onPrimaryContainer
    val stateText = stringResource(if (sharing) R.string.ft_grp_sharing_on else R.string.ft_grp_sharing_ghost)
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { role = Role.Switch; stateDescription = stateText }
            .clickable { onChange(!sharing) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.ft_grp_share_position), style = MaterialTheme.typography.titleSmall, color = onC)
            Text(stringResource(if (sharing) R.string.ft_grp_share_position_on else R.string.ft_grp_share_position_off), style = MaterialTheme.typography.bodySmall, color = onC)
        }
        if (!sharing) Icon(Icons.Rounded.VisibilityOff, contentDescription = null, tint = onC)
        Switch(checked = sharing, onCheckedChange = null, colors = onContainerSwitchColors())
    }
}

@Composable
internal fun MemberRow(m: MemberUi, now: Long, canRemove: Boolean, onClick: (() -> Unit)?, onRemove: () -> Unit, extraActions: List<Pair<String, () -> Unit>> = emptyList()) {
    val fresh = GroupFormat.freshness(m.lastHeardMs, now).let { if (m.isMe) Freshness.LIVE else it }
    var menu by remember { mutableStateOf(false) }
    val seen = lastSeenText(m, now)
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick).semantics { role = Role.Button } else it },
    ) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { MemberAvatar(m, if (m.active) fresh else Freshness.OFFLINE, describe = false) },
            headlineContent = {
                Text(if (m.isMe) stringResource(R.string.ft_grp_name_you, m.name) else m.name, maxLines = 1)
            },
            supportingContent = {
                Column {
                    // my own row already says "(you)" in the name: no second "You" line
                    if (!m.isMe) Text(seen, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val detector = m.detectorModel ?: stringResource(if (m.hasDetector) R.string.ft_grp_detector_linked else R.string.ft_grp_no_detector)
                    val extra = buildList {
                        if (m.isOrganizer) add(stringResource(R.string.ft_grp_organizer))
                        if (m.active && (m.detectorKnown || m.hasDetector || m.detectorModel != null)) add(detector)
                        // a former member's last distance and battery are not news any more (G-5)
                        if (m.active) distanceBearingText(m)?.let { add(it) }
                        if (m.active) m.batteryPct?.let { add(stringResource(R.string.ft_grp_battery, it)) }
                        if (m.ghost) add(stringResource(R.string.ft_grp_ghost))
                        m.outingName?.let { add(stringResource(R.string.ft_grp_member_on_outing, it)) }
                    }
                    if (extra.isNotEmpty()) Text(extra.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            trailingContent = if ((canRemove && m.active) || extraActions.isNotEmpty()) {
                {
                    Column {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.ft_grp_member_actions, m.name)) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            for ((label, run) in extraActions) DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; run() })
                            if (canRemove && m.active) DropdownMenuItem(text = { Text(stringResource(R.string.ft_grp_remove_confirm)) }, onClick = { menu = false; onRemove() })
                        }
                    }
                }
            } else null,
        )
    }
}

@Composable
internal fun ConfirmDialog(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { FtDialogConfirmButton(onClick = onConfirm, destructive = true) { Text(confirm) } },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.ft_grp_cancel)) } },
    )
}

@Composable
private fun StartOutingDialog(suggested: String, sessionRunning: Boolean, onStart: (String, Boolean) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(suggested) }
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ft_grp_start_outing)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(GroupFormat.OUTING_NAME_MAX) }, singleLine = true,
                    label = { Text(stringResource(R.string.ft_grp_outing_name)) }, modifier = Modifier.fillMaxWidth(),
                )
                StartOutingInfo(sessionRunning)
            }
        },
        confirmButton = {
            FtDialogConfirmButton(onClick = { onStart(name, true) }, enabled = GroupFormat.cleanOutingName(name).isNotEmpty()) { Text(stringResource(R.string.ft_grp_start_action)) }
        },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.ft_grp_cancel)) } },
    )
}

/** What starting an outing does, under the name field of the start dialog. */
@Composable
internal fun StartOutingInfo(sessionRunning: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Not a choice: the app links every survey that runs on this phone during the outing (GroupRuntime), so say so.
        Text(stringResource(if (sessionRunning) R.string.ft_grp_link_running else R.string.ft_grp_link_new), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.ft_grp_start_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A switch on the primaryContainer outing card: track and border in the card's own "on" colour so both states stay visible. */
@Composable
private fun onContainerSwitchColors(): androidx.compose.material3.SwitchColors {
    val cs = MaterialTheme.colorScheme
    return androidx.compose.material3.SwitchDefaults.colors(
        checkedTrackColor = cs.onPrimaryContainer, checkedThumbColor = cs.primaryContainer, checkedBorderColor = cs.onPrimaryContainer,
        uncheckedTrackColor = cs.primaryContainer, uncheckedThumbColor = cs.onPrimaryContainer, uncheckedBorderColor = cs.onPrimaryContainer,
    )
}
