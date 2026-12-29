package app.fieldtick.settings.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.ReportProblem
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsActions
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.settings.SettingsUiState
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.designsystem.FtRowIcon
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.SwitchRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group

/**
 * Privacy: every switch that lets the app contact another server or keep debugging files, in one place, each with a
 * one-line explanation, and the privacy policy. The switches are not new settings (see
 * [app.fieldtick.settings.PrivacyUiState]): each is stored where it always was and also appears in its own screen.
 */
@Composable
fun PrivacySettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    val p = state.privacy
    var showPolicy by rememberSaveable { mutableStateOf(false) }
    SettingsScaffold(
        title = stringResource(R.string.privacy_title), onBack = actions::onBack, modifier = modifier,
        actions = { RestoreDefaultsMenu(SettingsDestination.PRIVACY, actions) },
    ) {
        block("promise", topPadding = false) {
            NoticeCard(
                kind = NoticeKind.INFO,
                title = stringResource(R.string.privacy_promise_title),
                body = stringResource(R.string.privacy_promise_body),
                icon = Icons.Rounded.PrivacyTip,
            )
        }
        group("online", header = { stringResource(R.string.privacy_online_header) }, footer = { stringResource(R.string.privacy_online_footer) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.privacy_online_search), p.onlinePlaceSearch,
                    { v -> actions.onPrivacyChange(p.copy(onlinePlaceSearch = v)) },
                    summary = stringResource(R.string.privacy_online_search_summary),
                    leading = { FtRowIcon(Icons.Rounded.Search) },
                )
            }
            row {
                ContentRow(
                    it,
                    supporting = { Text(stringResource(R.string.privacy_layers_summary), color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    leading = { FtRowIcon(Icons.Rounded.Layers) },
                ) { Text(stringResource(R.string.privacy_layers)) }
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.privacy_group_lan), p.groupLan,
                    { v -> actions.onPrivacyChange(p.copy(groupLan = v)) },
                    summary = stringResource(R.string.privacy_group_lan_summary),
                    leading = { FtRowIcon(Icons.Rounded.Wifi) },
                )
            }
        }
        group("device", header = { stringResource(R.string.privacy_device_header) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.privacy_capture), p.rawCapture,
                    { v -> actions.onPrivacyChange(p.copy(rawCapture = v)) },
                    summary = stringResource(R.string.privacy_capture_summary),
                    leading = { FtRowIcon(Icons.Rounded.DataObject) },
                )
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.privacy_crash_prompt), p.crashPrompt,
                    { v -> actions.onPrivacyChange(p.copy(crashPrompt = v)) },
                    summary = stringResource(R.string.privacy_crash_prompt_summary),
                    leading = { FtRowIcon(Icons.Rounded.ReportProblem) },
                )
            }
        }
        group("more", header = { stringResource(R.string.privacy_more_header) }) {
            row {
                NavRow(
                    it, stringResource(R.string.sharing_title),
                    onClick = { actions.onNavigate(SettingsDestination.SHARING) },
                    summary = stringResource(R.string.privacy_sharing_summary),
                    leading = { FtRowIcon(Icons.Rounded.Shield) },
                )
            }
            row {
                NavRow(
                    it, stringResource(R.string.integrations_title),
                    onClick = { actions.onNavigate(SettingsDestination.INTEGRATIONS) },
                    summary = stringResource(R.string.privacy_integrations_summary),
                    leading = { FtRowIcon(Icons.Rounded.Hub) },
                )
            }
            row {
                NavRow(
                    it, stringResource(R.string.backup_title),
                    onClick = { actions.onNavigate(SettingsDestination.BACKUP) },
                    summary = stringResource(R.string.privacy_backup_summary),
                    leading = { FtRowIcon(Icons.Rounded.Backup) },
                )
            }
            row {
                NavRow(
                    it, stringResource(R.string.about_privacy_title),
                    onClick = { showPolicy = true },
                    summary = stringResource(R.string.about_privacy_summary),
                    leading = { FtRowIcon(Icons.Rounded.PrivacyTip) },
                )
            }
        }
    }
    if (showPolicy) PrivacyPolicyDialog(onOpenUrl = actions::onOpenUrl, onDismiss = { showPolicy = false })
}
