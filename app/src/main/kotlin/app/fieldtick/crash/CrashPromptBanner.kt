@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.crash

import app.fieldtick.ui.share.ShareChooser
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.feedback.GitHubReportDialog
import app.fieldtick.ui.connect.startActivitySafely
import app.fieldtick.designsystem.FtElevation
import app.fieldtick.designsystem.FtTonalButton

/**
 * Non-blocking prompt at the bottom of the app after a crash. It is a small tonal card, not a dialog, so a survey
 * keeps running and the screen underneath stays usable.
 */
@Composable
fun CrashPromptHost(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val vm: CrashPromptViewModel = viewModel(factory = CrashPromptViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    val title = stringResource(R.string.ft_crash_share_title)
    LaunchedEffect(vm) { vm.shares.collect { context.shareZip(it, title) } }
    val github by vm.githubState.collectAsStateWithLifecycle()
    val noBrowser = stringResource(R.string.ft_gh_no_browser)
    GitHubReportDialog(github, onDismiss = vm::dismissGitHub, onNoBrowser = { android.widget.Toast.makeText(context, noBrowser, android.widget.Toast.LENGTH_SHORT).show() })
    if (!state.visible) return
    Box(modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
        CrashPromptCard(state, onShare = vm::share, onNotNow = vm::notNow, onDontAsk = vm::dontAskAgain, onReport = vm::reportOnGitHub)
    }
}

@Composable
internal fun CrashPromptCard(
    state: CrashPromptState,
    onShare: () -> Unit,
    onNotNow: () -> Unit,
    onDontAsk: () -> Unit,
    onReport: () -> Unit = {},
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        tonalElevation = FtElevation.raised,
        shadowElevation = FtElevation.raised,
        modifier = Modifier.fillMaxWidth().semantics {
            testTag = "crash_prompt"
            liveRegion = LiveRegionMode.Polite
        },
    ) {
        Column(Modifier.padding(start = 16.dp, top = 16.dp, end = 8.dp, bottom = 8.dp)) {
            Text(
                stringResource(if (state.failed) R.string.ft_crash_failed else R.string.ft_crash_prompt),
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            ) {
                FtTonalButton(onClick = onDontAsk, enabled = !state.busy) { Text(stringResource(R.string.ft_crash_dont_ask)) }
                FtTonalButton(onClick = onNotNow, enabled = !state.busy) { Text(stringResource(R.string.ft_crash_not_now)) }
                FtTonalButton(onClick = onShare, enabled = !state.busy, modifier = Modifier.semantics { testTag = "crash_prompt_share" }) {
                    Text(stringResource(R.string.ft_crash_share))
                }
                FtTonalButton(onClick = onReport, enabled = !state.busy, modifier = Modifier.semantics { testTag = "crash_prompt_github" }) {
                    Text(stringResource(R.string.ft_gh_report))
                }
            }
        }
    }
}

/** Opens the Android share sheet for [uri]; the user chooses the destination. */
fun Context.shareZip(uri: Uri, title: String): Boolean {
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/zip")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // ClipData carries the read grant through the chooser to the picked app.
    send.clipData = ClipData.newRawUri(title, uri)
    return startActivitySafely(ShareChooser.create(this, send, title))
}
