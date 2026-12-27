package app.fieldtick.ui.settings

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.R
import app.fieldtick.settings.WatchLinkStatus
import app.fieldtick.wear.WatchAdbIssue
import app.fieldtick.wear.WatchAdbStep
import app.fieldtick.wear.WatchInstallers
import app.fieldtick.wear.WatchApkInstallResult
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

/** What the file picker result is for. */
private enum class PickFor { ASK, ADB }

/**
 * Sideload builds: "Install on watch" in Settings › Watch. Pick the APK, then
 * - the watch app is not on the watch (or the link is unknown) → the Wireless-debugging wizard
 *   ([WatchAdbStep]): the only way to put FieldTick on a watch that does not have it yet;
 * - the watch app is running → choose between the Data Layer transfer (confirmed on the watch) and
 *   the wizard.
 */
@Composable
fun rememberWatchInstall(onMessage: (Int) -> Unit): WatchInstallController {
    val context = LocalContext.current
    val datalayer = remember { WatchInstallers.datalayer(context) }
    val adb = remember { WatchInstallers.adb(context) }
    val showMessage by rememberUpdatedState(onMessage)

    var pickFor by rememberSaveable { mutableStateOf(PickFor.ADB) }
    var pendingUri by remember { mutableStateOf<Uri?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            if (pickFor == PickFor.ASK) pendingUri = uri else adb.start(uri)
        }
    }

    val controller = remember {
        object : WatchInstallController {
            override val available: Boolean = true

            override fun requestInstall(linkStatus: WatchLinkStatus?) {
                // The watch app can only receive an APK over the Data Layer while it is running there.
                val warm = linkStatus == WatchLinkStatus.CONNECTED || linkStatus == WatchLinkStatus.UNREACHABLE || linkStatus == WatchLinkStatus.PINGING
                pickFor = if (warm) PickFor.ASK else PickFor.ADB
                try {
                    // APKs are labelled inconsistently across providers; the installer checks the ZIP magic.
                    picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream", "*/*"))
                } catch (_: ActivityNotFoundException) {
                    showMessage(R.string.ft_settings_msg_no_app)
                }
            }

            @Composable
            override fun Dialogs() {
                val apkUi by datalayer.state.collectAsStateWithLifecycle()
                val adbUi by adb.state.collectAsStateWithLifecycle()
                val uri = pendingUri
                if (uri != null) {
                    AlertDialog(
                        onDismissRequest = { pendingUri = null },
                        title = { Text(stringResource(R.string.ft_settings_watch_install_title)) },
                        text = { Text(stringResource(R.string.ft_adbinstall_method_body), Modifier.verticalScroll(rememberScrollState())) },
                        confirmButton = {
                            FtDialogConfirmButton(onClick = { pendingUri = null; datalayer.start(uri) }) {
                                Text(stringResource(R.string.ft_adbinstall_method_watch))
                            }
                        },
                        dismissButton = {
                            FtDialogDismissButton(onClick = { pendingUri = null; adb.start(uri) }) {
                                Text(stringResource(R.string.ft_adbinstall_method_adb))
                            }
                        },
                    )
                }
                if (apkUi.active || apkUi.result != null) DataLayerDialog(apkUi, datalayer)
                if (adbUi.active) AdbWizardDialog(adbUi, adb)
            }
        }
    }
    return controller
}

@Composable
private fun DataLayerDialog(ui: app.fieldtick.wear.WatchApkInstallUi, installer: app.fieldtick.wear.WatchApkInstaller) {
    AlertDialog(
        // While a transfer runs the dialog is only closed through Cancel (a tap-out would silently kill it).
        onDismissRequest = { if (!ui.active) installer.dismiss() },
        title = { Text(stringResource(R.string.ft_settings_watch_install_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val result = ui.result
                when {
                    result != null -> Text(stringResource(watchApkResultString(result)))
                    ui.confirming -> {
                        Text(stringResource(R.string.ft_settings_watch_install_confirming))
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    else -> {
                        Text(stringResource(R.string.ft_settings_watch_install_sending, ui.sentChunks, ui.totalChunks))
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(
                            progress = { if (ui.totalChunks > 0) ui.sentChunks.toFloat() / ui.totalChunks else 0f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.ft_settings_watch_install_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            if (ui.result != null) {
                FtDialogConfirmButton(onClick = { installer.dismiss() }) { Text(stringResource(R.string.ft_settings_ok)) }
            } else {
                FtTonalButton(onClick = { installer.cancel() }) { Text(stringResource(R.string.ft_settings_watch_install_cancel)) }
            }
        },
    )
}

/** Message for the outcome of the Data Layer install flow. */
@StringRes
internal fun watchApkResultString(result: WatchApkInstallResult): Int = when (result) {
    WatchApkInstallResult.OK -> R.string.ft_settings_watch_install_ok
    WatchApkInstallResult.CANCELLED -> R.string.ft_settings_watch_install_cancelled
    WatchApkInstallResult.NO_WATCH -> R.string.ft_settings_watch_install_no_watch
    WatchApkInstallResult.NO_RESPONSE -> R.string.ft_settings_watch_install_no_response
    WatchApkInstallResult.TRANSFER_FAILED -> R.string.ft_settings_watch_install_transfer_failed
    WatchApkInstallResult.READ_FAILED -> R.string.ft_settings_watch_install_read_failed
    WatchApkInstallResult.INVALID_APK -> R.string.ft_settings_watch_install_invalid_apk
    WatchApkInstallResult.TOO_LARGE -> R.string.ft_settings_watch_install_too_large
    WatchApkInstallResult.UNREADABLE -> R.string.ft_adbinstall_issue_unreadable
    WatchApkInstallResult.WRONG_PACKAGE -> R.string.ft_adbinstall_issue_wrong_package
    WatchApkInstallResult.NOT_SIGNED -> R.string.ft_adbinstall_issue_not_signed
    WatchApkInstallResult.DIFFERENT_KEY -> R.string.ft_adbinstall_issue_different_key
    WatchApkInstallResult.NO_PERMISSION -> R.string.ft_settings_watch_install_no_permission
    WatchApkInstallResult.INSTALL_FAILED -> R.string.ft_settings_watch_install_install_failed
    WatchApkInstallResult.CONFIRM_TIMEOUT -> R.string.ft_settings_watch_install_confirm_timeout
}

/** Message for a problem in the Wireless-debugging wizard. */
@StringRes
internal fun adbIssueString(issue: WatchAdbIssue): Int = when (issue) {
    WatchAdbIssue.NOT_PAIRED -> R.string.ft_adbinstall_issue_not_paired
    WatchAdbIssue.WRONG_CODE -> R.string.ft_adbinstall_issue_wrong_code
    WatchAdbIssue.PAIRING_UNSUPPORTED -> R.string.ft_adbinstall_issue_pairing_unsupported
    WatchAdbIssue.PAIRING_FAILED -> R.string.ft_adbinstall_issue_pairing_failed
    WatchAdbIssue.UNREACHABLE -> R.string.ft_adbinstall_issue_unreachable
    WatchAdbIssue.TIMEOUT -> R.string.ft_adbinstall_issue_timeout
    WatchAdbIssue.CONNECTION_LOST -> R.string.ft_adbinstall_issue_connection_lost
    WatchAdbIssue.NOT_AN_APK -> R.string.ft_settings_watch_install_invalid_apk
    WatchAdbIssue.TOO_LARGE -> R.string.ft_settings_watch_install_too_large
    WatchAdbIssue.READ_FAILED -> R.string.ft_settings_watch_install_read_failed
    WatchAdbIssue.UNREADABLE -> R.string.ft_adbinstall_issue_unreadable
    WatchAdbIssue.WRONG_PACKAGE -> R.string.ft_adbinstall_issue_wrong_package
    WatchAdbIssue.NOT_SIGNED -> R.string.ft_adbinstall_issue_not_signed
    WatchAdbIssue.DIFFERENT_KEY -> R.string.ft_adbinstall_issue_different_key
    WatchAdbIssue.UPDATE_INCOMPATIBLE -> R.string.ft_adbinstall_issue_update_incompatible
    WatchAdbIssue.VERSION_DOWNGRADE -> R.string.ft_adbinstall_issue_version_downgrade
    WatchAdbIssue.INSUFFICIENT_STORAGE -> R.string.ft_adbinstall_issue_insufficient_storage
    WatchAdbIssue.INVALID_PACKAGE -> R.string.ft_adbinstall_issue_invalid_package
    WatchAdbIssue.OLDER_SDK -> R.string.ft_adbinstall_issue_older_sdk
    WatchAdbIssue.NO_RESULT -> R.string.ft_adbinstall_issue_no_result
    WatchAdbIssue.REFUSED -> R.string.ft_adbinstall_issue_refused
    WatchAdbIssue.CANCELLED -> R.string.ft_settings_watch_install_cancelled
    WatchAdbIssue.BAD_ADDRESS -> R.string.ft_adbinstall_issue_bad_address
}

/** Problems where trying the same APK again can help (the rest are about the file or the watch's state). */
private fun WatchAdbIssue.retryable(): Boolean = when (this) {
    WatchAdbIssue.UNREACHABLE, WatchAdbIssue.TIMEOUT, WatchAdbIssue.CONNECTION_LOST, WatchAdbIssue.NO_RESULT,
    WatchAdbIssue.REFUSED, WatchAdbIssue.CANCELLED, WatchAdbIssue.NOT_PAIRED, WatchAdbIssue.INSUFFICIENT_STORAGE,
    -> true
    else -> false
}

@Composable
private fun AdbWizardDialog(ui: app.fieldtick.wear.WatchAdbUi, installer: app.fieldtick.wear.WatchAdbInstaller) {
    // The pairing port and the connect port differ: the address is per step.
    var address by rememberSaveable(ui.step) { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    val titleText = stringResource(R.string.ft_settings_watch_install_title)
    // The most recent discovery result fills an empty address field so the common case is one tap.
    val endpoints = if (ui.step == WatchAdbStep.PAIR) ui.pairingEndpoints else ui.connectEndpoints
    LaunchedEffect(endpoints) {
        if (address.isBlank()) endpoints.firstOrNull()?.let { address = "${it.host}:${it.port}" }
    }

    AlertDialog(
        // Mid-install (or mid-pairing) the dialog is closed through Cancel only.
        onDismissRequest = { if (!ui.busy && ui.step != WatchAdbStep.INSTALLING) installer.dismiss() },
        title = { Text(titleText) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (ui.step) {
                    WatchAdbStep.PREPARE -> {
                        Text(stringResource(R.string.ft_adbinstall_prepare_body))
                        if (!ui.apkReady) {
                            Text(stringResource(R.string.ft_adbinstall_preparing), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        FtTonalButton(onClick = { installer.goTo(WatchAdbStep.CONNECT) }, enabled = ui.apkReady) {
                            Text(stringResource(R.string.ft_adbinstall_already_paired))
                        }
                    }
                    WatchAdbStep.PAIR -> {
                        Text(stringResource(R.string.ft_adbinstall_pair_body))
                        EndpointList(endpoints, ui.discoveryFailed, address) { address = "${it.host}:${it.port}" }
                        AddressField(address, { address = it }, ui.busy)
                        OutlinedTextField(
                            value = code,
                            onValueChange = { v -> code = v.filter(Char::isDigit).take(6) },
                            label = { Text(stringResource(R.string.ft_adbinstall_code_label)) },
                            singleLine = true,
                            enabled = !ui.busy,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (ui.busy) {
                            Text(stringResource(R.string.ft_adbinstall_pairing), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        IssueText(ui.issue)
                    }
                    WatchAdbStep.CONNECT -> {
                        if (ui.justPaired) {
                            Text(stringResource(R.string.ft_adbinstall_paired), color = MaterialTheme.colorScheme.primary)
                        }
                        Text(stringResource(R.string.ft_adbinstall_connect_body))
                        EndpointList(endpoints, ui.discoveryFailed, address) { address = "${it.host}:${it.port}" }
                        AddressField(address, { address = it }, ui.busy)
                        IssueText(ui.issue)
                    }
                    WatchAdbStep.INSTALLING -> {
                        val percent = if (ui.totalBytes > 0) (ui.sentBytes.toLong() * 100 / ui.totalBytes).toInt() else 0
                        Text(
                            if (ui.sentBytes == 0) {
                                stringResource(R.string.ft_adbinstall_connecting)
                            } else {
                                stringResource(R.string.ft_adbinstall_installing, percent)
                            },
                        )
                        if (ui.sentBytes == 0) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(progress = { ui.sentBytes.toFloat() / ui.totalBytes }, modifier = Modifier.fillMaxWidth())
                        }
                        Text(
                            stringResource(R.string.ft_adbinstall_installing_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    WatchAdbStep.RESULT -> {
                        val issue = ui.issue
                        Text(
                            stringResource(if (issue == null) R.string.ft_settings_watch_install_ok else adbIssueString(issue)),
                            color = if (issue == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (ui.step) {
                WatchAdbStep.PREPARE ->
                    FtDialogConfirmButton(onClick = { installer.goTo(WatchAdbStep.PAIR) }, enabled = ui.apkReady) {
                        Text(stringResource(R.string.ft_adbinstall_next))
                    }
                WatchAdbStep.PAIR ->
                    FtTonalButton(onClick = { installer.pair(address, code) }, enabled = !ui.busy && address.isNotBlank() && code.length == 6) {
                        Text(stringResource(R.string.ft_adbinstall_pair))
                    }
                WatchAdbStep.CONNECT ->
                    FtTonalButton(onClick = { installer.install(address) }, enabled = !ui.busy && address.isNotBlank()) {
                        Text(stringResource(R.string.ft_adbinstall_install))
                    }
                WatchAdbStep.INSTALLING ->
                    FtTonalButton(onClick = { installer.cancelInstall() }) { Text(stringResource(R.string.ft_settings_watch_install_cancel)) }
                WatchAdbStep.RESULT ->
                    FtTonalButton(onClick = { installer.dismiss() }) { Text(stringResource(R.string.ft_settings_ok)) }
            }
        },
        dismissButton = {
            when (ui.step) {
                WatchAdbStep.PREPARE, WatchAdbStep.PAIR, WatchAdbStep.CONNECT ->
                    FtDialogDismissButton(onClick = { installer.dismiss() }, enabled = !ui.busy) {
                        Text(stringResource(R.string.ft_settings_watch_install_cancel))
                    }
                WatchAdbStep.RESULT ->
                    if (ui.issue?.retryable() == true && ui.apkReady) {
                        FtTonalButton(onClick = { installer.goTo(WatchAdbStep.CONNECT) }) { Text(stringResource(R.string.ft_adbinstall_try_again)) }
                    }
                WatchAdbStep.INSTALLING -> Unit
            }
        },
    )
}

@Composable
private fun IssueText(issue: WatchAdbIssue?) {
    if (issue != null) Text(stringResource(adbIssueString(issue)), color = MaterialTheme.colorScheme.error)
}

@Composable
private fun AddressField(value: String, onChange: (String) -> Unit, busy: Boolean) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(R.string.ft_adbinstall_address_label)) },
        singleLine = true,
        enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Discovered watches as selectable rows; a status line while there are none yet. */
@Composable
private fun EndpointList(
    endpoints: List<app.fieldtick.wear.WatchAdbEndpoint>,
    discoveryFailed: Boolean,
    selectedAddress: String,
    onPick: (app.fieldtick.wear.WatchAdbEndpoint) -> Unit,
) {
    when {
        endpoints.isNotEmpty() -> endpoints.forEach { e ->
            val address = "${e.host}:${e.port}"
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { onPick(e) }.padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = address == selectedAddress, onClick = null)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(e.name, style = MaterialTheme.typography.bodyMedium)
                    Text(address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        discoveryFailed -> Text(
            stringResource(R.string.ft_adbinstall_discovery_failed),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        else -> Text(
            stringResource(R.string.ft_adbinstall_nothing_found),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
