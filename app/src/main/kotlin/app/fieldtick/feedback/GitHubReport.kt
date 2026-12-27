package app.fieldtick.feedback

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import app.fieldtick.model.feedback.IssueKind
import app.fieldtick.ui.connect.startActivitySafely
import app.fieldtick.model.feedback.GitHubIssues
import app.fieldtick.model.feedback.IssueFacts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the "Report on GitHub" flow stands. */
sealed interface GitHubReportState {
    data object Idle : GitHubReportState
    /** Building the redacted ZIP and saving it. */
    data object Saving : GitHubReportState
    /** The ZIP is in Downloads as [fileName]; [url] is the prefilled form, [zip] the file for "Share...". */
    data class Saved(val fileName: String, val url: String, val zip: Uri) : GitHubReportState
    data object Failed : GitHubReportState
}

/**
 * Report on GitHub: first build the redacted bug-report ZIP and save it where the user can find it (Downloads),
 * then offer the prefilled bug form. The user taps "Open GitHub" themselves, after reading the checklist; nothing
 * is sent by the app. Shared by Diagnostics and the post-crash prompt.
 */
class GitHubReportFlow(
    private val scope: CoroutineScope,
    private val buildZip: suspend () -> Uri,
    /** Saves the ZIP somewhere user-visible and returns its file name, or null when that failed. */
    private val saveZip: suspend (Uri) -> String?,
    private val facts: () -> IssueFacts,
    private val title: String = "",
    /** Which issue form the saved ZIP is reported on (bug report by default, detector request from the support flow). */
    private val kind: IssueKind = IssueKind.BUG,
) {
    private val _state = MutableStateFlow<GitHubReportState>(GitHubReportState.Idle)
    val state: StateFlow<GitHubReportState> = _state

    fun start() {
        if (_state.value == GitHubReportState.Saving) return
        _state.value = GitHubReportState.Saving
        scope.launch {
            _state.value = try {
                val zip = buildZip()
                val name = saveZip(zip)
                if (name == null) {
                    GitHubReportState.Failed
                } else {
                    GitHubReportState.Saved(name, GitHubIssues.newIssueUrl(kind, title, facts().copy(zipAttached = true)), zip)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                GitHubReportState.Failed
            }
        }
    }

    fun dismiss() {
        if (_state.value != GitHubReportState.Saving) _state.value = GitHubReportState.Idle
    }
}

/** Copies [zip] into the public Downloads folder (no permission needed) and returns its display name. */
suspend fun saveZipToDownloads(context: Context, zip: Uri): String? = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val name = zip.lastPathSegment?.substringAfterLast('/')?.takeIf { it.endsWith(".zip") } ?: "fieldtick-bug-report.zip"
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, "application/zip")
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@withContext null
    try {
        val copied = resolver.openInputStream(zip)?.use { input ->
            resolver.openOutputStream(target)?.use { out -> input.copyTo(out); true }
        } == true
        if (!copied) error("copy failed")
        resolver.update(target, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        // The store may have renamed it ("name (1).zip") when one already exists.
        resolver.query(target, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: name
    } catch (e: CancellationException) {
        runCatching { resolver.delete(target, null, null) }
        throw e
    } catch (_: Exception) {
        runCatching { resolver.delete(target, null, null) }
        null
    }
}

/** Opens [url] in the browser (a Custom Tab is not used: no extra dependency). False when there is no browser. */
fun Context.openInBrowser(url: String): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
    return startActivitySafely(intent)
}
