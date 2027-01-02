@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.feedback

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.crash.shareZip
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtBadge
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtIconButton
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.FtLoadingIndicator

/**
 * Explains and drives [GitHubReportFlow]: while the ZIP is being saved, a short progress dialog; once saved, a
 * checklist with "Open GitHub" (the one tonal action) and "Share elsewhere" for other apps.
 */
@Composable
fun GitHubReportDialog(
    state: GitHubReportState,
    onDismiss: () -> Unit,
    onNoBrowser: () -> Unit = {},
    /** True for the detector-request flow: the wording is about a capture ZIP and the detector form. */
    detectorRequest: Boolean = false,
    /** Called when the user taps "Open GitHub" (the ZIP is already in Downloads at that point). */
    onOpened: () -> Unit = {},
) {
    val context = LocalContext.current
    when (state) {
        GitHubReportState.Idle -> Unit
        GitHubReportState.Saving -> FtAlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.ft_gh_report)) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FtLoadingIndicator(size = 40.dp)
                    Spacer(Modifier.width(16.dp))
                    Text(stringResource(if (detectorRequest) R.string.dreq_gh_saving else R.string.ft_gh_saving))
                }
            },
            confirmButton = {},
        )
        GitHubReportState.Failed -> FtAlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.ft_gh_report)) },
            text = { Text(stringResource(if (detectorRequest) R.string.dreq_gh_failed else R.string.ft_gh_failed)) },
            confirmButton = { FtDialogConfirmButton(onClick = onDismiss) { Text(stringResource(R.string.ft_gh_close)) } },
        )
        is GitHubReportState.Saved -> {
            val title = stringResource(R.string.ft_crash_share_title)
            FtAlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.ft_gh_report)) },
                text = {
                    Column {
                        Text(stringResource(if (detectorRequest) R.string.dreq_gh_saved else R.string.ft_gh_saved, state.fileName), style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.size(12.dp))
                        Text(stringResource(if (detectorRequest) R.string.dreq_gh_checklist else R.string.ft_gh_checklist), style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.size(12.dp))
                        Text(
                            stringResource(if (detectorRequest) R.string.dreq_gh_contents else R.string.ft_gh_contents),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                dismissButton = {
                    Row {
                        FtDialogDismissButton(onClick = { context.shareZip(state.zip, title) }) { Text(stringResource(R.string.ft_gh_share)) }
                        FtTonalButton(onClick = onDismiss) { Text(stringResource(R.string.ft_gh_close)) }
                    }
                },
                confirmButton = {
                    FtTonalButton(onClick = { if (context.openInBrowser(state.url)) onOpened() else onNoBrowser() }) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.ft_gh_open))
                    }
                },
            )
        }
    }
}

/**
 * A compact icon button for troubleshooting screens ("Map not loading? Report it"). It opens the bug form with a
 * one-line [summary]; [label] is its accessibility label and long-press tooltip. While something is actually
 * failing ([failing]) it carries an error badge dot so it stands out.
 */
@Composable
fun GitHubHelpLink(label: String, title: String, summary: String, modifier: Modifier = Modifier, failing: Boolean = false) {
    val context = LocalContext.current
    val noBrowser = stringResource(R.string.ft_gh_no_browser)
    val open = {
        if (!context.openBugForm(title, summary)) {
            android.widget.Toast.makeText(context, noBrowser, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    FtIconButton(label = label, onClick = open, modifier = modifier.size(if (LocalGloveMode.current) 56.dp else 48.dp), tooltip = true) {
        BadgedBox(badge = { if (failing) FtBadge(modifier = Modifier.testTag(REPORT_BADGE_TAG), containerColor = MaterialTheme.colorScheme.error) }) {
            Icon(Icons.Rounded.BugReport, contentDescription = null)
        }
    }
}

const val REPORT_BADGE_TAG = "ft_report_failing_badge"
