@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material.icons.outlined.NetworkPing
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material.icons.outlined.WatchOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.model.WatchConfig
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsActions
import app.fieldtick.settings.SettingsUiState
import app.fieldtick.settings.WatchLinkStatus
import app.fieldtick.settings.WatchLinkUiState
import app.fieldtick.settings.components.ChoiceRow
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.ShapeIcon
import app.fieldtick.settings.components.SwitchRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group

/** Live relay rates offered for the watch, Hz. */
internal val RelayRates = listOf(1, 2, 4)

/** Package names used by the GrapheneOS troubleshooting buttons. */
const val PLAY_SERVICES_PACKAGE = "com.google.android.gms"
const val GALAXY_WEARABLE_PACKAGE = "com.samsung.android.app.watchmanager"

@Composable
fun WatchSettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    val settings = state.settings
    val w = settings.watch
    val set: (WatchConfig) -> Unit = { actions.onSettingsChange(settings.copy(watch = it)) }

    SettingsScaffold(title = stringResource(R.string.watch_title), onBack = actions::onBack, modifier = modifier) {
        block("status", topPadding = false) { WatchStatusCard(state.watch, actions) }

        group("onwatch", header = { stringResource(R.string.watch_on_watch_header) }, footer = { stringResource(R.string.watch_alarms_always) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.watch_haptic_geiger), w.hapticGeiger, { v -> set(w.copy(hapticGeiger = v)) },
                    summary = stringResource(R.string.watch_haptic_geiger_summary), leading = { RowIcon(Icons.Outlined.Vibration) },
                )
            }
            row {
                ChoiceRow(
                    it, stringResource(R.string.watch_relay),
                    options = RelayRates,
                    selected = RelayRates.minBy { r -> kotlin.math.abs(r - w.relayHz) },
                    onSelect = { v -> set(w.copy(relayHz = v)) },
                    label = { v -> stringResource(R.string.unit_hz, v) },
                    summary = stringResource(R.string.watch_relay_summary),
                    leading = { RowIcon(Icons.Outlined.Speed) },
                )
            }
        }

        block("troubleshoot") {
            NoticeCard(
                kind = NoticeKind.INFO,
                title = stringResource(R.string.watch_trouble_title),
                body = stringResource(R.string.watch_trouble_body),
                icon = Icons.Outlined.WatchOff,
                actions = {
                    TextButton(onClick = { actions.onOpenAppPermissions(PLAY_SERVICES_PACKAGE) }) { Text(stringResource(R.string.watch_trouble_play)) }
                    TextButton(onClick = { actions.onOpenAppPermissions(GALAXY_WEARABLE_PACKAGE) }) { Text(stringResource(R.string.watch_trouble_wearable)) }
                },
            )
        }
    }
}

@Composable
private fun WatchStatusCard(link: WatchLinkUiState, actions: SettingsActions) {
    val cs = MaterialTheme.colorScheme
    val good = link.status == WatchLinkStatus.CONNECTED
    val container = if (good) cs.primaryContainer else cs.surfaceContainerHighest
    val content = if (good) cs.onPrimaryContainer else cs.onSurface
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (link.status == WatchLinkStatus.PINGING) {
                    LoadingIndicator(modifier = Modifier.size(48.dp))
                } else {
                    ShapeIcon(
                        icon = if (good) Icons.Outlined.Watch else Icons.Outlined.WatchOff,
                        shape = (if (good) MaterialShapes.Cookie9Sided else MaterialShapes.Pentagon).toShape(),
                        container = if (good) cs.primary else cs.outline,
                        content = if (good) cs.onPrimary else cs.surface,
                    )
                }
                Spacer(Modifier.size(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(watchStatusTitle(link.status), style = MaterialTheme.typography.titleLarge)
                    val name = link.watchName
                    if (name != null) Text(name, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Spacer(Modifier.size(12.dp))
            Text(watchStatusDetail(link), style = MaterialTheme.typography.bodyMedium)
            if (link.lastError != null) {
                Spacer(Modifier.size(4.dp))
                Text(link.lastError, style = MaterialTheme.typography.bodySmall, color = cs.error)
            }
            Spacer(Modifier.size(16.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = actions::onPingWatch,
                    enabled = link.status != WatchLinkStatus.PINGING && link.status != WatchLinkStatus.UNAVAILABLE,
                ) {
                    Icon(Icons.Outlined.NetworkPing, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.watch_ping))
                }
                if (link.status == WatchLinkStatus.APP_NOT_INSTALLED) {
                    OutlinedButton(onClick = actions::onInstallWatchApp) {
                        Icon(Icons.Outlined.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.watch_install))
                    }
                }
            }
        }
    }
}

@Composable
internal fun watchStatusTitle(status: WatchLinkStatus): String = stringResource(
    when (status) {
        WatchLinkStatus.UNAVAILABLE -> R.string.watch_status_unavailable
        WatchLinkStatus.NO_WATCH -> R.string.watch_status_no_watch
        WatchLinkStatus.APP_NOT_INSTALLED -> R.string.watch_status_no_app
        WatchLinkStatus.UNREACHABLE -> R.string.watch_status_unreachable
        WatchLinkStatus.CONNECTED -> R.string.watch_status_connected
        WatchLinkStatus.PINGING -> R.string.watch_status_pinging
    },
)

@Composable
private fun watchStatusDetail(link: WatchLinkUiState): String = when (link.status) {
    WatchLinkStatus.CONNECTED -> {
        val parts = buildList {
            link.lastPingRttMs?.let { add(stringResource(R.string.watch_ping_rtt, it)) }
            link.lastSeenWallMs?.let { add(stringResource(R.string.watch_last_seen, relativeTime(it))) }
        }
        if (parts.isEmpty()) stringResource(R.string.watch_status_connected_detail) else parts.joinToString(" · ")
    }
    WatchLinkStatus.UNAVAILABLE -> stringResource(R.string.watch_status_unavailable_detail)
    WatchLinkStatus.NO_WATCH -> stringResource(R.string.watch_status_no_watch_detail)
    WatchLinkStatus.APP_NOT_INSTALLED -> stringResource(R.string.watch_status_no_app_detail)
    WatchLinkStatus.UNREACHABLE -> stringResource(R.string.watch_status_unreachable_detail)
    WatchLinkStatus.PINGING -> stringResource(R.string.watch_status_pinging_detail)
}
