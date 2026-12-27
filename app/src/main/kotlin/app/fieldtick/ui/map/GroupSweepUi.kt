package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.data.coverage.LineAction
import app.fieldtick.map.GeoMath
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

/** The calm prompt for a sweep another member proposed: Accept / Not now, with a preview on the map. */
@Composable
internal fun ProposalCard(c: CoverageSweepController, p: ProposalUi, modifier: Modifier) {
    val proposer = p.proposerName.ifBlank { stringResource(R.string.ft_cov_prop_someone) }
    val lines = pluralStringResource(R.plurals.ft_cov_lines_count, p.lines, p.lines)
    ToolCard(modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(stringResource(R.string.ft_cov_prop_text, proposer, p.areaName, lines, minutesText(p.minutes.coerceAtLeast(1))), style = MaterialTheme.typography.bodyLarge)
        if (p.accepted.isNotEmpty()) {
            Text(stringResource(R.string.ft_cov_prop_accepted_by, p.accepted.joinToString(", ")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = { c.previewProposal(!p.previewing) }, modifier = Modifier.heightIn(min = 56.dp)) {
                Text(stringResource(if (p.previewing) R.string.ft_cov_prop_hide else R.string.ft_cov_prop_preview))
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = c::declineProposal, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.ft_cov_prop_decline)) }
            Button(onClick = c::acceptProposal, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.ft_cov_prop_accept)) }
        }
    }
    p.replacing?.let { running ->
        AlertDialog(
            onDismissRequest = c::cancelReplace,
            title = { Text(stringResource(R.string.ft_cov_prop_replace_title)) },
            text = { Text(stringResource(R.string.ft_cov_prop_replace_body, running)) },
            confirmButton = { FtDialogConfirmButton(onClick = c::confirmReplace) { Text(stringResource(R.string.ft_cov_prop_replace_ok)) } },
            dismissButton = { FtDialogDismissButton(onClick = c::cancelReplace) { Text(stringResource(R.string.ft_cov_prop_keep)) } },
        )
    }
}

/** A tapped sweep line: who walks it, and "I'll take this line" / "Release this line". */
@Composable
internal fun LineCard(c: CoverageSweepController, l: LineUi, modifier: Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    ToolCard(modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(stringResource(R.string.ft_cov_sweep_next, l.index + 1, l.total), style = MaterialTheme.typography.titleMedium)
        Text(
            when {
                l.done -> stringResource(R.string.ft_cov_line_done)
                l.ownerIsMe -> stringResource(R.string.ft_cov_line_owner_me)
                l.ownerName != null && l.action == LineAction.NONE && !l.ownerIsMe -> stringResource(R.string.ft_cov_line_claimed_other, l.ownerName)
                l.ownerName != null -> stringResource(R.string.ft_cov_line_owner, l.ownerName)
                else -> stringResource(R.string.ft_cov_line_nobody)
            } + " · " + stringResource(R.string.ft_cov_line_length, GeoMath.formatDistance(l.lengthM, locale)),
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = c::closeLine, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.ft_cov_close)) }
            Spacer(Modifier.weight(1f))
            when (l.action) {
                LineAction.CLAIM -> Button(onClick = { c.claimSelectedLine(true) }, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.ft_cov_line_claim)) }
                LineAction.RELEASE -> OutlinedButton(onClick = { c.claimSelectedLine(false) }, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.ft_cov_line_release)) }
                LineAction.NONE -> Unit
            }
        }
    }
}

/** Right after "Not now": a calm one-line bar with "Undo" that disappears by itself. */
@Composable
internal fun UndoDeclineBar(c: CoverageSweepController, planId: String, modifier: Modifier) {
    androidx.compose.runtime.LaunchedEffect(planId) {
        kotlinx.coroutines.delay(8_000)
        c.dismissUndo()
    }
    androidx.compose.material3.Snackbar(
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        action = { FtTonalButton(onClick = c::undoDecline, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_prop_undo)) } },
    ) { Text(stringResource(R.string.ft_cov_prop_declined_msg)) }
}

/** "Declined proposals (n)": expands to the list with proposer, area, lines and time, Preview and Accept. */
@Composable
internal fun DeclinedProposalsCard(c: CoverageSweepController, ui: CoverageUi, modifier: Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    val timeFormat = remember(locale) { java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, locale) }
    val expanded = stringResource(R.string.ft_cov_prop_declined_expanded)
    val collapsed = stringResource(R.string.ft_cov_prop_declined_collapsed)
    ToolCard(modifier) {
        FilledTonalButton(
            onClick = c::toggleDeclined, modifier = Modifier.heightIn(min = 56.dp)
                .semantics { stateDescription = if (ui.declinedOpen) expanded else collapsed },
        ) {
            Icon(if (ui.declinedOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.ft_cov_prop_declined_title, ui.declined.size), modifier = Modifier.padding(start = 8.dp))
        }
        if (ui.declinedOpen) for (d in ui.declined) {
            val proposer = d.proposerName.ifBlank { stringResource(R.string.ft_cov_prop_someone) }
            val lines = pluralStringResource(R.plurals.ft_cov_lines_count, d.lines, d.lines)
            Text(
                stringResource(R.string.ft_cov_prop_declined_item, proposer, d.areaName, lines, timeFormat.format(java.util.Date(d.declinedAtMs))),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (d.replaced) {
                Text(stringResource(R.string.ft_cov_prop_replaced), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val previewing = ui.declinedPreview == d.planId
                    FilledTonalButton(onClick = { c.previewDeclined(d.planId, !previewing) }, modifier = Modifier.heightIn(min = 56.dp)) {
                        Text(stringResource(if (previewing) R.string.ft_cov_prop_hide else R.string.ft_cov_prop_preview))
                    }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { c.acceptDeclined(d.planId) }, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.ft_cov_prop_accept)) }
                }
            }
        }
    }
}
