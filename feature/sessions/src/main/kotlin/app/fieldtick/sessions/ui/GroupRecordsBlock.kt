package app.fieldtick.sessions.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.GroupFindRecordUi
import app.fieldtick.sessions.model.GroupMemberRecordUi
import app.fieldtick.sessions.model.GroupOutingRecordUi
import app.fieldtick.designsystem.FtSectionHeader
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.tabular

/**
 * The "Group" section of a session detail: the people of the outing with their own numbers (distance, highest dose
 * rate, time), whether every track is complete, and the finds they shared with a "Keep" action. Only display names
 * are shown.
 */
@Composable
fun GroupRecordsBlock(
    group: GroupOutingRecordUi,
    doseUnit: DoseRateUnit,
    onKeep: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** Opens the outing's leaderboards; null hides the button. */
    onLeaderboard: (() -> Unit)? = null,
) {
    val locale = currentLocale()
    Column(modifier.fillMaxWidth()) {
        FtSectionHeader(stringResource(R.string.st_grp_title, group.outingName.ifBlank { group.groupName }), padding = PaddingValues(start = 0.dp, end = 0.dp, top = FtSpacing.xl - FtSpacing.xs, bottom = FtSpacing.s))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (m in group.members) MemberRow(m, locale, doseUnit)
        }
        Text(
            when {
                group.incompleteMembers > 0 -> stringResource(R.string.st_grp_sync_incomplete, group.incompleteMembers) + " " + stringResource(R.string.st_grp_sync_hint)
                group.syncChecked -> stringResource(R.string.st_grp_sync_complete)
                else -> stringResource(R.string.st_grp_sync_unchecked)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (onLeaderboard != null) {
            FtTonalButton(onClick = onLeaderboard, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 56.dp)) {
                Text(stringResource(R.string.st_grp_leaderboard))
            }
        }
        if (group.finds.isNotEmpty()) {
            FtSectionHeader(stringResource(R.string.st_grp_finds_title) + " · ${group.finds.size}", padding = PaddingValues(start = 0.dp, end = 0.dp, top = FtSpacing.xl - FtSpacing.xs, bottom = FtSpacing.s))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (f in group.finds) FindRow(f, locale, doseUnit, onKeep)
            }
        }
    }
}

@Composable
private fun ColourDot(argb: Int) {
    Spacer(Modifier.size(14.dp).clip(CircleShape).background(Color(argb)))
}

@Composable
private fun MemberRow(m: GroupMemberRecordUi, locale: java.util.Locale, doseUnit: DoseRateUnit) {
    val name = if (m.isMe) stringResource(R.string.st_grp_me, m.name) else m.name
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ColourDot(m.colourArgb)
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val stats = buildList {
                    add(SessionFormat.distance(m.distanceM, locale))
                    m.maxDoseRateMicroSvH?.let { add(stringResource(R.string.st_grp_max, SessionFormat.doseRateWithUnit(it, locale, doseUnit))) }
                    if (m.durationMs > 0) add(SessionFormat.duration(m.durationMs))
                }
                Text(
                    stats.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!m.complete) {
                Text(stringResource(R.string.st_grp_incomplete), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
            }
        }
    }
}

@Composable
private fun FindRow(f: GroupFindRecordUi, locale: java.util.Locale, doseUnit: DoseRateUnit, onKeep: (String) -> Unit) {
    val title = f.name.ifBlank { stringResource(R.string.st_grp_find_unnamed) }
    val who = if (f.isMe) stringResource(R.string.st_grp_me, f.memberName) else f.memberName
    val keepCd = stringResource(R.string.st_grp_keep_cd, title)
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Place, null, Modifier.size(20.dp), tint = Color(f.colourArgb))
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    who + " · " + SessionFormat.doseRateWithUnit(f.doseRateMicroSvH, locale, doseUnit),
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when {
                f.isMe -> Unit
                f.kept -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 8.dp)) {
                    Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.size(4.dp))
                    Text(stringResource(R.string.st_grp_kept), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                else -> FtSecondaryButton(onClick = { onKeep(f.uuid) }, modifier = Modifier.semantics { contentDescription = keepCd }) {
                    Text(stringResource(R.string.st_grp_keep))
                }
            }
        }
    }
}
