package app.fieldtick.groupui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtBannerAction
import app.fieldtick.designsystem.FtNavRow
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtRowGroup
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.designsystem.FtSectionHeader
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.FtTone
import app.fieldtick.groupui.R
import app.fieldtick.groupui.model.PastGroupUi
import app.fieldtick.groupui.model.PastReason

/** "Delete friends' data from this group?" with Keep / Delete pills (asked when leaving or dissolving, and for a past group). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FriendsDataDialog(onKeep: () -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ft_grp_friends_data_title)) },
        text = { Text(stringResource(R.string.ft_grp_friends_data_body)) },
        confirmButton = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FtSecondaryButton(onClick = onKeep, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_grp_friends_data_keep)) }
                FtPrimaryButton(
                    onClick = onDelete, modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                ) { Text(stringResource(R.string.ft_grp_friends_data_delete)) }
            }
        },
    )
}

/** A group that ended without my doing (dissolved, or I was removed): what happened, and the question about friends' data. */
@Composable
internal fun PastGroupNotice(g: PastGroupUi, onKeep: () -> Unit, onDelete: () -> Unit) {
    FtBanner(
        title = stringResource(if (g.reason == PastReason.REMOVED) R.string.ft_grp_notice_removed_title else R.string.ft_grp_notice_dissolved_title, g.name),
        message = stringResource(R.string.ft_grp_notice_body),
        tone = FtTone.Warn,
        actionLabel = stringResource(R.string.ft_grp_friends_data_delete),
        onAction = onDelete,
        secondaryActions = listOf(FtBannerAction(stringResource(R.string.ft_grp_friends_data_keep), onKeep)),
    )
}

/** The read-only "Past groups" section: each row opens the group's leaderboards; kept friends' data can be deleted from here. */
@Composable
internal fun PastGroupsSection(groups: List<PastGroupUi>, onOpen: (PastGroupUi) -> Unit, onDelete: (PastGroupUi) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FtSectionHeader(stringResource(R.string.ft_grp_past_header), padding = PaddingValues(vertical = FtSpacing.s))
        FtRowGroup {
            for (g in groups) row { shapes ->
                FtNavRow(title = g.name, summary = pastSummary(g), onClick = { onOpen(g) }, shapes = shapes)
            }
        }
        // One pill per group whose friends' data is still here (kept, or not answered yet).
        for (g in groups.filter { it.friendsData && it.id != null && !it.deletePending }) {
            FtTonalButton(onClick = { onDelete(g) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.ft_grp_past_delete_action, g.name))
            }
        }
    }
}

@Composable
private fun pastSummary(g: PastGroupUi): String {
    val why = stringResource(
        when (g.reason) {
            PastReason.LEFT -> R.string.ft_grp_past_left
            PastReason.DISSOLVED -> R.string.ft_grp_past_dissolved
            PastReason.REMOVED -> R.string.ft_grp_past_removed
            PastReason.UNKNOWN -> R.string.ft_grp_past_unknown
        },
    )
    val data = stringResource(
        when {
            // the delete waits until a friend has the news: my leave, or the dissolve I made
            g.deletePending -> if (g.reason == PastReason.DISSOLVED) R.string.ft_grp_past_delete_pending_dissolve else R.string.ft_grp_past_delete_pending
            g.friendsData -> R.string.ft_grp_past_data_kept
            else -> R.string.ft_grp_past_data_deleted
        },
    )
    return "$why · $data"
}
