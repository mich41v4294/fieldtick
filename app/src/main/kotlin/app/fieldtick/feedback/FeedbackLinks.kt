package app.fieldtick.feedback

import android.content.Context
import app.fieldtick.app
import app.fieldtick.model.feedback.FeedbackLink
import app.fieldtick.model.feedback.GitHubIssues
import app.fieldtick.model.feedback.IssueKind

/** The GitHub URL for a Settings / About feedback link, prefilled with non-personal facts. */
fun feedbackUrl(context: Context, link: FeedbackLink): String {
    val survey = runCatching { context.app.graph.state.value }.getOrNull()
    val facts = issueFacts(context, survey)
    return when (link) {
        FeedbackLink.REPORT_PROBLEM -> GitHubIssues.newIssueUrl(IssueKind.BUG, "", facts)
        FeedbackLink.REQUEST_FEATURE -> GitHubIssues.newIssueUrl(IssueKind.FEATURE)
        FeedbackLink.REQUEST_DETECTOR -> GitHubIssues.newIssueUrl(IssueKind.DETECTOR, "", facts)
        FeedbackLink.KNOWN_ISSUES -> GitHubIssues.listUrl()
    }
}

/** Opens a feedback link in the browser; false when there is no browser. */
fun Context.openFeedbackLink(link: FeedbackLink): Boolean = openInBrowser(feedbackUrl(this, link))

/**
 * Opens the bug form with a one-line [summary] (for example "GPX import failed: ParseException"). Contextual entry
 * points use this; never pass file content, names, paths or positions.
 */
fun Context.openBugForm(title: String, summary: String): Boolean {
    val survey = runCatching { app.graph.state.value }.getOrNull()
    return openInBrowser(GitHubIssues.newIssueUrl(IssueKind.BUG, title, issueFacts(this, survey, summary = summary)))
}
