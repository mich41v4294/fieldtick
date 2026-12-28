@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.Button
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDateRangePickerState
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAvatar
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtContentRow
import app.fieldtick.designsystem.FtEmptyState
import app.fieldtick.designsystem.FtInfoButton
import app.fieldtick.designsystem.FtNavRow
import app.fieldtick.designsystem.FtRowGroup
import app.fieldtick.designsystem.FtStatusChip
import app.fieldtick.designsystem.FtSupportingText
import app.fieldtick.designsystem.FtSwitchRow
import app.fieldtick.designsystem.FtTone
import app.fieldtick.groupui.R
import app.fieldtick.groupui.model.GroupFormat
import app.fieldtick.groupui.vm.BoardScope
import app.fieldtick.groupui.vm.LeaderboardMessage
import app.fieldtick.groupui.vm.LeaderboardUiState
import app.fieldtick.groupui.vm.OutingRow
import app.fieldtick.groupui.vm.RangePreset
import app.fieldtick.model.board.BoardEntry
import app.fieldtick.model.board.BoardKind
import app.fieldtick.model.board.Unranked
import kotlinx.coroutines.flow.Flow
import java.text.DateFormat
import java.util.Date
import androidx.compose.ui.platform.LocalConfiguration
import java.util.Locale
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

data class LeaderboardActions(
    val onBack: () -> Unit = {},
    val onScope: (BoardScope) -> Unit = {},
    val onKind: (BoardKind) -> Unit = {},
    val onRange: (RangePreset) -> Unit = {},
    val onCustomRange: (fromMs: Long, toMs: Long) -> Unit = { _, _ -> },
    val onIncludePrivate: (Boolean) -> Unit = {},
    val onOpenOuting: (outingKey: String) -> Unit = {},
    /** Opens the find behind an entry (find detail when it is on this phone, otherwise the map). */
    val onOpenFind: (findUuid: String) -> Unit = {},
    /** Opens the member (on the map while an outing runs). */
    val onOpenMember: (memberKey: String) -> Unit = {},
    val onSave: () -> Unit = {},
    val onShareCsv: () -> Unit = {},
    val onShareImage: () -> Unit = {},
)

/** Leaderboards of one outing (during and after it) or of the whole group with a date range. */
@Composable
fun LeaderboardScreen(
    state: LeaderboardUiState,
    actions: LeaderboardActions,
    messages: Flow<LeaderboardMessage>,
    modifier: Modifier = Modifier,
) {
    val snackbar = remember { SnackbarHostState() }
    val saved = stringResource(R.string.ft_grp_lb_saved)
    val failed = stringResource(R.string.ft_grp_lb_save_failed)
    LaunchedEffect(messages) {
        messages.collect { snackbar.showSnackbar(if (it == LeaderboardMessage.SAVED) saved else failed) }
    }
    val title = state.outingName.takeIf { state.scope == BoardScope.OUTING } ?: state.groupName.ifBlank { stringResource(R.string.ft_grp_lb_title) }
    GroupScaffold(
        title, actions.onBack, modifier, snackbar,
        // Sharing is the point of a leaderboard: it sits in the top bar (as well as at the bottom), always in sight.
        actions = { if (state.loaded && !state.notFound) ShareAction(state.set?.isEmpty == false, actions) },
    ) { pad ->
        when {
            !state.loaded -> Unit
            state.notFound -> FtEmptyState(stringResource(R.string.ft_grp_lb_not_found), Modifier.padding(pad))
            else -> Body(state, actions, pad)
        }
    }
}

@Composable
private fun Body(s: LeaderboardUiState, a: LeaderboardActions, pad: PaddingValues) {
    val set = s.set
    val board = set?.board(s.kind)
    LazyColumn(
        modifier = Modifier.padding(pad).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        if (s.canSwitchScope) item {
            val scopes = listOf(BoardScope.OUTING to R.string.ft_grp_lb_scope_outing, BoardScope.GROUP to R.string.ft_grp_lb_scope_group)
            val label = stringResource(R.string.ft_grp_lb_scope_label)
            if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f) {
                // Equal-width segments overlap their labels at large font sizes: plain chips wrap instead.
                androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().semantics { contentDescription = label }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    scopes.forEach { (sc, res) -> FilterChip(selected = s.scope == sc, onClick = { a.onScope(sc) }, label = { Text(stringResource(res)) }) }
                }
            } else SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().semantics { contentDescription = label }) {
                scopes.forEachIndexed { i, (sc, res) ->
                    SegmentedButton(
                        selected = s.scope == sc, onClick = { a.onScope(sc) },
                        shape = SegmentedButtonDefaults.itemShape(i, scopes.size), modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(res)) }
                }
            }
        }
        if (s.running) item { FtStatusChip(stringResource(R.string.ft_grp_lb_running), FtTone.Ok) }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(BoardKind.entries, key = { it.name }) { k ->
                    FilterChip(selected = s.kind == k, onClick = { a.onKind(k) }, label = { Text(stringResource(kindTitle(k))) })
                }
            }
        }
        if (s.scope == BoardScope.GROUP) item { RangeChips(s, a) }
        item {
            // "Fair comparison" is jargon: the info icon explains it.
            Row(verticalAlignment = Alignment.CenterVertically) {
                FtSupportingText(stringResource(kindNote(s.kind)), Modifier.weight(1f))
                if (s.kind == BoardKind.FAIR) FtInfoButton(stringResource(R.string.ft_grp_lb_board_fair), stringResource(R.string.ft_grp_lb_info_fair))
            }
        }
        if (s.hasPrivate) item {
            FtSwitchRow(
                title = stringResource(R.string.ft_grp_lb_include_private), checked = s.includePrivate, onCheckedChange = a.onIncludePrivate,
                summary = stringResource(R.string.ft_grp_lb_include_private_hint),
            )
        }
        if (board == null || set.isEmpty) {
            item { FtEmptyState(stringResource(R.string.ft_grp_lb_empty_title), message = stringResource(R.string.ft_grp_lb_empty_body)) }
        } else item {
            FtRowGroup {
                for (e in board.entries) row { shapes -> EntryRow(e, s.kind, s.running, a, shapes) }
            }
        }
        if (s.scope == BoardScope.GROUP && s.outings.isNotEmpty()) {
            item {
                FtRowGroup(header = stringResource(R.string.ft_grp_lb_outings_header), supporting = pluralStringResource(R.plurals.ft_grp_lb_outings_count, s.outings.size, s.outings.size)) {
                    for (o in s.outings) row { shapes -> OutingLine(o, a, shapes) }
                }
            }
        }
        item { ActionsBlock(s, a) }
    }
}

@Composable
private fun RangeChips(s: LeaderboardUiState, a: LeaderboardActions) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val presets = listOf(
        RangePreset.ALL to R.string.ft_grp_lb_range_all, RangePreset.LAST_30 to R.string.ft_grp_lb_range_30,
        RangePreset.LAST_90 to R.string.ft_grp_lb_range_90, RangePreset.YEAR to R.string.ft_grp_lb_range_year,
    )
    val header = stringResource(R.string.ft_grp_lb_range_header)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.semantics { contentDescription = header }) {
        items(presets, key = { it.first.name }) { (p, res) ->
            FilterChip(selected = s.range == p, onClick = { a.onRange(p) }, label = { Text(stringResource(res)) })
        }
        item {
            val custom = if (s.range == RangePreset.CUSTOM && s.customFromMs != null && s.customToMs != null) {
                val f = DateFormat.getDateInstance(DateFormat.SHORT)
                "${f.format(Date(s.customFromMs))} – ${f.format(Date(s.customToMs))}"
            } else stringResource(R.string.ft_grp_lb_range_custom)
            FilterChip(selected = s.range == RangePreset.CUSTOM, onClick = { picking = true }, label = { Text(custom) })
        }
    }
    if (picking) {
        val st = rememberDateRangePickerState(initialSelectedStartDateMillis = s.customFromMs, initialSelectedEndDateMillis = s.customToMs)
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                FtDialogConfirmButton(
                    enabled = st.selectedStartDateMillis != null,
                    onClick = {
                        val from = st.selectedStartDateMillis ?: return@FtDialogConfirmButton
                        // The picker returns UTC midnights: the end day is included to its last millisecond.
                        val to = (st.selectedEndDateMillis ?: from) + 24L * 3_600_000 - 1
                        picking = false
                        a.onCustomRange(from - 12L * 3_600_000, to + 12L * 3_600_000)
                    },
                ) { Text(stringResource(R.string.ft_grp_lb_range_apply)) }
            },
            dismissButton = { FtDialogDismissButton(onClick = { picking = false }) { Text(stringResource(R.string.ft_grp_cancel)) } },
        ) { DateRangePicker(state = st, modifier = Modifier.heightIn(max = 520.dp)) }
    }
}

@Composable
private fun EntryRow(e: BoardEntry, kind: BoardKind, running: Boolean, a: LeaderboardActions, shapes: androidx.compose.material3.ListItemShapes) {
    val value = e.value?.let { valueText(kind, it) }
    val unranked = e.unranked.takeIf { it != Unranked.NONE }?.let { stringResource(unrankedText(it)) }
    val name = if (e.isMe) stringResource(R.string.ft_grp_name_you, e.name) else e.name
    val desc = if (e.rank != null) stringResource(R.string.ft_grp_lb_rank_desc, name, e.rank!!, value.orEmpty())
    else stringResource(R.string.ft_grp_lb_unranked_desc, name, unranked.orEmpty())
    // At very large font sizes the value would squeeze the name out of the row: it moves into the second line instead.
    val big = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.5f
    val detail = buildList {
        if (big && value != null) add(value)
        e.findName?.takeIf { it.isNotBlank() }?.let { add(it) }
        if (kind == BoardKind.FAIR && e.doseMicroSvH != null) add(stringResource(R.string.ft_grp_lb_dose, doseString(e.doseMicroSvH!!)))
        if (e.privateToMe) add(stringResource(R.string.ft_grp_lb_private_mark))
        if (unranked != null) add(unranked)
    }.joinToString("\u00A0· ").ifEmpty { null }
    val leading: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                e.rank?.toString() ?: "–", style = MaterialTheme.typography.titleMedium,
                color = if (e.rank == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(24.dp),
            )
            FtAvatar(GroupFormat.initial(e.name), Color(e.colourArgb), size = 40.dp)
        }
    }
    val trailing: @Composable (() -> Unit)? = if (big) null else value?.let { v -> { Text(v, style = MaterialTheme.typography.titleSmall) } }
    val supporting: @Composable (() -> Unit)? = detail?.let { d -> { Text(d) } }
    val mod = Modifier.semantics(mergeDescendants = true) { contentDescription = desc }
    if (e.findUuid != null) {
        FtNavRow(
            title = name, onClick = { a.onOpenFind(e.findUuid!!) }, modifier = mod, shapes = shapes, summary = detail,
            leading = leading, trailing = trailing, showChevron = false,
        )
    } else if (running) {
        FtNavRow(
            title = name, onClick = { a.onOpenMember(e.memberKey) }, modifier = mod, shapes = shapes, summary = detail,
            leading = leading, trailing = trailing, showChevron = false,
        )
    } else {
        FtContentRow(modifier = mod, shapes = shapes, leading = leading, trailing = trailing, supporting = supporting, title = { Text(name) })
    }
}

@Composable
private fun OutingLine(o: OutingRow, a: LeaderboardActions, shapes: androidx.compose.material3.ListItemShapes) {
    val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(o.startMs))
    FtNavRow(
        title = o.name.ifBlank { date }, onClick = { a.onOpenOuting(o.key) }, shapes = shapes,
        summary = stringResource(R.string.ft_grp_lb_outing_row, date, pluralStringResource(R.plurals.ft_grp_lb_finds, o.finds, o.finds)),
        trailing = if (o.running) { { FtStatusChip(stringResource(R.string.ft_grp_lb_running), FtTone.Ok) } } else null,
    )
}

@Composable
private fun ActionsBlock(s: LeaderboardUiState, a: LeaderboardActions) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (s.scope == BoardScope.OUTING) FtBanner(stringResource(R.string.ft_grp_lb_saved_note), tone = FtTone.Neutral)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            androidx.compose.foundation.layout.Box {
                Button(onClick = { menu = true }, enabled = s.set?.isEmpty == false, modifier = Modifier.heightIn(min = 56.dp)) {
                    Icon(Icons.Rounded.Share, contentDescription = null)
                    Text(stringResource(R.string.ft_grp_lb_export), modifier = Modifier.padding(start = 8.dp))
                }
                ExportMenu(menu, { menu = false }, a)
            }
            if (s.scope == BoardScope.OUTING) FtTonalButton(onClick = a.onSave, modifier = Modifier.heightIn(min = 56.dp)) {
                Icon(Icons.Rounded.Save, contentDescription = null)
                Text(stringResource(R.string.ft_grp_lb_save), modifier = Modifier.padding(start = 8.dp))
            }
        }
        FtSupportingText(stringResource(R.string.ft_grp_lb_export_note))
    }
}

/** The two ways to export the board on screen; the route owns the consent rules and the share sheet. */
@Composable
private fun ExportMenu(expanded: Boolean, onDismiss: () -> Unit, a: LeaderboardActions) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.ft_grp_lb_export_csv)) }, leadingIcon = { Icon(Icons.Rounded.TableChart, null) },
            onClick = { onDismiss(); a.onShareCsv() },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.ft_grp_lb_export_image)) }, leadingIcon = { Icon(Icons.Rounded.Image, null) },
            onClick = { onDismiss(); a.onShareImage() },
        )
    }
}

/** The share icon of the top bar (with a tooltip and a spoken label); disabled while there is nothing to export. */
@Composable
private fun ShareAction(enabled: Boolean, a: LeaderboardActions) {
    var menu by remember { mutableStateOf(false) }
    val label = stringResource(R.string.ft_grp_lb_share_action)
    androidx.compose.foundation.layout.Box {
        TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
            tooltip = { PlainTooltip { Text(label) } },
            state = rememberTooltipState(),
        ) {
            IconButton(onClick = { menu = true }, enabled = enabled) { Icon(Icons.Rounded.Share, contentDescription = label) }
        }
        ExportMenu(menu, { menu = false }, a)
    }
}

internal fun kindTitle(k: BoardKind): Int = when (k) {
    BoardKind.FAIR -> R.string.ft_grp_lb_board_fair
    BoardKind.FINDS -> R.string.ft_grp_lb_board_finds
    BoardKind.HOTTEST -> R.string.ft_grp_lb_board_hottest
    BoardKind.GROUND -> R.string.ft_grp_lb_board_ground
    BoardKind.WALK -> R.string.ft_grp_lb_board_walk
}

internal fun kindNote(k: BoardKind): Int = when (k) {
    BoardKind.FAIR -> R.string.ft_grp_lb_note_fair
    BoardKind.FINDS -> R.string.ft_grp_lb_note_finds
    BoardKind.HOTTEST -> R.string.ft_grp_lb_note_hottest
    BoardKind.GROUND -> R.string.ft_grp_lb_note_ground
    BoardKind.WALK -> R.string.ft_grp_lb_note_walk
}

internal fun unrankedText(u: Unranked): Int = when (u) {
    Unranked.NO_DETECTOR -> R.string.ft_grp_lb_unranked_no_detector
    Unranked.NO_FINDS -> R.string.ft_grp_lb_unranked_no_finds
    Unranked.NO_READING -> R.string.ft_grp_lb_unranked_no_reading
    Unranked.NO_TRACK -> R.string.ft_grp_lb_unranked_no_track
    Unranked.NOT_PUBLIC -> R.string.ft_grp_lb_unranked_not_public
    Unranked.NONE -> R.string.ft_grp_lb_unranked_no_finds
}

/** The value of one row in the board's own unit; plain text so the image card and the screen agree. */
@Composable
internal fun valueText(kind: BoardKind, v: Double): String = when (kind) {
    BoardKind.FAIR -> stringResource(R.string.ft_grp_lb_ratio, String.format(LocalConfiguration.current.locales[0], "%.1f", v))
    BoardKind.FINDS -> pluralStringResource(R.plurals.ft_grp_lb_finds, v.toInt(), v.toInt())
    BoardKind.HOTTEST -> stringResource(R.string.ft_grp_lb_dose, doseString(v))
    BoardKind.GROUND -> if (v >= 1_000_000) stringResource(R.string.ft_grp_lb_area_km2, v / 1_000_000) else stringResource(R.string.ft_grp_lb_area_m2, v.toInt())
    BoardKind.WALK -> if (v >= 1000) stringResource(R.string.ft_grp_lb_dist_km, v / 1000) else stringResource(R.string.ft_grp_lb_dist_m, v.toInt())
}

internal fun doseString(v: Double): String = String.format(Locale.getDefault(), if (v < 10) "%.2f" else "%.1f", v)

// ---- Non-composable helpers for the image card (the app renders it with a Canvas) --------------------------------------

fun leaderboardKindTitle(k: BoardKind): Int = kindTitle(k)
fun leaderboardNote(k: BoardKind): Int = kindNote(k)
fun leaderboardUnrankedText(u: Unranked): Int = unrankedText(u)

/** [valueText] for code that is not composable. */
fun leaderboardValueText(context: android.content.Context, kind: BoardKind, v: Double): String = when (kind) {
    BoardKind.FAIR -> context.getString(R.string.ft_grp_lb_ratio, String.format(Locale.getDefault(), "%.1f", v))
    BoardKind.FINDS -> context.resources.getQuantityString(R.plurals.ft_grp_lb_finds, v.toInt(), v.toInt())
    BoardKind.HOTTEST -> context.getString(R.string.ft_grp_lb_dose, doseString(v))
    BoardKind.GROUND -> if (v >= 1_000_000) context.getString(R.string.ft_grp_lb_area_km2, v / 1_000_000) else context.getString(R.string.ft_grp_lb_area_m2, v.toInt())
    BoardKind.WALK -> if (v >= 1000) context.getString(R.string.ft_grp_lb_dist_km, v / 1000) else context.getString(R.string.ft_grp_lb_dist_m, v.toInt())
}
