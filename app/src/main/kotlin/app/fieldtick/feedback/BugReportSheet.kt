@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.fieldtick.feedback

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.model.feedback.FeedbackLink
import app.fieldtick.ui.connect.startActivitySafely
import app.fieldtick.ui.share.ShareChooser
import app.fieldtick.designsystem.FtTonalButton

/**
 * The short step between "Report a problem" and the browser: says what will be included, that GitHub needs an
 * account, and offers the alternatives (copy, share by e-mail or messaging) next to the encouraged GitHub issue.
 */
@Composable
fun BugReportSheet(onDismiss: () -> Unit, onNoBrowser: () -> Unit = {}) {
    val context = LocalContext.current
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    val report = remember(language) {
        val survey = runCatching { context.app.graph.state.value }.getOrNull()
        BugReportText.build(issueFacts(context, survey), language)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val copied = stringResource(R.string.bugrep_copied)
        val shareTitle = stringResource(R.string.bugrep_share_subject)
        BugReportContent(
            report = report,
            onOpenGitHub = { if (context.openFeedbackLink(FeedbackLink.REPORT_PROBLEM)) onDismiss() else onNoBrowser() },
            onCopy = { copyReport(context, report); Toast.makeText(context, copied, Toast.LENGTH_SHORT).show() },
            onShare = { if (shareReport(context, report, shareTitle)) onDismiss() },
        )
    }
}

/** The sheet's content: what is included, the GitHub-account note and the three ways to send it. */
@Composable
internal fun BugReportContent(report: String, onOpenGitHub: () -> Unit, onCopy: () -> Unit, onShare: () -> Unit) {
    Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
    // The send actions stay pinned below the scrolling report preview.
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.bugrep_title), style = MaterialTheme.typography.titleLarge)
        Text(
            stringResource(R.string.bugrep_intro),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            stringResource(R.string.bugrep_preview_title),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
        )
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
            Text(report, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp))
        }
        Text(
            stringResource(R.string.bugrep_privacy),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
        )
    }
        // The encouraged path is the big filled pill; the alternatives wrap below it instead of hiding in an overflow menu.
        Button(onClick = onOpenGitHub, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.bugrep_open))
        }
        FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilledTonalButton(onClick = onCopy) {
                Icon(Icons.Rounded.ContentCopy, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.bugrep_copy))
            }
            FtTonalButton(onClick = onShare) {
                Icon(Icons.Rounded.Share, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.bugrep_share))
            }
        }
    }
}

private fun copyReport(context: Context, report: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("FieldTick problem report", report))
}

private fun shareReport(context: Context, report: String, subject: String): Boolean {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, subject)
        .putExtra(Intent.EXTRA_TEXT, report)
    return context.startActivitySafely(ShareChooser.create(context, send, subject))
}
