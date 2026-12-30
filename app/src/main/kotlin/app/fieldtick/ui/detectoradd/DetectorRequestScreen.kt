@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.ui.detectoradd

import app.fieldtick.designsystem.FtAlertDialog
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.relocation.BringIntoViewRequester
import app.fieldtick.R
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

/** Everything the screen can ask for; implemented by [DetectorRequestRoute] (Android effects) and the ViewModel. */
interface DetectorRequestActions {
    fun onTransport(t: RequestTransport) {}
    fun onQuery(q: String) {}
    fun onConsent(on: Boolean) {}
    fun onContinueAnyway() {}
    fun onConnectSupported() {}
    fun onEnableExperimental() {}
    fun onBugForSupported() {}
    fun onContinue() {}
    fun onRescan() {}
    fun onPick(c: RequestCandidate) {}
    fun onDismissKnown() {}
    fun onKnownDifferent() {}
    fun onSkipListening() {}
    fun onRetryCapture() {}
    fun onMark(action: GuidedAction?, note: String) {}
    fun onToggleGroup(g: CaptureGroup) {}
    fun onNote(s: String) {}
    fun onRetryZip() {}
    fun onReportOnGitHub() {}
    fun onShare() {}
    fun onCopySummary() {}
    fun onSaveLater() {}
    fun onSearchDupes() {}
    fun onSendSaved(r: SavedRequest) {}
    fun onDeleteSaved(id: String) {}
    fun onOpenMyIssues() {}
    fun onOpenIssue() {}
    fun onAnother() {}
    fun onDone() {}
    fun onCancel() {}
}

internal fun RequestTransport.labelRes(): Int = when (this) {
    RequestTransport.BLE -> R.string.dreq_transport_ble
    RequestTransport.SPP -> R.string.dreq_transport_spp
    RequestTransport.USB -> R.string.dreq_transport_usb
    RequestTransport.LAN -> R.string.dreq_transport_lan
    RequestTransport.AUDIO -> R.string.dreq_transport_audio
    RequestTransport.NOT_SURE -> R.string.dreq_transport_not_sure
}

internal fun DetectorGuideTransport.labelRes(): Int = when (this) {
    DetectorGuideTransport.BLE -> R.string.dreq_transport_ble
    DetectorGuideTransport.SPP -> R.string.dreq_transport_spp
    DetectorGuideTransport.USB -> R.string.dreq_transport_usb
    DetectorGuideTransport.LAN -> R.string.dreq_transport_lan
    DetectorGuideTransport.AUDIO -> R.string.dreq_transport_audio
    DetectorGuideTransport.SIMULATOR -> R.string.dreq_unknown
}

internal fun RequestStep.titleRes(): Int = when (this) {
    RequestStep.START -> R.string.dreq_step_start
    RequestStep.DISCOVER -> R.string.dreq_step_discover
    RequestStep.CAPTURE -> R.string.dreq_step_capture
    RequestStep.REVIEW -> R.string.dreq_step_review
    RequestStep.REPORT -> R.string.dreq_step_report
    RequestStep.NEXT -> R.string.dreq_step_next
}

/** The six-step "Request support for a detector" flow: header with progress, one task per step, a big primary button. */
@Composable
fun DetectorRequestScreen(state: DetectorRequestState, actions: DetectorRequestActions, modifier: Modifier = Modifier) {
    // The consent card sits below the fold on small screens: the hint beside Continue scrolls it into view.
    val consentRequester = remember { BringIntoViewRequester() }
    Column(modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            StepHeader(state.step)
            if (state.resumed && state.step == RequestStep.START || state.resumed && state.step == RequestStep.DISCOVER) {
                Text(stringResource(R.string.dreq_resumed), color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("dreq_resumed"))
            }
            when (state.step) {
                RequestStep.START -> StartStep(state, actions, consentRequester)
                RequestStep.DISCOVER -> DiscoverStep(state, actions)
                RequestStep.CAPTURE -> CaptureStep(state, actions)
                RequestStep.REVIEW -> ReviewStep(state, actions)
                RequestStep.REPORT -> ReportStep(state, actions)
                RequestStep.NEXT -> NextStep(state, actions)
            }
        }
        BottomBar(state, actions, consentRequester)
    }
}

@Composable
private fun StepHeader(step: RequestStep) {
    val of = stringResource(R.string.dreq_step_of, step.number, RequestStep.COUNT)
    val title = stringResource(step.titleRes())
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        // One TalkBack stop that reads "Step 2 of 6, Find your detector" as the heading of the page.
        modifier = Modifier.clearAndSetSemantics { heading(); contentDescription = "$of, $title" }.testTag("dreq_header"),
    ) {
        Text(of, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.headlineSmall)
        LinearProgressIndicator(progress = { step.number / RequestStep.COUNT.toFloat() }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun BottomBar(state: DetectorRequestState, actions: DetectorRequestActions, consentRequester: BringIntoViewRequester) {
    val scope = rememberCoroutineScope()
    val glove = LocalGloveMode.current
    val minH = if (glove) 64.dp else 56.dp
    val enabled = DetectorRequestLogic.canContinue(state)
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (state.step) {
                RequestStep.START -> {
                    // Say why Continue is off instead of leaving a dead button.
                    if (!enabled && !DetectorRequestLogic.blockedByPrecheck(state)) {
                        if (state.transport == null) {
                            Text(stringResource(R.string.dreq_hint_transport), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("dreq_hint_transport"))
                        } else if (!state.consent) {
                            FtTonalButton(
                                onClick = { scope.launch { consentRequester.bringIntoView() } },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("dreq_hint_consent"),
                            ) { Text(stringResource(R.string.dreq_hint_consent)) }
                        }
                    }
                    BigButton(R.string.dreq_continue, enabled, minH, "dreq_continue") { actions.onContinue() }
                }
                RequestStep.DISCOVER -> BigButton(R.string.dreq_start_capture, enabled, minH, "dreq_start_capture") { actions.onContinue() }
                RequestStep.CAPTURE -> when (state.capturePhase) {
                    CapturePhase.RUNNING -> BigButton(R.string.dreq_skip_listening, true, minH, "dreq_skip", tonal = true) { actions.onSkipListening() }
                    CapturePhase.FAILED -> {
                        BigButton(R.string.dreq_retry, true, minH, "dreq_retry") { actions.onRetryCapture() }
                        if (state.hasCapture) OutlinedButton(onClick = actions::onContinue, modifier = Modifier.fillMaxWidth().heightIn(min = minH).testTag("dreq_send_partial")) { Text(stringResource(R.string.dreq_send_partial)) }
                    }
                    CapturePhase.GUIDED -> BigButton(R.string.dreq_review_button, enabled, minH, "dreq_review") { actions.onContinue() }
                }
                RequestStep.REVIEW -> BigButton(R.string.dreq_continue, enabled, minH, "dreq_review_continue") { actions.onContinue() }
                RequestStep.REPORT -> {
                    val ready = state.written != null && state.report != ReportPhase.SAVING
                    if (state.report == ReportPhase.SAVED) {
                        BigButton(R.string.dreq_report_next, true, minH, "dreq_next") { actions.onContinue() }
                    } else {
                        BigButton(R.string.dreq_report_github, ready, minH, "dreq_github") { actions.onReportOnGitHub() }
                    }
                }
                RequestStep.NEXT -> BigButton(R.string.dreq_done, true, minH, "dreq_done") { actions.onDone() }
            }
            if (state.step != RequestStep.START && state.step != RequestStep.NEXT) {
                FtDialogDismissButton(onClick = actions::onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = minH).testTag("dreq_cancel")) {
                    Text(stringResource(R.string.dreq_cancel))
                }
            }
        }
    }
}

@Composable
private fun BigButton(label: Int, enabled: Boolean, minH: androidx.compose.ui.unit.Dp, tag: String, tonal: Boolean = false, onClick: () -> Unit) {
    val mod = Modifier.fillMaxWidth().heightIn(min = minH).testTag(tag)
    if (tonal) FilledTonalButton(onClick = onClick, enabled = enabled, modifier = mod) { Text(stringResource(label)) }
    else Button(onClick = onClick, enabled = enabled, modifier = mod) { Text(stringResource(label)) }
}

// ---- step 1 ----------------------------------------------------------------------------------------------

@Composable
private fun StartStep(state: DetectorRequestState, actions: DetectorRequestActions, consentRequester: BringIntoViewRequester) {
    Text(stringResource(R.string.dreq_intro), style = MaterialTheme.typography.bodyLarge)
    if (state.saved.isNotEmpty()) SavedList(state.saved, actions)

    Text(stringResource(R.string.dreq_transport_header), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RequestTransport.entries.forEach { t ->
            FilterChip(
                selected = state.transport == t,
                onClick = { actions.onTransport(t) },
                label = { Text(stringResource(t.labelRes())) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("dreq_transport_${t.name.lowercase()}"),
                // The default unselected outline (outlineVariant) nearly vanishes on the page colour; the standard `outline` token is legible.
                border = androidx.compose.material3.FilterChipDefaults.filterChipBorder(
                    enabled = true, selected = state.transport == t, borderColor = MaterialTheme.colorScheme.outline,
                ),
            )
        }
    }
    OutlinedTextField(
        value = state.query,
        onValueChange = actions::onQuery,
        label = { Text(stringResource(R.string.dreq_query_label)) },
        supportingText = { Text(stringResource(R.string.dreq_query_hint)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("dreq_query"),
    )
    PrecheckCard(state, actions)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth().bringIntoViewRequester(consentRequester).testTag("dreq_consent_card"),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.dreq_consent_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            listOf(R.string.dreq_collect_1, R.string.dreq_collect_2, R.string.dreq_collect_3, R.string.dreq_collect_4).forEach { Bullet(stringResource(it)) }
            Text(stringResource(R.string.dreq_never), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.dreq_nothing_leaves), style = MaterialTheme.typography.bodyMedium)
            CheckRow(state.consent, stringResource(R.string.dreq_consent_check), "dreq_consent", actions::onConsent)
        }
    }
}

@Composable
private fun Bullet(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("•", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.clearAndSetSemantics { })
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun CheckRow(checked: Boolean, label: String, tag: String, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun PrecheckCard(state: DetectorRequestState, actions: DetectorRequestActions) {
    val result = state.precheck
    val (title, body) = when (result) {
        is SupportCheckResult.Supported -> stringResource(R.string.dreq_supported_title, result.entry.displayName) to stringResource(R.string.dreq_supported_body)
        is SupportCheckResult.Experimental -> stringResource(R.string.dreq_experimental_title, result.entry.displayName) to
            stringResource(if (result.switchOn) R.string.dreq_experimental_off_body else R.string.dreq_experimental_on_body)
        else -> return
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
        modifier = Modifier.fillMaxWidth().testTag("dreq_precheck"),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(body, style = MaterialTheme.typography.bodyMedium)
            if (result is SupportCheckResult.Experimental && result.switchOn) {
                FilledTonalButton(onClick = actions::onEnableExperimental, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("dreq_enable_experimental")) {
                    Text(stringResource(R.string.dreq_turn_on_experimental))
                }
            } else {
                FilledTonalButton(onClick = actions::onConnectSupported, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("dreq_connect_it")) {
                    Text(stringResource(R.string.dreq_connect_it))
                }
            }
            if (result is SupportCheckResult.Supported) {
                OutlinedButton(onClick = actions::onBugForSupported, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("dreq_bug_supported")) {
                    Text(stringResource(R.string.dreq_report_bug))
                }
            }
            if (!state.precheckOverridden) {
                FtTonalButton(onClick = actions::onContinueAnyway, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("dreq_continue_anyway")) {
                    Text(stringResource(R.string.dreq_continue_anyway))
                }
            }
        }
    }
}

@Composable
private fun SavedList(saved: List<SavedRequest>, actions: DetectorRequestActions) {
    val now = System.currentTimeMillis()
    Text(stringResource(R.string.dreq_saved_header), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    saved.forEach { r ->
        val name = r.model.ifBlank { stringResource(R.string.dreq_saved_unknown) }
        val days = SavedRequests.daysLeft(r, now)
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh), modifier = Modifier.fillMaxWidth().testTag("dreq_saved_${r.id}")) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall)
                Text(pluralStringResource(R.plurals.dreq_saved_days, days, days), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    val sendDesc = stringResource(R.string.dreq_saved_send_desc, name)
                    val deleteDesc = stringResource(R.string.dreq_saved_delete_desc, name)
                    FilledTonalButton(
                        onClick = { actions.onSendSaved(r) },
                        modifier = Modifier.heightIn(min = 56.dp).semantics { contentDescription = sendDesc },
                    ) { Text(stringResource(R.string.dreq_saved_send)) }
                    FtTonalButton(
                        onClick = { actions.onDeleteSaved(r.id) },
                        modifier = Modifier.heightIn(min = 56.dp).semantics { contentDescription = deleteDesc },
                    ) { Text(stringResource(R.string.dreq_saved_delete)) }
                }
            }
        }
    }
}

// ---- step 2 ----------------------------------------------------------------------------------------------

@Composable
private fun DiscoverStep(state: DetectorRequestState, actions: DetectorRequestActions) {
    Text(stringResource(R.string.dreq_discover_intro), style = MaterialTheme.typography.bodyLarge)
    if (state.discovering) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LoadingIndicator(Modifier.size(32.dp))
            Text(stringResource(R.string.dreq_scanning), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
    } else if (state.candidates.isEmpty()) {
        NothingFoundCard(actions)
    } else {
        FtTonalButton(onClick = actions::onRescan, modifier = Modifier.heightIn(min = 48.dp).testTag("dreq_rescan")) {
            Text(stringResource(R.string.dreq_rescan))
        }
    }
    state.candidates.forEach { c ->
        val selected = state.selected?.id == c.id
        val tag = if (c.known) stringResource(R.string.dreq_supported_tag) else stringResource(R.string.dreq_unknown_tag)
        val selectedLabel = stringResource(R.string.dreq_candidate_selected)
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .selectable(selected = selected, role = Role.RadioButton, onClick = { actions.onPick(c) })
                .semantics { if (selected) stateDescription = selectedLabel }
                .testTag("dreq_candidate_${c.id}"),
        ) {
            Row(Modifier.padding(16.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = selected, onClick = null)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(c.title.ifBlank { stringResource(R.string.dreq_saved_unknown) }, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(tag, stringResource(c.transport.labelRes()), c.detail.takeIf { it.isNotBlank() }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                c.signalDbm?.let { Text(stringResource(R.string.dreq_signal, app.fieldtick.model.DoseFormat.fixed(it.toDouble(), 0, androidx.compose.ui.platform.LocalLocale.current.platformLocale)), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
            }
        }
    }
    if (state.discovering || state.candidates.isNotEmpty()) Text(stringResource(R.string.dreq_not_listed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

    state.knownPicked?.let { c ->
        FtAlertDialog(
            onDismissRequest = actions::onDismissKnown,
            title = { Text(stringResource(R.string.dreq_known_title)) },
            text = { Text(stringResource(R.string.dreq_known_body, c.driverName ?: c.title)) },
            confirmButton = { FilledTonalButton(onClick = actions::onConnectSupported) { Text(stringResource(R.string.dreq_connect_it)) } },
            dismissButton = {
                Row {
                    FtDialogDismissButton(onClick = actions::onKnownDifferent) { Text(stringResource(R.string.dreq_known_different)) }
                    FtTonalButton(onClick = actions::onDismissKnown) { Text(stringResource(R.string.dreq_cancel)) }
                }
            },
        )
    }
}

/** Empty result of a scan (it found nothing, or timed out): what to check and two pill actions. */
@Composable
private fun NothingFoundCard(actions: DetectorRequestActions) {
    var help by remember { mutableStateOf(false) }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth().testTag("dreq_nothing_found"),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.dreq_none_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            listOf(R.string.dreq_none_tip_1, R.string.dreq_none_tip_2, R.string.dreq_none_tip_3).forEach { Bullet(stringResource(it)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                FilledTonalButton(onClick = actions::onRescan, modifier = Modifier.heightIn(min = 48.dp).testTag("dreq_rescan")) { Text(stringResource(R.string.dreq_scan_again)) }
                OutlinedButton(onClick = { help = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("dreq_help")) { Text(stringResource(R.string.dreq_help)) }
            }
        }
    }
    if (help) {
        FtAlertDialog(
            onDismissRequest = { help = false },
            title = { Text(stringResource(R.string.dreq_help_title)) },
            text = { Text(stringResource(R.string.dreq_help_body)) },
            confirmButton = { FtDialogConfirmButton(onClick = { help = false }) { Text(stringResource(R.string.dreq_help_close)) } },
        )
    }
}

// ---- step 3 ----------------------------------------------------------------------------------------------

@Composable
private fun CaptureStep(state: DetectorRequestState, actions: DetectorRequestActions) {
    when (state.capturePhase) {
        CapturePhase.RUNNING -> {
            Text(stringResource(R.string.dreq_capture_running, state.selected?.title.orEmpty().ifBlank { stringResource(R.string.dreq_saved_unknown) }), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.dreq_capture_hint), style = MaterialTheme.typography.bodyMedium)
            val total = DetectorRequestLogic.LISTEN_SECONDS
            val elapsed = state.elapsedSeconds.coerceAtMost(total)
            val progressText = stringResource(R.string.dreq_elapsed, elapsed, total)
            LinearProgressIndicator(
                progress = { elapsed / total.toFloat() },
                modifier = Modifier.fillMaxWidth().semantics { stateDescription = progressText }.testTag("dreq_progress"),
            )
            Text(progressText, style = MaterialTheme.typography.bodyMedium)
            StageList(state)
            if (state.frames > 0) Text(pluralStringResource(R.plurals.dreq_frames, state.frames, state.frames), style = MaterialTheme.typography.bodyMedium)
        }
        CapturePhase.FAILED -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.error)
                Text(stringResource(R.string.dreq_capture_failed), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { heading() }.testTag("dreq_failed_title"))
            }
            Text(stringResource(if (state.hasCapture) R.string.dreq_capture_failed_partial else R.string.dreq_capture_failed_none), style = MaterialTheme.typography.bodyMedium)
            state.failReason?.let { Text(stringResource(R.string.dreq_reason, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        CapturePhase.GUIDED -> GuidedActions(state, actions)
    }
}

@Composable
private fun StageList(state: DetectorRequestState) {
    val done = stringResource(R.string.dreq_stage_done)
    val current = stringResource(R.string.dreq_stage_current)
    val pending = stringResource(R.string.dreq_stage_pending)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CaptureStage.entries.forEach { stage ->
            val status = when {
                stage in state.stagesDone -> done
                stage == state.stage -> current
                else -> pending
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 40.dp).semantics(mergeDescendants = true) { stateDescription = status },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    stage in state.stagesDone -> Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                    stage == state.stage -> LoadingIndicator(Modifier.size(24.dp))
                    else -> Icon(Icons.Rounded.RadioButtonUnchecked, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(24.dp))
                }
                Spacer(Modifier.width(12.dp))
                Text(stringResource(stage.labelRes()), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

private fun CaptureStage.labelRes(): Int = when (this) {
    CaptureStage.ADVERTISEMENT -> R.string.dreq_stage_advertisement
    CaptureStage.CONNECT -> R.string.dreq_stage_connect
    CaptureStage.SERVICES -> R.string.dreq_stage_services
    CaptureStage.DEVICE_INFO -> R.string.dreq_stage_device_info
    CaptureStage.LISTEN -> R.string.dreq_stage_listen
}

private fun GuidedAction.labelRes(): Int = when (this) {
    GuidedAction.PRESS_BUTTON -> R.string.dreq_action_press
    GuidedAction.CHANGE_MODE -> R.string.dreq_action_mode
    GuidedAction.SOURCE -> R.string.dreq_action_source
    GuidedAction.RESET_DOSE -> R.string.dreq_action_reset
}

@Composable
private fun GuidedActions(state: DetectorRequestState, actions: DetectorRequestActions) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.dreq_capture_done), style = MaterialTheme.typography.titleMedium)
    }
    Text(stringResource(R.string.dreq_guided_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    Text(stringResource(R.string.dreq_guided_body), style = MaterialTheme.typography.bodyMedium)
    GuidedAction.entries.forEach { a ->
        val count = state.markers.count { it.action == a }
        FilledTonalButton(
            onClick = { actions.onMark(a, "") },
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag("dreq_action_${a.name.lowercase()}"),
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(a.labelRes()), style = MaterialTheme.typography.titleSmall)
                if (count > 0) Text(pluralStringResource(R.plurals.dreq_marked, count, count), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    var note by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(
        value = note,
        onValueChange = { note = it.take(DetectorRequestViewModel.MAX_MARKER_NOTE) },
        label = { Text(stringResource(R.string.dreq_note_label)) },
        supportingText = { Text(stringResource(R.string.dreq_note_hint)) },
        modifier = Modifier.fillMaxWidth().testTag("dreq_marker_note"),
    )
    OutlinedButton(
        onClick = { actions.onMark(null, note.trim()); note = "" },
        enabled = note.isNotBlank(),
        modifier = Modifier.heightIn(min = 56.dp).testTag("dreq_add_note"),
    ) { Text(stringResource(R.string.dreq_note_add)) }
    if (state.markers.isNotEmpty()) {
        Text(stringResource(R.string.dreq_markers_header), style = MaterialTheme.typography.titleSmall)
        state.markers.takeLast(8).forEach { m ->
            Text(
                "• " + (m.action?.let { stringResource(it.labelRes()) } ?: stringResource(R.string.dreq_marker_note)) + (m.note.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

// ---- step 4 ----------------------------------------------------------------------------------------------

private fun CaptureGroup.labelRes(): Int = when (this) {
    CaptureGroup.ADVERTISEMENT -> R.string.dreq_group_advertisement
    CaptureGroup.SERVICES -> R.string.dreq_group_services
    CaptureGroup.DEVICE_INFO -> R.string.dreq_group_device_info
    CaptureGroup.RAW_FRAMES -> R.string.dreq_group_raw_frames
    CaptureGroup.MARKERS -> R.string.dreq_group_markers
    CaptureGroup.READINGS -> R.string.dreq_group_readings
    CaptureGroup.LOGS -> R.string.dreq_group_logs
    CaptureGroup.APP_SETTINGS -> R.string.dreq_group_app_settings
    CaptureGroup.NOTES -> R.string.dreq_group_notes
}

@Composable
private fun ReviewStep(state: DetectorRequestState, actions: DetectorRequestActions) {
    Text(stringResource(R.string.dreq_review_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    Text(stringResource(R.string.dreq_review_body), style = MaterialTheme.typography.bodyMedium)
    val unknown = stringResource(R.string.dreq_unknown)
    val facts = state.facts
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh), modifier = Modifier.fillMaxWidth().testTag("dreq_summary")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FactLine(R.string.dreq_label_detector, DetectorRequestLogic.displayModel(facts, state.selected, state.query).ifBlank { unknown })
            FactLine(R.string.dreq_label_transport, (facts?.transport ?: state.transport?.guide)?.let { stringResource(it.labelRes()) } ?: unknown)
            FactLine(R.string.dreq_label_firmware, facts?.firmware.orEmpty().ifBlank { unknown })
            FactLine(R.string.dreq_label_capabilities, facts?.capabilities.orEmpty().joinToString(", ").ifBlank { unknown })
        }
    }
    if (state.reviewLoading) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LoadingIndicator(Modifier.size(32.dp)); Text(stringResource(R.string.dreq_report_preparing))
        }
    } else if (state.review.isEmpty()) {
        Text(stringResource(R.string.dreq_review_empty), color = MaterialTheme.colorScheme.error)
    }
    val context = LocalContext.current
    state.review.forEach { g ->
        ReviewGroupCard(g, included = g.group in state.included, sizeText = Formatter.formatShortFileSize(context, g.sizeBytes)) { actions.onToggleGroup(g.group) }
    }
    if (state.review.isNotEmpty() && state.included.isEmpty()) {
        Text(stringResource(R.string.dreq_review_pick_one), color = MaterialTheme.colorScheme.error)
    }
    OutlinedTextField(
        value = state.note,
        onValueChange = actions::onNote,
        label = { Text(stringResource(R.string.dreq_review_note_label)) },
        supportingText = { Text(stringResource(R.string.dreq_review_note_warning)) },
        modifier = Modifier.fillMaxWidth().testTag("dreq_review_note"),
    )
    HorizontalDivider()
    Text(stringResource(R.string.dreq_not_included_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
    Text(stringResource(R.string.dreq_not_included_body), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun FactLine(label: Int, value: String) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.35f))
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.65f))
    }
}

@Composable
private fun ReviewGroupCard(g: ReviewGroup, included: Boolean, sizeText: String, onToggle: () -> Unit) {
    var expanded by rememberSaveable(g.group.name) { mutableStateOf(false) }
    val title = stringResource(g.group.labelRes())
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh), modifier = Modifier.fillMaxWidth().testTag("dreq_group_${g.group.name.lowercase()}")) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .toggleable(value = included, enabled = g.optional, role = Role.Checkbox, onValueChange = { onToggle() })
                    .semantics { contentDescription = title },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = included, onCheckedChange = null, enabled = g.optional)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(
                        pluralStringResource(R.plurals.dreq_group_meta, g.itemCount, g.itemCount, sizeText) + if (!g.optional) " · " + stringResource(R.string.dreq_group_required) else "",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (g.removedSummary.isNotBlank()) {
                Text(g.removedSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (g.preview.isNotBlank()) {
                if (expanded) {
                    Text(g.preview, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(vertical = 8.dp))
                }
                FtTonalButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (expanded) R.string.dreq_preview_hide else R.string.dreq_preview_show))
                }
            }
        }
    }
}

// ---- step 5 ----------------------------------------------------------------------------------------------

@Composable
private fun ReportStep(state: DetectorRequestState, actions: DetectorRequestActions) {
    val context = LocalContext.current
    when {
        state.report == ReportPhase.SAVING || (state.written == null && state.report != ReportPhase.FAILED) -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LoadingIndicator(Modifier.size(40.dp)); Text(stringResource(R.string.dreq_report_preparing), style = MaterialTheme.typography.bodyLarge)
        }
        state.report == ReportPhase.FAILED && state.written == null -> {
            Text(stringResource(R.string.dreq_report_failed), color = MaterialTheme.colorScheme.error)
            FilledTonalButton(onClick = actions::onRetryZip, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.dreq_retry)) }
        }
        else -> state.written?.let { w ->
            Text(stringResource(R.string.dreq_report_ready), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.dreq_report_file, w.fileName, Formatter.formatShortFileSize(context, w.sizeBytes)), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.dreq_report_how), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.dreq_report_prefilled), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (state.report == ReportPhase.SAVED) {
                OutlinedButton(onClick = actions::onReportOnGitHub, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.dreq_report_github_again))
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = actions::onShare, modifier = Modifier.heightIn(min = 56.dp).testTag("dreq_share")) { Text(stringResource(R.string.dreq_share_elsewhere)) }
                OutlinedButton(onClick = actions::onCopySummary, modifier = Modifier.heightIn(min = 56.dp).testTag("dreq_copy")) { Text(stringResource(R.string.dreq_copy_summary)) }
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.dreq_save_later_hint), style = MaterialTheme.typography.bodyMedium)
                    FilledTonalButton(onClick = actions::onSaveLater, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("dreq_save_later")) {
                        Text(stringResource(R.string.dreq_save_later))
                    }
                }
            }
            FtTonalButton(onClick = actions::onSearchDupes, modifier = Modifier.heightIn(min = 56.dp).testTag("dreq_dupes")) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.dreq_search_dupes))
            }
        }
    }
}

// ---- step 6 ----------------------------------------------------------------------------------------------

@Composable
private fun NextStep(state: DetectorRequestState, actions: DetectorRequestActions) {
    Text(
        stringResource(if (state.savedForLater) R.string.dreq_next_title_saved else R.string.dreq_next_title_sent),
        style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() },
    )
    if (state.savedForLater) {
        Text(stringResource(R.string.dreq_next_saved_body), style = MaterialTheme.typography.bodyLarge)
    } else {
        listOf(R.string.dreq_next_1, R.string.dreq_next_2, R.string.dreq_next_3).forEachIndexed { i, res ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${i + 1}.", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clearAndSetSemantics { })
                Text(stringResource(res), style = MaterialTheme.typography.bodyLarge)
            }
        }
        FilledTonalButton(onClick = actions::onOpenMyIssues, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("dreq_my_issues")) {
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.dreq_open_my_issues))
        }
        FtTonalButton(onClick = actions::onSearchDupes, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.dreq_search_dupes)) }
    }
    HorizontalDivider()
    Text(stringResource(R.string.dreq_technical), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FtTonalButton(onClick = actions::onOpenIssue, modifier = Modifier.heightIn(min = 56.dp).testTag("dreq_open_issue")) { Text(stringResource(R.string.dreq_open_issue)) }
    OutlinedButton(onClick = actions::onAnother, modifier = Modifier.heightIn(min = 56.dp).testTag("dreq_another")) { Text(stringResource(R.string.dreq_another)) }
}
