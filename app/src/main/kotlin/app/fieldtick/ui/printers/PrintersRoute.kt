package app.fieldtick.ui.printers

import app.fieldtick.designsystem.FtAlertDialog
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.ble.BondedSppDevice
import app.fieldtick.brother.BrotherMedias
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.LinkKind
import app.fieldtick.printing.BrotherCandidate
import app.fieldtick.printing.BrotherDiscovery
import app.fieldtick.qr.label.LabelFields
import app.fieldtick.sessions.model.BrotherJobUi
import app.fieldtick.sessions.model.BrotherPrinterUi
import app.fieldtick.sessions.ui.BrotherTexts
import app.fieldtick.sessions.ui.LabelFieldsPicker
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

/** Settings › Printers: set up Brother printers (Wi-Fi or Bluetooth), check what is loaded, test print. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PrintersRoute(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val vm: PrintersViewModel = viewModel(factory = PrintersViewModel.factory(context))
    val printers by vm.printers.collectAsState()
    val job by vm.job.collectAsState()
    val mask by vm.fieldsMask.collectAsState()
    val found by vm.found.collectAsState()
    val scanning by vm.scanning.collectAsState()
    val bonded by vm.bonded.collectAsState()

    var sheet by rememberSaveable { mutableStateOf(Sheet.NONE) }
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    var btGranted by remember { mutableStateOf(vm.bluetoothGranted()) }
    var pendingManual by remember { mutableStateOf<(() -> Unit)?>(null) }

    val netPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (vm.missingPermissions(LinkKind.WIFI_TCP).isEmpty()) pendingManual?.invoke()
        pendingManual = null
    }
    val btPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        btGranted = vm.bluetoothGranted()
        vm.refreshBonded()
    }

    LifecycleResumeEffect(Unit) {
        btGranted = vm.bluetoothGranted()
        vm.refreshBonded()
        printers.forEach { vm.refresh(it.id) }
        onPauseOrDispose { }
    }
    DisposableEffect(Unit) { onDispose { vm.stopDiscovery() } }

    SettingsScaffold(title = stringResource(R.string.pr_title), onBack = onBack, modifier = modifier) {
        item(key = "intro") {
            NoticeCard(kind = NoticeKind.INFO, title = stringResource(R.string.pr_intro), icon = Icons.Rounded.Print, modifier = Modifier.padding(top = 8.dp))
        }
        if (printers.isEmpty()) {
            item(key = "empty") {
                Text(stringResource(R.string.pr_empty), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
            }
        }
        for (p in printers) {
            item(key = "printer-${p.id}") {
                PrinterCard(
                    p = p,
                    job = job.takeIf { it.owner() == p.name },
                    onRefresh = { vm.refresh(p.id) },
                    onTest = { vm.testPrint(p.id) },
                    onDefault = { vm.setDefault(p.id) },
                    onStock = { vm.setStock(p.id, it) },
                    onRotate = { vm.setRotate(p.id, it) },
                    onRemove = { removeId = p.id },
                    onRetry = vm::retryJob,
                    onStop = vm::cancelJob,
                    onDismissJob = vm::clearJob,
                )
            }
        }
        item(key = "add") {
            FlowRow(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { sheet = Sheet.WIFI; vm.startDiscovery() }, modifier = Modifier.heightIn(min = 52.dp)) {
                    Icon(Icons.Rounded.Wifi, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp)); Text(stringResource(R.string.pr_add_wifi))
                }
                OutlinedButton(onClick = { sheet = Sheet.MANUAL }, modifier = Modifier.heightIn(min = 52.dp)) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp)); Text(stringResource(R.string.pr_add_manual))
                }
                OutlinedButton(onClick = { sheet = Sheet.BLUETOOTH; vm.refreshBonded() }, modifier = Modifier.heightIn(min = 52.dp)) {
                    Icon(Icons.Rounded.Bluetooth, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp)); Text(stringResource(R.string.pr_add_bt))
                }
            }
        }
        item(key = "details") {
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.pr_details_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Text(stringResource(R.string.pr_details_summary), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LabelFieldsPicker(fields = LabelFields.fromMask(mask), onChange = { vm.setFieldsMask(it.toMask()) })
            }
        }
        item(key = "supported") {
            Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.pr_supported_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.pr_supported_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.pr_beta), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    // ---- remove confirmation ----
    removeId?.let { id ->
        val name = printers.firstOrNull { it.id == id }?.name.orEmpty()
        FtAlertDialog(
            onDismissRequest = { removeId = null },
            title = { Text(stringResource(R.string.pr_remove_title, name)) },
            text = { Text(stringResource(R.string.pr_remove_body)) },
            confirmButton = { FtDialogConfirmButton(onClick = { vm.remove(id); removeId = null }, destructive = true) { Text(stringResource(R.string.pr_remove)) } },
            dismissButton = { FtDialogDismissButton(onClick = { removeId = null }) { Text(stringResource(R.string.pr_cancel)) } },
        )
    }

    // ---- Wi-Fi discovery ----
    if (sheet == Sheet.WIFI) {
        ModalBottomSheet(onDismissRequest = { vm.stopDiscovery(); sheet = Sheet.NONE }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.pr_wifi_title), style = MaterialTheme.typography.titleLarge)
                if (BrotherDiscovery.needsPicker()) Text(stringResource(R.string.pr_wifi_picker_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (scanning) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.pr_wifi_searching), style = MaterialTheme.typography.bodyMedium)
                }
                if (found.isEmpty()) Text(stringResource(R.string.pr_wifi_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (c in found) CandidateRow(c, onAdd = { model -> vm.addDiscovered(c, model); vm.stopDiscovery(); sheet = Sheet.NONE })
            }
            // Pinned: the way out when the printer is not listed.
            OutlinedButton(onClick = { vm.stopDiscovery(); sheet = Sheet.MANUAL }, modifier = Modifier.padding(top = 12.dp).heightIn(min = 52.dp)) { Text(stringResource(R.string.pr_add_manual)) }
            }
        }
    }

    // ---- manual address ----
    if (sheet == Sheet.MANUAL) {
        ManualDialog(
            onDismiss = { sheet = Sheet.NONE },
            onAdd = { address, model, name ->
                val add = { if (vm.addWifi(address, model, name)) sheet = Sheet.NONE }
                if (vm.missingPermissions(LinkKind.WIFI_TCP).isEmpty()) {
                    add(); true
                } else {
                    // Android 17: connecting to a typed-in address needs the local-network permission.
                    pendingManual = { add() }
                    netPermission.launch(vm.missingPermissions(LinkKind.WIFI_TCP).toTypedArray())
                    true
                }
            },
            validate = { app.fieldtick.printing.PrinterAddress.parse(it) != null },
        )
    }

    // ---- Bluetooth ----
    if (sheet == Sheet.BLUETOOTH) {
        ModalBottomSheet(onDismissRequest = { sheet = Sheet.NONE }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.pr_bt_title), style = MaterialTheme.typography.titleLarge)
                if (!btGranted) {
                    Text(stringResource(R.string.pr_bt_permission), style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = { btPermission.launch(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT)) }, modifier = Modifier.heightIn(min = 52.dp)) { Text(stringResource(R.string.pr_grant)) }
                } else {
                    val (brother, other) = bonded.partition { BrotherModel.fromName(it.name) != null }
                    if (bonded.isEmpty()) Text(stringResource(R.string.pr_bt_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    for (d in brother) BondedRow(d, onAdd = { model -> vm.addBluetooth(d, model, ""); sheet = Sheet.NONE })
                    if (other.isNotEmpty()) {
                        Text(stringResource(R.string.pr_bt_other_header), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        for (d in other) BondedRow(d, onAdd = { model -> vm.addBluetooth(d, model, ""); sheet = Sheet.NONE })
                    }
                }
            }
            OutlinedButton(
                onClick = { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
                modifier = Modifier.padding(top = 12.dp).heightIn(min = 52.dp),
            ) { Text(stringResource(R.string.pr_bt_open_settings)) }
            }
        }
    }
}

private enum class Sheet { NONE, WIFI, MANUAL, BLUETOOTH }

private fun BrotherJobUi.owner(): String? = when (this) {
    BrotherJobUi.Idle -> null
    is BrotherJobUi.Running -> printerName
    is BrotherJobUi.Failed -> printerName
    is BrotherJobUi.Finished -> printerName
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrinterCard(
    p: BrotherPrinterUi,
    job: BrotherJobUi?,
    onRefresh: () -> Unit,
    onTest: () -> Unit,
    onDefault: () -> Unit,
    onStock: (String?) -> Unit,
    onRotate: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onRetry: () -> Unit,
    onStop: () -> Unit,
    onDismissJob: () -> Unit,
) {
    val res = LocalContext.current.resources
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (p.link == LinkKind.WIFI_TCP) Icons.Rounded.Wifi else Icons.Rounded.Bluetooth, null, Modifier.padding(end = 12.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(if (p.link == LinkKind.WIFI_TCP) R.string.pr_addr_wifi else R.string.pr_addr_bt, "${p.model.displayName} · ${p.address}"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        BrotherTexts.readinessText(res, p.readiness, p.link),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (p.readiness is app.fieldtick.sessions.model.PrinterReadiness.Unreachable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                IconButton(onClick = onRefresh, modifier = Modifier.size(56.dp)) { Icon(Icons.Rounded.Refresh, stringResource(R.string.pr_check_again)) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onTest, enabled = job !is BrotherJobUi.Running, modifier = Modifier.heightIn(min = 52.dp)) { Text(stringResource(R.string.pr_test_print)) }
                if (p.isDefault) AssistChip(onClick = {}, label = { Text(stringResource(R.string.pr_default_chip)) }, enabled = false, modifier = Modifier.heightIn(min = 48.dp))
                else OutlinedButton(onClick = onDefault, modifier = Modifier.heightIn(min = 52.dp)) { Text(stringResource(R.string.pr_make_default)) }
            }
            job?.let { JobLine(it, p, onRetry, onStop, onDismissJob) }

            var open by remember { mutableStateOf(false) }
            val stocks = remember(p.model) { BrotherMedias.forModel(p.model) }
            Text(stringResource(R.string.pr_stock), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box {
                OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Text(
                        BrotherMedias.byId(p.defaultMediaId)?.let { BrotherTexts.mediaTitle(res, it) } ?: stringResource(R.string.pr_stock_auto),
                        modifier = Modifier.weight(1f), textAlign = TextAlign.Start,
                    )
                    Icon(Icons.Rounded.ArrowDropDown, null)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.pr_stock_auto)) }, onClick = { open = false; onStock(null) }, modifier = Modifier.heightIn(min = 48.dp))
                    for (m in stocks) DropdownMenuItem(text = { Text(BrotherTexts.mediaTitle(res, m)) }, onClick = { open = false; onStock(m.id) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(p.rotate180, role = Role.Switch, onValueChange = onRotate),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.pr_rotate), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.pr_rotate_summary), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = p.rotate180, onCheckedChange = null)
            }
            FtTonalButton(onClick = onRemove, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pr_remove)) }
        }
    }
}

@Composable
private fun JobLine(job: BrotherJobUi, p: BrotherPrinterUi, onRetry: () -> Unit, onStop: () -> Unit, onDismiss: () -> Unit) {
    val res = LocalContext.current.resources
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (job) {
            BrotherJobUi.Idle -> Unit
            is BrotherJobUi.Running -> Text(res.getString(app.fieldtick.sessions.R.string.st_br_job_progress, job.done + 1, job.total), style = MaterialTheme.typography.bodyMedium)
            is BrotherJobUi.Failed -> {
                Text(BrotherTexts.failureText(res, job.failure, p.link), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(app.fieldtick.sessions.R.string.st_br_retry)) }
                    OutlinedButton(onClick = onStop, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(app.fieldtick.sessions.R.string.st_br_cancel)) }
                }
            }
            is BrotherJobUi.Finished -> {
                Text(
                    if (job.unconfirmed) res.getString(app.fieldtick.sessions.R.string.st_br_job_unconfirmed, job.printerName)
                    else res.getQuantityString(app.fieldtick.sessions.R.plurals.st_br_job_done, job.total, job.total),
                    style = MaterialTheme.typography.bodyMedium,
                )
                FtTonalButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(app.fieldtick.sessions.R.string.st_br_close)) }
            }
        }
    }
}

@Composable
private fun ModelDropdown(models: List<BrotherModel>, selected: BrotherModel?, onSelect: (BrotherModel) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text(selected?.displayName ?: stringResource(R.string.pr_model), modifier = Modifier.weight(1f), textAlign = TextAlign.Start)
            Icon(Icons.Rounded.ArrowDropDown, null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (m in models) DropdownMenuItem(text = { Text(m.displayName) }, onClick = { open = false; onSelect(m) }, modifier = Modifier.heightIn(min = 48.dp))
        }
    }
}

@Composable
private fun CandidateRow(c: BrotherCandidate, onAdd: (BrotherModel) -> Unit) {
    var model by remember(c.host) { mutableStateOf(c.model) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(c.name, style = MaterialTheme.typography.titleMedium)
        Text(c.host, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            ModelDropdown(BrotherModel.entries.filter { it.wifi || it.ethernet }, model, { model = it }, Modifier.weight(1f))
            Button(onClick = { model?.let(onAdd) }, enabled = model != null, modifier = Modifier.heightIn(min = 52.dp)) { Text(stringResource(R.string.pr_add)) }
        }
    }
}

@Composable
private fun BondedRow(d: BondedSppDevice, onAdd: (BrotherModel) -> Unit) {
    var model by remember(d.address) { mutableStateOf(BrotherModel.fromName(d.name)?.takeIf { it.bluetooth }) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(d.name ?: d.address, style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            ModelDropdown(BrotherModel.entries.filter { it.bluetooth }, model, { model = it }, Modifier.weight(1f))
            Button(onClick = { model?.let(onAdd) }, enabled = model != null, modifier = Modifier.heightIn(min = 52.dp)) { Text(stringResource(R.string.pr_add)) }
        }
    }
}

@Composable
private fun ManualDialog(onDismiss: () -> Unit, onAdd: (String, BrotherModel, String) -> Boolean, validate: (String) -> Boolean) {
    var address by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var modelName by rememberSaveable { mutableStateOf<String?>(null) }
    var touched by rememberSaveable { mutableStateOf(false) }
    val model = modelName?.let { runCatching { BrotherModel.valueOf(it) }.getOrNull() }
    val valid = validate(address)
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pr_add_manual)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = address, onValueChange = { address = it; touched = true }, singleLine = true,
                    label = { Text(stringResource(R.string.pr_address)) }, placeholder = { Text(stringResource(R.string.pr_address_hint)) },
                    isError = touched && !valid, supportingText = { if (touched && !valid) Text(stringResource(R.string.pr_address_invalid)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                ModelDropdown(BrotherModel.entries.filter { it.wifi || it.ethernet }, model, { modelName = it.name })
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text(stringResource(R.string.pr_name)) }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { FtDialogConfirmButton(onClick = { model?.let { onAdd(address, it, name.trim()) } }, enabled = valid && model != null) { Text(stringResource(R.string.pr_add)) } },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.pr_cancel)) } },
    )
}
