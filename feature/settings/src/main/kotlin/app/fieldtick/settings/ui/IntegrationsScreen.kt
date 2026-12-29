@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BroadcastOnPersonal
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.fieldtick.settings.BroadcastModeUi
import app.fieldtick.settings.BroadcastSettingsUi
import app.fieldtick.settings.IntegrationsActions
import app.fieldtick.settings.IntegrationsUiState
import app.fieldtick.settings.MqttProtoUi
import app.fieldtick.settings.MqttSettingsUi
import app.fieldtick.settings.MqttStatusUi
import app.fieldtick.settings.MqttTlsModeUi
import app.fieldtick.settings.R
import app.fieldtick.settings.ReceiverAppOption
import app.fieldtick.settings.TestResultUi
import app.fieldtick.settings.components.ChoiceDialog
import app.fieldtick.settings.components.ChoiceRow
import app.fieldtick.settings.components.ConfirmDialog
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.settings.components.NumberInputDialog
import app.fieldtick.settings.components.ProvideGloveMode
import app.fieldtick.designsystem.FtRowIcon
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.SwitchRow
import app.fieldtick.settings.components.TextInputDialog
import app.fieldtick.settings.components.ValueRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

private val RateChoicesMs = listOf(1_000L, 2_000L, 5_000L, 10_000L, 30_000L)
private val CoarsenChoicesM = listOf(0, 100, 500, 1_000, 5_000)

/**
 * Settings › Integrations: Local Broadcast API + MQTT / Home Assistant Auto-Discovery.
 *
 * Follows glove mode, clear privacy warnings, explicit opt-in for finds / location / serial,
 * and live observability + test actions.
 */
@Composable
fun IntegrationsScreen(
    state: IntegrationsUiState,
    actions: IntegrationsActions,
    modifier: Modifier = Modifier,
) {
    val bc = state.broadcast
    val mq = state.mqtt
    val st = state.status

    var showPackagePicker by rememberSaveable { mutableStateOf(false) }
    var editHost by rememberSaveable { mutableStateOf(false) }
    var editPort by rememberSaveable { mutableStateOf(false) }
    var editUsername by rememberSaveable { mutableStateOf(false) }
    var editPassword by rememberSaveable { mutableStateOf(false) }
    var editCaPem by rememberSaveable { mutableStateOf(false) }
    var editPin by rememberSaveable { mutableStateOf(false) }
    var editClientId by rememberSaveable { mutableStateOf(false) }
    var editBaseTopic by rememberSaveable { mutableStateOf(false) }
    var editHaPrefix by rememberSaveable { mutableStateOf(false) }
    var editHaExpire by rememberSaveable { mutableStateOf(false) }
    var editTlsMode by rememberSaveable { mutableStateOf(false) }
    var confirmForget by rememberSaveable { mutableStateOf(false) }

    ProvideGloveMode(state.gloveMode) {
        SettingsScaffold(
            title = stringResource(R.string.integrations_title),
            onBack = actions::onBack,
            modifier = modifier,
        ) {
            block("privacy_banner", topPadding = false) {
                NoticeCard(
                    kind = NoticeKind.INFO,
                    title = stringResource(R.string.integrations_privacy_title),
                    body = stringResource(R.string.integrations_privacy_body),
                    icon = Icons.Rounded.PrivacyTip,
                )
            }

            if (state.localNetworkPermissionRequired && !state.localNetworkPermissionGranted) {
                block("local_net_perm") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        NoticeCard(
                            kind = NoticeKind.WARNING,
                            title = stringResource(R.string.integrations_local_net_title),
                            body = stringResource(R.string.integrations_local_net_body),
                            icon = Icons.Rounded.WifiFind,
                        )
                        Button(onClick = actions::onRequestLocalNetworkPermission) {
                            Text(stringResource(R.string.integrations_local_net_grant))
                        }
                    }
                }
            }

            group("status", header = { stringResource(R.string.integrations_status_header) }) {
                row {
                    ContentRow(
                        it,
                        leading = { FtRowIcon(Icons.Rounded.BroadcastOnPersonal) },
                        supporting = {
                            Column {
                                Text(
                                    if (st.broadcastEnabled) {
                                        stringResource(R.string.integrations_status_broadcast_detail, st.broadcastSentCount, st.broadcastRateLimitedCount)
                                    } else {
                                        stringResource(R.string.integrations_state_disabled)
                                    },
                                )
                                st.broadcastLastError?.let { err ->
                                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.integrations_status_broadcast)) }
                }
                row {
                    ContentRow(
                        it,
                        leading = { FtRowIcon(Icons.Rounded.CloudSync) },
                        supporting = {
                            Column {
                                Text(
                                    buildString {
                                        append(mqttStatusLabel(st.mqttState, st.mqttReconnectAttempt))
                                        if (st.mqttBrokerUri.isNotBlank()) append(" · ").append(st.mqttBrokerUri)
                                    },
                                )
                                if (st.mqttState != MqttStatusUi.DISABLED) {
                                    Text(
                                        stringResource(R.string.integrations_status_mqtt_detail, st.mqttPublishedCount, st.mqttQueuedCount, st.mqttDroppedCount),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (st.mqttDiscoveryPublished) {
                                    Text(
                                        stringResource(R.string.integrations_status_ha_active),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                st.mqttLastError?.let { err ->
                                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.integrations_status_mqtt)) }
                }
            }

            // ---- Local Broadcast API -----------------------------------------------------------
            group(
                "broadcast",
                header = { stringResource(R.string.integrations_bc_header) },
                footer = { stringResource(R.string.integrations_bc_footer) },
            ) {
                row {
                    SwitchRow(
                        it,
                        stringResource(R.string.integrations_bc_enable),
                        bc.enabled,
                        { v -> actions.onBroadcastChange(bc.copy(enabled = v)) },
                        summary = stringResource(R.string.integrations_bc_enable_summary),
                        leading = { FtRowIcon(Icons.Rounded.BroadcastOnPersonal) },
                    )
                }
                row {
                    ChoiceRow(
                        it,
                        stringResource(R.string.integrations_bc_mode),
                        options = BroadcastModeUi.entries,
                        selected = bc.mode,
                        onSelect = { m -> actions.onBroadcastChange(bc.copy(mode = m)) },
                        label = { m -> broadcastModeLabel(m) },
                        summary = stringResource(R.string.integrations_bc_mode_summary),
                    )
                }
                if (bc.mode == BroadcastModeUi.OPEN) {
                    row {
                        ContentRow(it) {
                            NoticeCard(
                                kind = NoticeKind.WARNING,
                                title = stringResource(R.string.integrations_bc_mode_open),
                                body = stringResource(R.string.integrations_bc_open_warning),
                            )
                        }
                    }
                }
                if (bc.mode == BroadcastModeUi.ALLOW_LIST) {
                    row {
                        val value = if (bc.allowedPackages.isEmpty()) {
                            stringResource(R.string.integrations_bc_packages_none)
                        } else {
                            stringResource(R.string.integrations_bc_packages_count, bc.allowedPackages.size)
                        }
                        ValueRow(
                            it,
                            stringResource(R.string.integrations_bc_packages),
                            value = value,
                            onClick = {
                                actions.onRefreshApps()
                                showPackagePicker = true
                            },
                            leading = { FtRowIcon(Icons.Rounded.Apps) },
                        )
                    }
                }
                row {
                    ChoiceRow(
                        it,
                        stringResource(R.string.integrations_bc_rate),
                        options = RateChoicesMs,
                        selected = RateChoicesMs.minBy { c -> kotlin.math.abs(c - bc.minIntervalMs) },
                        onSelect = { ms -> actions.onBroadcastChange(bc.copy(minIntervalMs = ms)) },
                        label = { ms -> rateLabel(ms) },
                        summary = stringResource(R.string.integrations_bc_rate_summary),
                        leading = { FtRowIcon(Icons.Rounded.Speed) },
                    )
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.integrations_ev_readings), bc.emitReadings,
                        { v -> actions.onBroadcastChange(bc.copy(emitReadings = v)) },
                    )
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.integrations_ev_alarms), bc.emitAlarms,
                        { v -> actions.onBroadcastChange(bc.copy(emitAlarms = v)) },
                        leading = { FtRowIcon(Icons.Rounded.NotificationsActive) },
                    )
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.integrations_ev_sessions), bc.emitSessions,
                        { v -> actions.onBroadcastChange(bc.copy(emitSessions = v)) },
                    )
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.integrations_ev_finds), bc.emitFinds,
                        { v -> actions.onBroadcastChange(bc.copy(emitFinds = v)) },
                        summary = stringResource(R.string.integrations_ev_finds_summary),
                    )
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.integrations_priv_serial), bc.includeSerial,
                        { v -> actions.onBroadcastChange(bc.copy(includeSerial = v)) },
                        summary = stringResource(R.string.integrations_priv_serial_summary),
                        leading = { FtRowIcon(Icons.Rounded.Tag) },
                    )
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.integrations_priv_location), bc.includeLocation,
                        { v -> actions.onBroadcastChange(bc.copy(includeLocation = v)) },
                        summary = stringResource(R.string.integrations_priv_location_summary),
                        leading = { FtRowIcon(Icons.Rounded.LocationOn) },
                    )
                }
                if (bc.includeLocation) {
                    row {
                        ChoiceRow(
                            it,
                            stringResource(R.string.integrations_priv_coarsen),
                            options = CoarsenChoicesM,
                            selected = CoarsenChoicesM.minBy { c -> kotlin.math.abs(c - bc.coarsenMeters) },
                            onSelect = { m -> actions.onBroadcastChange(bc.copy(coarsenMeters = m)) },
                            label = { m -> coarsenLabel(m) },
                        )
                    }
                }
                row {
                    TestActionRow(
                        shapes = it,
                        label = stringResource(if (state.testingBroadcast) R.string.integrations_bc_test_running else R.string.integrations_bc_test),
                        busy = state.testingBroadcast,
                        result = state.broadcastTestResult,
                        onClick = actions::onTestBroadcast,
                    )
                }
            }

            // ---- MQTT & Home Assistant ---------------------------------------------------------
            group("mqtt", header = { stringResource(R.string.integrations_mqtt_header) }) {
                row {
                    SwitchRow(
                        it,
                        stringResource(R.string.integrations_mqtt_enable),
                        mq.enabled,
                        { v -> actions.onMqttChange(mq.copy(enabled = v)) },
                        summary = stringResource(R.string.integrations_mqtt_enable_summary),
                        leading = { FtRowIcon(Icons.Rounded.Router) },
                    )
                }
                row {
                    ValueRow(
                        it, stringResource(R.string.integrations_mqtt_host),
                        value = mq.host.ifBlank { stringResource(R.string.integrations_mqtt_host_none) },
                        onClick = { editHost = true },
                    )
                }
                row {
                    ValueRow(
                        it, stringResource(R.string.integrations_mqtt_port),
                        value = mq.port.toString(),
                        onClick = { editPort = true },
                    )
                }
                row {
                    ChoiceRow(
                        it, stringResource(R.string.integrations_mqtt_protocol),
                        options = MqttProtoUi.entries,
                        selected = mq.protocol,
                        onSelect = { p -> actions.onMqttChange(mq.copy(protocol = p)) },
                        label = { p -> if (p == MqttProtoUi.V5) "MQTT 5.0" else "MQTT 3.1.1" },
                    )
                }
                row {
                    ValueRow(
                        it,
                        stringResource(R.string.integrations_mqtt_tls),
                        value = tlsModeLabel(mq.tlsMode),
                        onClick = { editTlsMode = true },
                        leading = { FtRowIcon(Icons.Rounded.Security) },
                    )
                }
                if (mq.tlsMode == MqttTlsModeUi.NONE) {
                    row {
                        ContentRow(it) {
                            NoticeCard(
                                kind = NoticeKind.WARNING,
                                title = stringResource(R.string.integrations_mqtt_tls_none),
                                body = stringResource(R.string.integrations_mqtt_tls_warning),
                            )
                        }
                    }
                }
                if (mq.tlsMode == MqttTlsModeUi.CUSTOM_CA) {
                    row {
                        ValueRow(
                            it, stringResource(R.string.integrations_mqtt_ca_pem),
                            value = stringResource(if (mq.customCaSet) R.string.integrations_mqtt_ca_set else R.string.integrations_mqtt_ca_none),
                            onClick = { editCaPem = true },
                            leading = { FtRowIcon(Icons.Rounded.Lock) },
                        )
                    }
                }
                if (mq.tlsMode == MqttTlsModeUi.PINNED_SHA256) {
                    row {
                        ValueRow(
                            it, stringResource(R.string.integrations_mqtt_pin),
                            value = mq.pinnedSha256.ifBlank { stringResource(R.string.integrations_mqtt_pin_none) },
                            onClick = { editPin = true },
                            leading = { FtRowIcon(Icons.Rounded.Fingerprint) },
                        )
                    }
                }
                row {
                    ValueRow(
                        it, stringResource(R.string.integrations_mqtt_username),
                        value = stringResource(if (mq.usernameSet) R.string.integrations_mqtt_secret_set else R.string.integrations_mqtt_secret_none),
                        onClick = { editUsername = true },
                        leading = { FtRowIcon(Icons.Rounded.Key) },
                    )
                }
                row {
                    ValueRow(
                        it, stringResource(R.string.integrations_mqtt_password),
                        value = stringResource(if (mq.passwordSet) R.string.integrations_mqtt_secret_set else R.string.integrations_mqtt_secret_none),
                        onClick = { editPassword = true },
                        leading = { FtRowIcon(Icons.Rounded.Lock) },
                    )
                }
                row {
                    ValueRow(
                        it, stringResource(R.string.integrations_mqtt_client_id),
                        value = mq.clientId.ifBlank { "fieldtick" },
                        onClick = { editClientId = true },
                    )
                }
                row {
                    ValueRow(
                        it, stringResource(R.string.integrations_mqtt_base_topic),
                        value = mq.baseTopic.ifBlank { "fieldtick/<id>" },
                        onClick = { editBaseTopic = true },
                    )
                }
                row {
                    ChoiceRow(
                        it, stringResource(R.string.integrations_mqtt_qos),
                        options = listOf(0, 1),
                        selected = mq.qos.coerceIn(0, 1),
                        onSelect = { q -> actions.onMqttChange(mq.copy(qos = q)) },
                        label = { q -> stringResource(if (q == 0) R.string.integrations_mqtt_qos_0 else R.string.integrations_mqtt_qos_1) },
                    )
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.integrations_mqtt_retain), mq.retainState,
                        { v -> actions.onMqttChange(mq.copy(retainState = v)) },
                        summary = stringResource(R.string.integrations_mqtt_retain_summary),
                    )
                }
                row {
                    ChoiceRow(
                        it, stringResource(R.string.integrations_bc_rate),
                        options = RateChoicesMs,
                        selected = RateChoicesMs.minBy { c -> kotlin.math.abs(c - mq.minIntervalMs) },
                        onSelect = { ms -> actions.onMqttChange(mq.copy(minIntervalMs = ms)) },
                        label = { ms -> rateLabel(ms) },
                        summary = stringResource(R.string.integrations_bc_rate_summary),
                        leading = { FtRowIcon(Icons.Rounded.Speed) },
                    )
                }
                row {
                    SwitchRow(it, stringResource(R.string.integrations_ev_readings), mq.publishReadings, { v -> actions.onMqttChange(mq.copy(publishReadings = v)) })
                }
                row {
                    SwitchRow(it, stringResource(R.string.integrations_ev_alarms), mq.publishAlarms, { v -> actions.onMqttChange(mq.copy(publishAlarms = v)) })
                }
                row {
                    SwitchRow(it, stringResource(R.string.integrations_ev_sessions), mq.publishSessions, { v -> actions.onMqttChange(mq.copy(publishSessions = v)) })
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.integrations_ev_finds), mq.publishFinds,
                        { v -> actions.onMqttChange(mq.copy(publishFinds = v)) },
                        summary = stringResource(R.string.integrations_ev_finds_summary),
                    )
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.integrations_priv_serial), mq.includeSerial,
                        { v -> actions.onMqttChange(mq.copy(includeSerial = v)) },
                        summary = stringResource(R.string.integrations_priv_serial_summary),
                        leading = { FtRowIcon(Icons.Rounded.Tag) },
                    )
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.integrations_priv_location), mq.includeLocation,
                        { v -> actions.onMqttChange(mq.copy(includeLocation = v)) },
                        summary = stringResource(R.string.integrations_priv_location_summary),
                        leading = { FtRowIcon(Icons.Rounded.LocationOn) },
                    )
                }
                if (mq.includeLocation) {
                    row {
                        ChoiceRow(
                            it,
                            stringResource(R.string.integrations_priv_coarsen),
                            options = CoarsenChoicesM,
                            selected = CoarsenChoicesM.minBy { c -> kotlin.math.abs(c - mq.coarsenMeters) },
                            onSelect = { m -> actions.onMqttChange(mq.copy(coarsenMeters = m)) },
                            label = { m -> coarsenLabel(m) },
                        )
                    }
                }
                row {
                    TestActionRow(
                        shapes = it,
                        label = stringResource(if (state.testingMqtt) R.string.integrations_mqtt_test_running else R.string.integrations_mqtt_test),
                        busy = state.testingMqtt,
                        result = state.mqttTestResult,
                        onClick = actions::onTestMqttConnection,
                    )
                }
            }

            // ---- Home Assistant Auto-Discovery -------------------------------------------------
            group("ha", header = { stringResource(R.string.integrations_ha_header) }) {
                row {
                    SwitchRow(
                        it, stringResource(R.string.integrations_ha_enable), mq.haDiscoveryEnabled,
                        { v -> actions.onMqttChange(mq.copy(haDiscoveryEnabled = v)) },
                        summary = stringResource(R.string.integrations_ha_enable_summary),
                    )
                }
                row {
                    ValueRow(
                        it, stringResource(R.string.integrations_ha_prefix),
                        value = mq.haDiscoveryPrefix,
                        onClick = { editHaPrefix = true },
                    )
                }
                row {
                    ValueRow(
                        it, stringResource(R.string.integrations_ha_expire),
                        value = stringResource(R.string.integrations_ha_expire_val, mq.haExpireAfterSeconds),
                        onClick = { editHaExpire = true },
                    )
                }
                row {
                    ContentRow(
                        it,
                        leading = { FtRowIcon(Icons.Rounded.DeleteForever, tint = MaterialTheme.colorScheme.error) },
                        supporting = { Text(stringResource(R.string.integrations_ha_forget_summary)) },
                        trailing = {
                            OutlinedButton(onClick = { confirmForget = true }, enabled = !state.forgettingMqtt) {
                                Text(stringResource(R.string.integrations_ha_forget_confirm))
                            }
                        },
                    ) { Text(stringResource(R.string.integrations_ha_forget)) }
                }
            }
        }
    }

    // ---- Dialogs -------------------------------------------------------------------------------
    if (showPackagePicker) {
        PackageAllowListDialog(
            selected = bc.allowedPackages,
            available = state.availableApps,
            onSave = { pkgs -> actions.onBroadcastChange(bc.copy(allowedPackages = pkgs)) },
            onDismiss = { showPackagePicker = false },
        )
    }
    if (editHost) {
        val hostError = stringResource(R.string.integrations_mqtt_host_invalid)
        TextInputDialog(
            validate = { v -> if (v.isEmpty() || isPlausibleBrokerHost(v)) null else hostError },
            title = stringResource(R.string.integrations_mqtt_host),
            initial = mq.host,
            placeholder = "homeassistant.local",
            onConfirm = { v -> actions.onMqttChange(mq.copy(host = v.trim())) },
            onDismiss = { editHost = false },
        )
    }
    if (editPort) {
        val portRangeError = stringResource(R.string.integrations_mqtt_port_range)
        NumberInputDialog(
            title = stringResource(R.string.integrations_mqtt_port),
            initial = mq.port.toString(),
            unit = null,
            parse = { it.trim().toDoubleOrNull() },
            validate = { v -> if (v % 1.0 != 0.0 || v < 1.0 || v > 65535.0) portRangeError else null },
            onConfirm = { v -> actions.onMqttChange(mq.copy(port = v.toInt())) },
            onDismiss = { editPort = false },
            decimal = false,
        )
    }
    if (editUsername) {
        SecretInputDialog(
            title = stringResource(R.string.integrations_mqtt_username),
            isPassword = false,
            onConfirm = actions::onMqttUsernameChange,
            onDismiss = { editUsername = false },
        )
    }
    if (editPassword) {
        SecretInputDialog(
            title = stringResource(R.string.integrations_mqtt_password),
            isPassword = true,
            onConfirm = actions::onMqttPasswordChange,
            onDismiss = { editPassword = false },
        )
    }
    if (editCaPem) {
        SecretInputDialog(
            title = stringResource(R.string.integrations_mqtt_ca_pem),
            isPassword = false,
            singleLine = false,
            onConfirm = actions::onMqttCustomCaChange,
            onDismiss = { editCaPem = false },
        )
    }
    if (editPin) {
        TextInputDialog(
            title = stringResource(R.string.integrations_mqtt_pin),
            initial = mq.pinnedSha256,
            placeholder = "AA:BB:CC:…",
            onConfirm = { v -> actions.onMqttChange(mq.copy(pinnedSha256 = v.trim())) },
            onDismiss = { editPin = false },
        )
    }
    if (editClientId) {
        TextInputDialog(
            title = stringResource(R.string.integrations_mqtt_client_id),
            initial = mq.clientId,
            placeholder = "fieldtick-phone",
            onConfirm = { v -> actions.onMqttChange(mq.copy(clientId = v.trim())) },
            onDismiss = { editClientId = false },
        )
    }
    if (editBaseTopic) {
        TextInputDialog(
            title = stringResource(R.string.integrations_mqtt_base_topic),
            initial = mq.baseTopic,
            placeholder = "fieldtick/phone",
            onConfirm = { v -> actions.onMqttChange(mq.copy(baseTopic = v.trim())) },
            onDismiss = { editBaseTopic = false },
        )
    }
    if (editHaPrefix) {
        TextInputDialog(
            title = stringResource(R.string.integrations_ha_prefix),
            initial = mq.haDiscoveryPrefix,
            placeholder = "homeassistant",
            onConfirm = { v -> actions.onMqttChange(mq.copy(haDiscoveryPrefix = v.trim().ifEmpty { "homeassistant" })) },
            onDismiss = { editHaPrefix = false },
        )
    }
    if (editHaExpire) {
        TextInputDialog(
            title = stringResource(R.string.integrations_ha_expire),
            initial = mq.haExpireAfterSeconds.toString(),
            placeholder = "120",
            onConfirm = { v -> v.trim().toIntOrNull()?.coerceAtLeast(10)?.let { actions.onMqttChange(mq.copy(haExpireAfterSeconds = it)) } },
            onDismiss = { editHaExpire = false },
        )
    }
    if (editTlsMode) {
        ChoiceDialog(
            title = stringResource(R.string.integrations_mqtt_tls),
            options = MqttTlsModeUi.entries,
            selected = mq.tlsMode,
            label = { m -> tlsModeLabel(m) },
            onSelect = { m -> actions.onMqttChange(mq.copy(tlsMode = m)) },
            onDismiss = { editTlsMode = false },
        )
    }
    if (confirmForget) {
        ConfirmDialog(
            title = stringResource(R.string.integrations_ha_forget_title),
            text = stringResource(R.string.integrations_ha_forget_body),
            confirmLabel = stringResource(R.string.integrations_ha_forget_confirm),
            onConfirm = actions::onForgetMqtt,
            onDismiss = { confirmForget = false },
        )
    }
}

@Composable
private fun TestActionRow(
    shapes: androidx.compose.material3.ListItemShapes,
    label: String,
    busy: Boolean,
    result: TestResultUi?,
    onClick: () -> Unit,
) {
    ContentRow(
        shapes,
        supporting = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onClick, enabled = !busy) { Text(label) }
                    if (busy) {
                        Spacer(Modifier.size(12.dp))
                        LoadingIndicator(Modifier.size(28.dp))
                    }
                }
                result?.let { r ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(
                            if (r.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            r.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
    ) { Spacer(Modifier.size(0.dp)) }
}

@Composable
private fun PackageAllowListDialog(
    selected: Set<String>,
    available: List<ReceiverAppOption>,
    onSave: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf(selected.toList()) }
    var manual by rememberSaveable { mutableStateOf("") }
    val allEntries = (available + draft.filter { p -> available.none { it.packageName == p } }.map { ReceiverAppOption(it, it) })
        .distinctBy { it.packageName }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.integrations_bc_packages)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = manual,
                        onValueChange = { manual = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.integrations_bc_packages_add)) },
                        placeholder = { Text(stringResource(R.string.integrations_bc_packages_hint)) },
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = {
                            val pkg = manual.trim()
                            if (pkg.isNotEmpty() && pkg !in draft) draft = draft + pkg
                            manual = ""
                        },
                    ) { Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.integrations_bc_packages_add)) }
                }
                if (allEntries.isEmpty()) {
                    Text(
                        stringResource(R.string.integrations_bc_packages_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(Modifier.fillMaxWidth()) {
                        items(allEntries, key = { it.packageName }) { opt ->
                            val checked = opt.packageName in draft
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { c ->
                                        draft = if (c) (draft + opt.packageName).distinct() else draft - opt.packageName
                                    },
                                )
                                Column {
                                    Text(opt.label, style = MaterialTheme.typography.bodyMedium)
                                    Text(opt.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            FtDialogConfirmButton(onClick = { onSave(draft.toSet()); onDismiss() }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun SecretInputDialog(
    title: String,
    isPassword: Boolean,
    singleLine: Boolean = true,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = singleLine,
                maxLines = if (singleLine) 1 else 6,
                visualTransformation = if (isPassword) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            FtDialogConfirmButton(onClick = { onConfirm(text); onDismiss() }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
internal fun mqttStatusLabel(state: MqttStatusUi, attempt: Int): String = when (state) {
    MqttStatusUi.DISABLED -> stringResource(R.string.integrations_state_disabled)
    MqttStatusUi.OFFLINE -> stringResource(R.string.integrations_state_offline)
    MqttStatusUi.CONNECTING -> stringResource(R.string.integrations_state_connecting)
    MqttStatusUi.CONNECTED -> stringResource(R.string.integrations_state_connected)
    MqttStatusUi.BACKING_OFF -> stringResource(R.string.integrations_state_backoff, attempt)
    MqttStatusUi.ERROR -> stringResource(R.string.integrations_state_error)
}

@Composable
private fun broadcastModeLabel(mode: BroadcastModeUi): String = stringResource(
    when (mode) {
        BroadcastModeUi.ALLOW_LIST -> R.string.integrations_bc_mode_allow_short
        BroadcastModeUi.OPEN -> R.string.integrations_bc_mode_open_short
        BroadcastModeUi.PERMISSION -> R.string.integrations_bc_mode_perm_short
    },
)

@Composable
private fun tlsModeLabel(mode: MqttTlsModeUi): String = stringResource(
    when (mode) {
        MqttTlsModeUi.SYSTEM_CA -> R.string.integrations_mqtt_tls_system
        MqttTlsModeUi.CUSTOM_CA -> R.string.integrations_mqtt_tls_custom
        MqttTlsModeUi.PINNED_SHA256 -> R.string.integrations_mqtt_tls_pin
        MqttTlsModeUi.NONE -> R.string.integrations_mqtt_tls_none
    },
)

@Composable
private fun rateLabel(ms: Long): String = stringResource(
    when (ms) {
        1_000L -> R.string.integrations_rate_1hz
        2_000L -> R.string.integrations_rate_05hz
        5_000L -> R.string.integrations_rate_02hz
        10_000L -> R.string.integrations_rate_01hz
        else -> R.string.integrations_rate_003hz
    },
)

@Composable
private fun coarsenLabel(meters: Int): String =
    if (meters <= 0) stringResource(R.string.integrations_priv_exact)
    else stringResource(R.string.integrations_priv_grid, meters)

private val HOST_LABEL = Regex("^[A-Za-z0-9_]([A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?$")

/** Host name, IPv4 or bracket-less IPv6 only: no scheme, port, path or spaces (those belong elsewhere). */
internal fun isPlausibleBrokerHost(v: String): Boolean {
    if (v.length > 253 || v.any { it.isWhitespace() }) return false
    if (v.contains(':')) return v.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' } && v.count { it == ':' } >= 2
    return v.trimEnd('.').split('.').all { HOST_LABEL.matches(it) }
}
