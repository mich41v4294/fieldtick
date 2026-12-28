package app.fieldtick.ui.map

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.data.db.AreaKind
import kotlin.math.roundToInt
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/** "1.2 ha · Walked boundary" for a panel or row. */
@Composable
internal fun areaSubtitle(a: AreaRow): String = buildList {
    add(areaText(a.areaM2))
    when (a.kind) {
        AreaKind.WALKED -> add(stringResource(R.string.ft_cov_kind_walked))
        AreaKind.CIRCLE -> add(stringResource(R.string.ft_cov_kind_circle))
        AreaKind.IMPORTED -> add(a.sourceLabel.ifBlank { stringResource(R.string.ft_cov_kind_imported) })
        AreaKind.DRAWN -> if (a.sourceLabel.isNotBlank()) add(a.sourceLabel)
    }
}.joinToString(" · ")

/** What an area row's last line says: it follows the row's own state, never a stale or contradictory text. */
internal enum class AreaSweepStatus { SWEEPING, SWEPT, COVERED_NOT_SWEPT, NEVER }

internal fun areaSweepStatus(a: AreaRow): AreaSweepStatus = when {
    a.sweeping -> AreaSweepStatus.SWEEPING
    a.lastSweptMs != null -> AreaSweepStatus.SWEPT
    // Coverage counts every survey on the ground, a sweep only the planned lines: a visible percent is never "Not swept yet".
    (a.percent ?: 0.0).roundToInt() >= 1 -> AreaSweepStatus.COVERED_NOT_SWEPT
    else -> AreaSweepStatus.NEVER
}

/** The number the Sweep areas section header and the list both show: one source, the rows the list draws. */
internal fun savedAreaCount(areas: List<AreaRow>): Int = areas.size

@Composable
private fun sweptText(ms: Long?, covered: Boolean = false): String =
    if (ms == null) stringResource(if (covered) R.string.ft_cov_swept_never_surveyed else R.string.ft_cov_swept_never)
    else stringResource(
        R.string.ft_cov_swept_ago,
        relativeTimeInSentence(
            DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
            androidx.compose.ui.platform.LocalConfiguration.current.locales[0],
        ),
    )

/**
 * The saved areas, the home of the sweep flow: the four ways to make a new one, and a list with percent covered and last swept
 * and, per row, Show on map, Plan a sweep, Edit shape, Rename, Duplicate and Delete.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SavedAreasCard(c: CoverageSweepController, modifier: Modifier) {
    LaunchedEffect(c.ui.areas.size) { c.measureAll() }
    ToolCard(modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.6f).dp)) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ft_cov_areas_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = c::closeAreas, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_close)) }
            }
            Text(stringResource(R.string.ft_cov_new_area), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { NewAreaButtons(c) }
            if (c.ui.areas.isEmpty()) Text(stringResource(R.string.ft_cov_areas_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (a in c.ui.areas) AreaListRow(c, a)
        }
    }
}

@Composable
private fun AreaListRow(c: CoverageSweepController, a: AreaRow) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val copyName = stringResource(R.string.ft_cov_copy_name, a.name)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { c.openArea(a.id) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(a.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val parts = buildList {
                add(areaSubtitle(a))
                a.percent?.let { add(stringResource(R.string.ft_cov_percent_covered, it.roundToInt())) }
            }
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                areaSweepStatus(a).let { st -> if (st == AreaSweepStatus.SWEEPING) stringResource(R.string.ft_cov_sweeping_badge) else sweptText(a.lastSweptMs, covered = st == AreaSweepStatus.COVERED_NOT_SWEPT) },
                style = MaterialTheme.typography.bodySmall, color = if (a.sweeping) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { menu = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.ft_cov_area_menu, a.name))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            fun item(res: Int, action: () -> Unit) = @Composable { DropdownMenuItem(text = { Text(stringResource(res)) }, onClick = { menu = false; action() }, modifier = Modifier.heightIn(min = 48.dp)) }
            item(R.string.ft_cov_act_plan) { c.openPlan(a.id) }()
            item(R.string.ft_cov_act_show) { c.showArea(a.id) }()
            item(R.string.ft_cov_act_edit) { c.startEditing(a.id) }()
            item(R.string.ft_cov_act_rename) { renaming = true }()
            item(R.string.ft_cov_act_duplicate) { c.duplicateArea(a.id, copyName) }()
            item(R.string.ft_cov_delete) { deleting = true }()
        }
    }
    if (renaming) NameDialog(defaultName = a.name, existingNames = c.ui.areas.filter { it.id != a.id }.map { it.name }, title = stringResource(R.string.ft_cov_rename_title), onDismiss = { renaming = false }) { c.renameArea(a.id, it); renaming = false }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.ft_cov_delete_title)) },
            text = { Text(stringResource(R.string.ft_cov_delete_body, a.name)) },
            confirmButton = { FtDialogConfirmButton(onClick = { c.deleteArea(a.id); deleting = false }, destructive = true) { Text(stringResource(R.string.ft_cov_delete)) } },
            dismissButton = { FtDialogDismissButton(onClick = { deleting = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}
