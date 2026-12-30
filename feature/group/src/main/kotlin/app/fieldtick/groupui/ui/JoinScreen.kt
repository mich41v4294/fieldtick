@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.designsystem.FtTextField
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.groupui.R
import app.fieldtick.groupui.model.JoinFailure
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.vm.JoinScreenState
import app.fieldtick.qr.QrScannerScreen
import app.fieldtick.qr.ScanVerdict

/**
 * Join: your name and colour first (shown to the group), then scan the invite or type the code. Both phones show the
 * same confirmation code while the inviter approves.
 */
@Composable
fun JoinScreen(
    state: JoinScreenState,
    onBack: () -> Unit,
    onDisplayName: (String) -> Unit,
    onColour: (Int) -> Unit,
    onCode: (String) -> Unit,
    onScanned: (String) -> Boolean,
    onJoinWithCode: () -> Unit,
    onRetry: () -> Unit,
    onOpenGroup: (String) -> Unit,
    modifier: Modifier = Modifier,
    startScanning: Boolean = false,
    /** "Try again" after the search found nobody for a while: a fresh search with the same code or invitation. */
    onSearchAgain: () -> Unit = {},
) {
    var scanning by rememberSaveable { mutableStateOf(startScanning) }
    val notInvite = stringResource(R.string.ft_grp_scan_not_invite)
    val join = state.join
    LaunchedEffect(join) { if (join !is JoinUiState.Idle) scanning = false }

    if (scanning) {
        QrScannerScreen(
            title = stringResource(R.string.ft_grp_scan_title),
            hint = stringResource(R.string.ft_grp_scan_hint),
            onClose = { scanning = false },
            onDecoded = { text -> if (onScanned(text)) ScanVerdict.Accept else ScanVerdict.Reject(notInvite) },
            modifier = modifier,
        )
        return
    }
    GroupScaffold(stringResource(R.string.ft_grp_join_title), onBack, modifier) { pad ->
        Column(
            Modifier.padding(pad).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (join) {
                JoinUiState.Idle -> JoinForm(state, onDisplayName, onColour, onCode, onJoinWithCode, onScan = { scanning = true })
                JoinUiState.Connecting -> Searching(state, onCancel = onRetry, onSearchAgain = onSearchAgain)
                is JoinUiState.WaitingForApproval -> {
                    InfoCard(container = MaterialTheme.colorScheme.primaryContainer) {
                        val onC = MaterialTheme.colorScheme.onPrimaryContainer
                        Text(
                            stringResource(R.string.ft_grp_join_wait_title),
                            style = MaterialTheme.typography.titleMedium, color = onC,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        Text(stringResource(R.string.ft_grp_join_wait_body), style = MaterialTheme.typography.bodyMedium, color = onC)
                        Text(
                            join.confirmationCode,
                            fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 48.sp, letterSpacing = 6.sp,
                            textAlign = TextAlign.Center, color = onC,
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = join.confirmationCode.toCharArray().joinToString(" ") },
                        )
                    }
                    FtSecondaryButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_grp_cancel)) }
                }
                is JoinUiState.Joined -> {
                    InfoCard(container = MaterialTheme.colorScheme.primaryContainer) {
                        Text(
                            stringResource(R.string.ft_grp_join_done, join.groupName),
                            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        Text(stringResource(R.string.ft_grp_join_done_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    FtPrimaryButton(onClick = { onOpenGroup(join.groupId) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_grp_open_group)) }
                }
                is JoinUiState.Failed -> {
                    InfoCard(container = MaterialTheme.colorScheme.errorContainer) {
                        Text(
                            stringResource(joinFailureText(join.reason)),
                            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    // A removed phone cannot get in by trying again (removal is final for this install): only a way out.
                    if (join.reason == JoinFailure.REMOVED || join.reason == JoinFailure.ALREADY_MEMBER || join.reason == JoinFailure.PAST_GROUP) FtTonalButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_grp_done)) }
                    else FtTonalButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_grp_try_again)) }
                }
            }
        }
    }
}

internal fun joinFailureText(r: JoinFailure): Int = when (r) {
    JoinFailure.NOT_AN_INVITE -> R.string.ft_grp_join_err_not_invite
    JoinFailure.EXPIRED -> R.string.ft_grp_join_err_expired
    JoinFailure.NOT_FOUND -> R.string.ft_grp_join_err_not_found
    JoinFailure.DECLINED -> R.string.ft_grp_join_err_declined
    JoinFailure.WRONG_CODE -> R.string.ft_grp_join_err_wrong_code
    JoinFailure.CODE_VOIDED -> R.string.ft_grp_join_err_voided
    JoinFailure.REMOVED -> R.string.ft_grp_join_err_removed
    JoinFailure.ALREADY_MEMBER -> R.string.ft_grp_join_err_already_member
    JoinFailure.PAST_GROUP -> R.string.ft_grp_join_err_past_group
    JoinFailure.GROUP_FULL -> R.string.ft_grp_join_err_full
    JoinFailure.TRANSPORT_UNAVAILABLE -> R.string.ft_grp_join_err_transport
    JoinFailure.VERSION -> R.string.ft_grp_join_err_version
    JoinFailure.UNKNOWN -> R.string.ft_grp_join_err_unknown
}

/**
 * "Looking for your friend's phone…" with Cancel. After a while without the inviter (JoinViewModel.slowAfterMs) it says what to
 * check while the search goes on: for a typed code that the code is probably mistyped (a typo is never heard by the inviter, so it
 * never counts as a wrong try), for a scanned invitation that the friend's phone is not near; with "Try again" and "Edit code".
 */
@Composable
private fun Searching(s: JoinScreenState, onCancel: () -> Unit, onSearchAgain: () -> Unit) {
    Progress(R.string.ft_grp_join_connecting)
    if (s.slow) {
        InfoCard(container = MaterialTheme.colorScheme.secondaryContainer) {
            val onC = MaterialTheme.colorScheme.onSecondaryContainer
            Text(
                stringResource(if (s.viaCode) R.string.ft_grp_join_slow_code else R.string.ft_grp_join_slow_qr),
                style = MaterialTheme.typography.titleMedium, color = onC,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (s.viaCode) Text(stringResource(R.string.ft_grp_join_slow_code_note), style = MaterialTheme.typography.bodyMedium, color = onC)
        }
        FtTonalButton(onClick = onSearchAgain, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_grp_try_again)) }
        FtSecondaryButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (s.viaCode) R.string.ft_grp_join_edit_code else R.string.ft_grp_cancel))
        }
    } else {
        FtSecondaryButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_grp_cancel)) }
    }
}

@Composable
private fun Progress(text: Int) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LoadingIndicator(Modifier.size(56.dp))
        Text(stringResource(text), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun JoinForm(
    s: JoinScreenState, onName: (String) -> Unit, onColour: (Int) -> Unit, onCode: (String) -> Unit,
    onJoinWithCode: () -> Unit, onScan: () -> Unit,
) {
    IdentityFields(s.displayName, s.colourArgb, onName, onColour)
    ConsentCard()
    FtPrimaryButton(onClick = onScan, enabled = s.nameOk, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.ft_grp_scan_action), modifier = Modifier.padding(start = 8.dp))
    }
    Text(stringResource(R.string.ft_grp_or_type_code), style = MaterialTheme.typography.titleSmall)
    FtTextField(
        value = s.code, onValueChange = onCode, singleLine = true,
        label = { Text(stringResource(R.string.ft_grp_code_label)) },
        placeholder = { Text("ABCD-2345") },
        supportingText = { Text(stringResource(R.string.ft_grp_code_hint)) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth(),
    )
    FtTonalButton(onClick = onJoinWithCode, enabled = s.nameOk && s.codeOk, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.ft_grp_join_with_code))
    }
}
