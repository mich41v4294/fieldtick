@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.FormatListBulleted
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.model.feedback.FeedbackLink
import app.fieldtick.settings.R
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group

/**
 * Help and feedback: the GitHub issue forms, one tap away (Settings and About). Every row opens the browser on a
 * form that the host prefills with non-personal facts; nothing is sent by the app.
 */
internal fun LazyListScope.feedbackGroup(key: String, onOpen: (FeedbackLink) -> Unit) {
    group(key, header = { stringResource(R.string.feedback_header) }, footer = { stringResource(R.string.feedback_footer) }) {
        feedbackRow(FeedbackLink.REPORT_PROBLEM, Icons.Outlined.BugReport, R.string.feedback_report, R.string.feedback_report_summary, onOpen)
        feedbackRow(FeedbackLink.REQUEST_FEATURE, Icons.Outlined.Lightbulb, R.string.feedback_feature, R.string.feedback_feature_summary, onOpen)
        feedbackRow(FeedbackLink.REQUEST_DETECTOR, Icons.Outlined.Sensors, R.string.feedback_detector, R.string.feedback_detector_summary, onOpen)
        feedbackRow(FeedbackLink.KNOWN_ISSUES, Icons.Outlined.FormatListBulleted, R.string.feedback_known, R.string.feedback_known_summary, onOpen)
    }
}

private fun app.fieldtick.settings.components.GroupScope.feedbackRow(
    link: FeedbackLink,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: Int,
    summary: Int,
    onOpen: (FeedbackLink) -> Unit,
) = row {
    NavRow(
        it, stringResource(title), onClick = { onOpen(link) },
        summary = stringResource(summary), leading = { RowIcon(icon) },
        trailing = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = stringResource(R.string.about_open_link)) },
        showChevron = false,
    )
}

/** The one-time "Found a problem? Report it on GitHub" tip: dismissible, never comes back once dismissed or used. */
internal fun LazyListScope.feedbackTip(key: String, onReport: () -> Unit, onDismiss: () -> Unit) {
    block(key, topPadding = false) {
        val cs = MaterialTheme.colorScheme
        Card(
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = cs.secondaryContainer, contentColor = cs.onSecondaryContainer),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.feedback_tip_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.feedback_tip_body), style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.feedback_tip_dismiss)) }
                    FilledTonalButton(onClick = onReport) { Text(stringResource(R.string.diag_github)) }
                }
            }
        }
    }
}
