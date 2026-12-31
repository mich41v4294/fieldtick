@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.FtLoadingIndicator
import app.fieldtick.groupui.R
import app.fieldtick.groupui.model.GroupFormat
import app.fieldtick.groupui.model.HistoryChoice
import app.fieldtick.groupui.model.InviteFailure
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.qr.QrCodeImage

/**
 * Invite: the QR (recommended), the typed code, a 10-minute countdown and the waiting state. When someone connects,
 * the approval card shows the confirmation code that must also show on their phone.
 */
@Composable
fun InviteScreen(
    state: InviteUiState,
    groupName: String,
    onBack: () -> Unit,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier,
    /** Opens a new invitation after this one expired, was declined or failed. */
    onNewInvite: (() -> Unit)? = null,
    /** What the person approved here may read of the group's past (GROUP_MODE.md 16.5); null hides the choice. */
    history: HistoryChoice? = null,
    onHistory: (HistoryChoice) -> Unit = {},
    /**
     * Only an organizer may share outings from before (group-decisions, 16.5). Anybody else sees a short note instead of the choice:
     * new members see outings from now on (running ones included).
     */
    canShareHistory: Boolean = true,
) {
    GroupScaffold(stringResource(R.string.ft_grp_invite_title), onBack, modifier) { pad ->
        Column(Modifier.padding(pad)) {
            Column(
                Modifier.weight(1f).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // The (user-chosen, maybe long) group name sits under the short title: two lines, never cut off in the app bar.
                Text(
                    groupName, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
                when (state) {
                    InviteUiState.Starting -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        FtLoadingIndicator(size = 32.dp)
                        Text(
                            stringResource(R.string.ft_grp_invite_starting), style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    is InviteUiState.Waiting -> {
                        state.joinNotCompleted?.let { name ->
                            app.fieldtick.designsystem.FtBanner(
                                message = if (name.isBlank()) stringResource(R.string.ft_grp_invite_not_completed_unnamed)
                                else stringResource(R.string.ft_grp_invite_not_completed, name),
                                tone = app.fieldtick.designsystem.FtTone.Warn,
                            )
                        }
                        InviteWaiting(state)
                        // chosen ahead for whoever joins with this invitation; the approval card shows it again
                        history?.let { h -> if (canShareHistory) HistoryCard(stringResource(R.string.ft_grp_history_title_any), h, onHistory) else HistoryFromNowCard() }
                    }
                    is InviteUiState.Request -> {
                        InviteRequest(state, groupName, history?.let { h ->
                            { if (canShareHistory) HistoryCard(stringResource(R.string.ft_grp_history_title, state.joinerName), h, onHistory) else HistoryFromNowCard() }
                        })
                    }
                    is InviteUiState.Approved -> {
                        InfoCard(container = MaterialTheme.colorScheme.primaryContainer) {
                            Text(
                                // The name comes from the request; should it ever be missing, the sentence still reads well.
                                if (state.joinerName.isBlank()) stringResource(R.string.ft_grp_invite_approved_unnamed)
                                else stringResource(R.string.ft_grp_invite_approved, state.joinerName),
                                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                        FtPrimaryButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_grp_done)) }
                    }
                    InviteUiState.Declined -> InviteMessage(R.string.ft_grp_invite_declined, onBack, onNewInvite)
                    InviteUiState.Expired -> InviteMessage(R.string.ft_grp_invite_expired, onBack, onNewInvite)
                    is InviteUiState.Failed -> InviteMessage(
                        when (state.reason) {
                            InviteFailure.GROUP_FULL -> R.string.ft_grp_invite_full_msg
                            InviteFailure.TRANSPORT_UNAVAILABLE -> R.string.ft_grp_invite_transport_msg
                            InviteFailure.UNKNOWN -> R.string.ft_grp_invite_failed
                        },
                        onBack,
                        // a full group cannot take anyone: no new invitation
                        onNewInvite.takeIf { state.reason != InviteFailure.GROUP_FULL },
                    )
                }
            }
            // G-6: Add and Decline stay together at the bottom; the history choice above can push the content past the fold
            if (state is InviteUiState.Request) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FtSecondaryButton(onClick = onDecline, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.ft_grp_request_decline)) }
                    FtPrimaryButton(onClick = onApprove, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.ft_grp_request_add, state.joinerName), maxLines = 2) }
                }
            }
        }
    }
}

@Composable
private fun InviteMessage(res: Int, onBack: () -> Unit, onNewInvite: (() -> Unit)? = null) {
    InfoCard { Text(stringResource(res), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    if (onNewInvite != null) FtPrimaryButton(onClick = onNewInvite, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_grp_invite_new)) }
    FtTonalButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_grp_back_to_group)) }
}

@Composable
private fun InviteWaiting(s: InviteUiState.Waiting) {
    val now = nowMs()
    val left = ((s.expiresAtMs - now) / 1000).coerceAtLeast(0)
    val countdown = "%d:%02d".format(left / 60, left % 60)
    Text(stringResource(R.string.ft_grp_invite_scan_hint), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    // White card under the QR code on purpose: a scanner needs the highest-contrast background the theme has.
    Surface(shape = RoundedCornerShape(32.dp), color = Color.White, tonalElevation = 0.dp, shadowElevation = 2.dp) {
        QrCodeImage(
            content = s.qrPayload,
            modifier = Modifier.padding(20.dp).size(260.dp),
            description = stringResource(R.string.ft_grp_invite_qr_cd),
        )
    }
    Text(
        stringResource(R.string.ft_grp_invite_expires, countdown),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    InfoCard {
        Text(stringResource(R.string.ft_grp_invite_code_title), style = MaterialTheme.typography.titleSmall)
        if (s.typedCodeVoided) {
            // Three wrong tries voided the typed code only: the QR code above keeps working, so the invite stays open.
            Text(
                stringResource(R.string.ft_grp_invite_voided), style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        } else {
            val shown = GroupFormat.typedCodeForDisplay(s.typedCode)
            Text(
                shown,
                fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 32.sp, letterSpacing = 2.sp,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
                    .semantics { contentDescription = s.typedCode.toCharArray().joinToString(" ") },
            )
            Text(stringResource(R.string.ft_grp_invite_code_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        FtLoadingIndicator(size = 32.dp)
        Text(stringResource(R.string.ft_grp_invite_waiting), style = MaterialTheme.typography.bodyMedium)
    }
    if (!s.nearbyAvailable) Text(stringResource(R.string.ft_grp_invite_lan_only), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

@Composable
private fun HistoryCard(title: String, h: HistoryChoice, onHistory: (HistoryChoice) -> Unit) {
    InfoCard { HistoryChoiceSelector(title, h, onHistory) }
}

/** For a member who is no organizer: what the new member will see, and why there is no choice. */
@Composable
private fun HistoryFromNowCard() {
    InfoCard {
        Text(stringResource(R.string.ft_grp_history_member_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.ft_grp_history_member_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun InviteRequest(s: InviteUiState.Request, groupName: String, history: (@Composable () -> Unit)? = null) {
    InfoCard(container = MaterialTheme.colorScheme.primaryContainer) {
        val onC = MaterialTheme.colorScheme.onPrimaryContainer
        Text(
            stringResource(R.string.ft_grp_request_title, s.joinerName, groupName),
            style = MaterialTheme.typography.titleMedium, color = onC,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        )
        Text(stringResource(R.string.ft_grp_request_compare, s.joinerName), style = MaterialTheme.typography.bodyMedium, color = onC)
        Text(
            s.confirmationCode,
            fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 48.sp, letterSpacing = 6.sp,
            textAlign = TextAlign.Center, color = onC,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = s.confirmationCode.toCharArray().joinToString(" ") },
        )
        Text(stringResource(R.string.ft_grp_request_warning), style = MaterialTheme.typography.bodySmall, color = onC)
    }
    if (s.sameNameRemoved) app.fieldtick.designsystem.FtBanner(
        message = stringResource(R.string.ft_grp_request_removed_name, s.joinerName), tone = app.fieldtick.designsystem.FtTone.Warn,
    )
    history?.invoke()
    // Add / Decline are pinned under the scrolling content (InviteScreen)
}
