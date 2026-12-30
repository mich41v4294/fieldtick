@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.detectorinfo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtBackButton
import app.fieldtick.designsystem.StaticChip
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DiagnosticEntry
import app.fieldtick.detector.DiagnosticKeys
import app.fieldtick.detector.DiagnosticSection
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.FirmwareTexts
import app.fieldtick.detector.NoteKeys
import app.fieldtick.detector.FirmwareUpdatePath
import app.fieldtick.detector.RegisterRow
import app.fieldtick.model.UnitFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

/** Rows shown before asking the user to refine the register search. */
private const val REGISTER_PAGE = 120

/**
 * "Detector details": identity, firmware (with the hand-off to the vendor app), hardware, live
 * diagnostics, connection, data buffer, searchable registers, configuration text and export.
 * Stateless: everything comes from [state], every action goes to [actions].
 */
@Composable
fun DetectorInfoScreen(state: DetectorInfoUiState, actions: DetectorInfoActions, modifier: Modifier = Modifier) {
    val d = state.diagnostics
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var handOff by rememberSaveable { mutableStateOf(false) }
    val labels = rememberLabels()
    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text(stringResource(R.string.dinfo_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                subtitle = d?.let { { Text(listOf(it.identity.vendor, it.identity.model).distinct().joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                navigationIcon = {
                    FtBackButton(actions::onBack)
                },
                actions = {
                    IconButton(onClick = actions::onRefresh, enabled = state.connected && !state.loading) {
                        Icon(Icons.Rounded.Refresh, stringResource(R.string.dinfo_refresh))
                    }
                    if (d != null) {
                        IconButton(onClick = { actions.onExport(DetectorInfoExport.toText(d, state.exportIncludesSerials, labels)) }) {
                            Icon(Icons.Rounded.Share, stringResource(R.string.dinfo_export))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scroll,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 4.dp, bottom = padding.calculateBottomPadding() + 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            statusItems(state)
            state.handOff?.let { h -> item(key = "handoff_review") { HandOffReviewCard(h, actions, labels) } }
            if (d != null) {
                item(key = "hero") { HeroCard(d) }
                item(key = "firmware") { FirmwareCard(d, state, onUpdate = { handOff = true }, onOpenUrl = actions::onOpenUrl, labels = labels) }
                for (id in DetectorInfoExport.SECTION_ORDER) {
                    val section = d.section(id)?.takeIf { it.entries.isNotEmpty() } ?: continue
                    item(key = "section_${id.name}") { SectionCard(section, labels) }
                }
                d.registers?.let { regs -> registerItems(regs.rows, regs.source, state.registerQuery, actions) }
                d.configurationText?.let { text -> item(key = "config") { ConfigCard(text) } }
                if (d.errors.isNotEmpty()) item(key = "errors") { ErrorsCard(d.errors) }
            }
            item(key = "options") { OptionsCard(state, actions) }
            if (d != null) {
                item(key = "export") {
                    FilledTonalButton(
                        onClick = { actions.onExport(DetectorInfoExport.toText(d, state.exportIncludesSerials, labels)) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) {
                        Icon(Icons.Rounded.Share, null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.dinfo_export))
                    }
                }
            }
        }
    }
    val path = d?.firmware?.updatePath as? FirmwareUpdatePath.VendorApp
    if (handOff && path != null) {
        HandOffDialog(path, state.officialAppInstalled, onDismiss = { handOff = false }, onConfirm = {
            handOff = false
            actions.onHandOffToOfficialApp(path)
        })
    }
}

private fun LazyListScope.statusItems(state: DetectorInfoUiState) {
    val d = state.diagnostics
    when {
        state.loading -> item(key = "loading") {
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                LoadingIndicator(Modifier.size(40.dp))
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.dinfo_loading), style = MaterialTheme.typography.bodyLarge)
            }
        }
        state.error != null -> item(key = "error") { Banner(stringResource(R.string.dinfo_error_whole, state.error), error = true) }
        !state.connected && d == null -> item(key = "disconnected") { Banner(stringResource(R.string.dinfo_disconnected), error = false) }
        !state.connected && d != null -> item(key = "stale") { Banner(stringResource(R.string.dinfo_stale, formatTime(d.collectedAtWallMs)), error = false) }
    }
}

@Composable
private fun Banner(text: String, error: Boolean) {
    Surface(
        color = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (error) Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.onErrorContainer)
            if (error) Spacer(Modifier.width(12.dp))
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun HeroCard(d: DetectorDiagnostics) {
    val id = d.identity
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp)) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Memory, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(28.dp)) }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(id.model, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(id.vendor, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(stringResource(R.string.dinfo_read_at, formatTime(d.collectedAtWallMs)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f))
            }
            if (id.simulated) StaticChip(stringResource(R.string.dinfo_simulated))
        }
    }
}

@Composable
private fun FirmwareCard(
    d: DetectorDiagnostics,
    state: DetectorInfoUiState,
    onUpdate: () -> Unit,
    onOpenUrl: (String) -> Unit,
    labels: (String, String) -> String,
) {
    val fw = d.firmware
    val app = fw?.components?.firstOrNull { it.id == DetectorIdentity.FW_APPLICATION } ?: d.identity.applicationFirmware
    val boot = fw?.components?.firstOrNull { it.id == DetectorIdentity.FW_BOOTLOADER }
    val path = fw?.updatePath as? FirmwareUpdatePath.VendorApp
    val verdict = fw?.status.verdict()
    val attention = verdict == FirmwareVerdict.UNSUPPORTED || verdict == FirmwareVerdict.UPDATE_RECOMMENDED
    Column {
    SectionTitle(stringResource(R.string.dinfo_section_firmware))
    Spacer(Modifier.size(8.dp))
    Card(shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (app != null) Text(stringResource(R.string.dinfo_fw_version, app.version), style = MaterialTheme.typography.headlineSmall)
            app?.build?.let { Text(stringResource(R.string.dinfo_fw_build, localizedBuildStamp(it)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            boot?.let { Text(stringResource(R.string.dinfo_fw_bootloader, listOfNotNull(it.version, it.build?.let(::localizedBuildStamp)).joinToString(" · ")), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            path?.bluetoothPossible?.let { Text(stringResource(if (it) R.string.dinfo_fw_ota_yes else R.string.dinfo_fw_ota_no), style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.size(4.dp))
            Surface(
                color = if (attention) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(16.dp),
            ) {
                val latest = fw?.status?.latestKnown.orEmpty()
                Text(
                    when (verdict) {
                        FirmwareVerdict.UNSUPPORTED -> stringResource(R.string.dinfo_fw_unsupported)
                        FirmwareVerdict.UPDATE_RECOMMENDED -> stringResource(R.string.dinfo_fw_update_recommended)
                        FirmwareVerdict.NEWER_MAY_BE_AVAILABLE -> stringResource(R.string.dinfo_fw_newer, latest)
                        FirmwareVerdict.LATEST_KNOWN -> stringResource(R.string.dinfo_fw_latest, latest)
                        FirmwareVerdict.UNKNOWN -> stringResource(R.string.dinfo_fw_unknown)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
            if (path != null) {
                Spacer(Modifier.size(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onUpdate, enabled = state.connected, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.SystemUpdate, null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (state.officialAppInstalled) R.string.dinfo_fw_update_button else R.string.dinfo_fw_get_app))
                    }
                    fw?.status?.changelogUrl?.let { url ->
                        FtTonalButton(onClick = { onOpenUrl(url) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.dinfo_fw_changelog))
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                Text(stringResource(R.string.dinfo_fw_inapp_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val details = d.section(DiagnosticSectionId.FIRMWARE)?.entries.orEmpty()
                .filter { it.key !in setOf(DiagnosticKeys.FW_APPLICATION, DiagnosticKeys.FW_BOOTLOADER, DiagnosticKeys.FW_OTA_POSSIBLE, DiagnosticKeys.FW_LATEST_KNOWN) }
            if (details.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                details.forEach { EntryRow(it, labels) }
            }
        }
    }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 0.dp).semantics { heading() },
    )
}

@Composable
private fun SectionCard(section: DiagnosticSection, labels: (String, String) -> String) {
    Column {
        SectionTitle(sectionTitle(section.id))
        Spacer(Modifier.size(8.dp))
        Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                section.entries.forEachIndexed { i, e ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    EntryRow(e, labels)
                }
            }
        }
    }
}

@Composable
private fun EntryRow(e: DiagnosticEntry, labels: (String, String) -> String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(labels(e.key, e.label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.45f))
            Spacer(Modifier.width(12.dp))
            Text(
                listOfNotNull(e.value, e.unit?.let { localUnit(it) }).joinToString(" "),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(0.55f),
            )
        }
        (e.noteKey?.let { noteText(it) } ?: e.note)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp)) }
        e.raw?.let {
            Text(
                stringResource(R.string.dinfo_raw, it.chunked(2).chunked(8).joinToString("  ") { g -> g.joinToString(" ") }),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

private fun LazyListScope.registerItems(all: List<RegisterRow>, source: String, query: String, actions: DetectorInfoActions) {
    val rows = RegisterFilter.filter(all, query)
    item(key = "reg_header") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(stringResource(R.string.dinfo_section_registers))
            OutlinedTextField(
                value = query,
                onValueChange = actions::onRegisterQueryChange,
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                placeholder = { Text(stringResource(R.string.dinfo_reg_search)) },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(R.string.dinfo_reg_count, rows.size, all.size) + " · " +
                    stringResource(if (source == "device") R.string.dinfo_reg_source_device else R.string.dinfo_reg_source_catalog),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp),
            )
            if (rows.isEmpty()) Text(stringResource(R.string.dinfo_reg_none), modifier = Modifier.padding(16.dp))
        }
    }
    items(rows.take(REGISTER_PAGE), key = { "reg_${it.address}_${it.name}" }) { RegisterRowItem(it) }
    if (rows.size > REGISTER_PAGE) item(key = "reg_more") { Text(stringResource(R.string.dinfo_reg_more, rows.size - REGISTER_PAGE), modifier = Modifier.padding(16.dp)) }
}

@Composable
private fun RegisterRowItem(r: RegisterRow) {
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(r.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${r.address} · ${r.type}", style = mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    when {
                        r.rawHex == null && !r.valid && r.note != null -> stringResource(R.string.dinfo_reg_not_read)
                        !r.valid -> stringResource(R.string.dinfo_reg_rejected)
                        else -> r.decoded
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (r.valid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                r.rawHex?.let { Text(it, style = mono, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun ConfigCard(text: String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val lines = remember(text) { text.lines() }
    Column {
        SectionTitle(stringResource(R.string.dinfo_section_config))
        Spacer(Modifier.size(8.dp))
        Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.dinfo_config_lines, lines.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.size(8.dp))
                Text(
                    if (expanded) text else lines.take(10).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
                if (lines.size > 10) {
                    FtTonalButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(if (expanded) R.string.dinfo_config_show_less else R.string.dinfo_config_show_all))
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorsCard(errors: List<String>) {
    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dinfo_errors_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
            errors.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer) }
        }
    }
}

@Composable
private fun OptionsCard(state: DetectorInfoUiState, actions: DetectorInfoActions) {
    Column {
        SectionTitle(stringResource(R.string.dinfo_section_options))
        Spacer(Modifier.size(8.dp))
        Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(vertical = 4.dp)) {
                if (state.experimentalAvailable) {
                    SwitchRow(stringResource(R.string.dinfo_opt_experimental), stringResource(R.string.dinfo_opt_experimental_summary), state.experimental, actions::onExperimentalChange)
                }
                SwitchRow(stringResource(R.string.dinfo_opt_serials), stringResource(R.string.dinfo_opt_serials_summary), state.exportIncludesSerials, actions::onExportIncludesSerialsChange)
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun HandOffReviewCard(h: HandOffReview, actions: DetectorInfoActions, labels: (String, String) -> String) {
    var confirmCalibration by rememberSaveable { mutableStateOf(false) }
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(if (h.pending || h.checking) R.string.dinfo_return_waiting_title else R.string.dinfo_return_title),
                style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() },
            )
            when {
                h.checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                    LoadingIndicator(Modifier.size(32.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.dinfo_return_checking), style = MaterialTheme.typography.bodyMedium)
                }
                h.pending -> Text(stringResource(R.string.dinfo_return_waiting_body), style = MaterialTheme.typography.bodyMedium)
            }
            if (h.firmwareBefore != null && h.firmwareAfter != null) {
                Text(
                    if (h.firmwareBefore == h.firmwareAfter) stringResource(R.string.dinfo_return_fw_same, h.firmwareAfter)
                    else stringResource(R.string.dinfo_return_fw_changed, h.firmwareBefore, h.firmwareAfter),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            h.changes?.let { changes ->
                if (changes.isEmpty()) {
                    Text(stringResource(R.string.dinfo_return_no_changes), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text(stringResource(R.string.dinfo_return_changes, changes.size), style = MaterialTheme.typography.bodyMedium)
                    changes.take(16).forEach { c ->
                        Text(
                            "${labels(c.key, c.key.removePrefix("reg."))}: ${c.before ?: UnitFormat.DASH} → ${c.after ?: UnitFormat.DASH}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            }
            h.restoredCount?.let { Text(stringResource(R.string.dinfo_return_restored, it), style = MaterialTheme.typography.bodyMedium) }
            h.restoreFailures.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            h.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (h.pending && !h.checking) {
                    Button(onClick = actions::onCheckAfterHandOff) { Text(stringResource(R.string.dinfo_return_check)) }
                }
                if (h.restorableSettings > 0) {
                    Button(onClick = actions::onRestoreSettings, enabled = !h.restoring) {
                        Text(stringResource(R.string.dinfo_return_restore, h.restorableSettings))
                    }
                }
                if (h.restorableCalibration > 0) {
                    FilledTonalButton(onClick = { confirmCalibration = true }, enabled = !h.restoring) {
                        Text(stringResource(R.string.dinfo_return_restore_calibration))
                    }
                }
                if (h.restoring) LoadingIndicator(Modifier.size(32.dp))
                FtTonalButton(onClick = actions::onDismissHandOff) { Text(stringResource(R.string.dinfo_return_done)) }
            }
        }
    }
    if (confirmCalibration) {
        FtAlertDialog(
            onDismissRequest = { confirmCalibration = false },
            icon = { Icon(Icons.Rounded.WarningAmber, null) },
            title = { Text(stringResource(R.string.dinfo_return_calibration_q)) },
            text = { Text(stringResource(R.string.dinfo_return_calibration_text)) },
            confirmButton = {
                Button(onClick = { confirmCalibration = false; actions.onRestoreCalibration() }) {
                    Text(stringResource(R.string.dinfo_return_calibration_confirm))
                }
            },
            dismissButton = { FtDialogDismissButton(onClick = { confirmCalibration = false }) { Text(stringResource(R.string.dinfo_handoff_cancel)) } },
        )
    }
}

@Composable
private fun HandOffDialog(path: FirmwareUpdatePath.VendorApp, installed: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    FtAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.SystemUpdate, null) },
        title = { Text(stringResource(R.string.dinfo_handoff_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.dinfo_handoff_body))
                path.precautions.mapNotNull { precautionText(it) }.forEach { Bullet(it) }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) { Text(stringResource(if (installed) R.string.dinfo_handoff_confirm else R.string.dinfo_handoff_confirm_store)) }
        },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.dinfo_handoff_cancel)) } },
    )
}

@Composable
private fun ColumnScope.Bullet(text: String) {
    Row {
        Surface(shape = MaterialShapes.Circle.toShape(), color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 7.dp).size(6.dp)) {}
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun noteText(key: String): String? = when (key) {
    NoteKeys.MEANING_UNVERIFIED -> stringResource(R.string.dinfo_note_meaning_unverified)
    NoteKeys.ENCODING_UNVERIFIED -> stringResource(R.string.dinfo_note_encoding_unverified)
    NoteKeys.MANUFACTURER_SPEC -> stringResource(R.string.dinfo_note_manufacturer_spec)
    NoteKeys.RAW_INDEX -> stringResource(R.string.dinfo_note_raw_index)
    else -> null
}

@Composable
private fun localUnit(unit: String): String = if (unit == "cps per µSv/h") stringResource(R.string.dinfo_unit_cps_per_usvh) else unit

@Composable
private fun precautionText(id: String): String? = when (id) {
    FirmwareTexts.PRECAUTION_CHARGED -> stringResource(R.string.dinfo_pre_charged)
    FirmwareTexts.PRECAUTION_PHONE_NEARBY -> stringResource(R.string.dinfo_pre_phone_nearby)
    FirmwareTexts.PRECAUTION_DO_NOT_INTERRUPT -> stringResource(R.string.dinfo_pre_do_not_interrupt)
    FirmwareTexts.PRECAUTION_USB_OTG -> stringResource(R.string.dinfo_pre_usb_otg)
    FirmwareTexts.PRECAUTION_NOTE_SETTINGS -> stringResource(R.string.dinfo_pre_note_settings)
    else -> null
}

@Composable
private fun sectionTitle(id: DiagnosticSectionId): String = stringResource(
    when (id) {
        DiagnosticSectionId.IDENTITY -> R.string.dinfo_section_identity
        DiagnosticSectionId.FIRMWARE -> R.string.dinfo_section_firmware
        DiagnosticSectionId.HARDWARE -> R.string.dinfo_section_hardware
        DiagnosticSectionId.LIVE -> R.string.dinfo_section_live
        DiagnosticSectionId.LINK -> R.string.dinfo_section_link
        DiagnosticSectionId.DATA_BUFFER -> R.string.dinfo_section_data_buffer
        DiagnosticSectionId.EXPERIMENTAL -> R.string.dinfo_section_experimental
        DiagnosticSectionId.OTHER -> R.string.dinfo_section_other
    },
)

/** Localised labels for the shared [DiagnosticKeys]; unknown keys keep the driver's English label. */
@Composable
private fun rememberLabels(): (String, String) -> String {
    val map = mapOf(
        DiagnosticKeys.VENDOR to stringResource(R.string.dinfo_k_vendor),
        DiagnosticKeys.MODEL to stringResource(R.string.dinfo_k_model),
        DiagnosticKeys.SERIAL to stringResource(R.string.dinfo_k_serial),
        DiagnosticKeys.HARDWARE_SERIAL to stringResource(R.string.dinfo_k_hardware_serial),
        DiagnosticKeys.DRIVER to stringResource(R.string.dinfo_k_driver),
        DiagnosticKeys.SIMULATED to stringResource(R.string.dinfo_k_simulated),
        DiagnosticKeys.FW_SIGNATURE to stringResource(R.string.dinfo_k_fw_signature),
        DiagnosticKeys.FW_FILE to stringResource(R.string.dinfo_k_fw_file),
        DiagnosticKeys.FW_ID_STRING to stringResource(R.string.dinfo_k_fw_id),
        DiagnosticKeys.FW_BLUETOOTH to stringResource(R.string.dinfo_k_fw_bluetooth),
        DiagnosticKeys.FW_IMAGE_INFO to stringResource(R.string.dinfo_k_fw_image_info),
        DiagnosticKeys.HW_PRODUCT_NAME to stringResource(R.string.dinfo_k_hw_product),
        DiagnosticKeys.HW_TARGET_FILE to stringResource(R.string.dinfo_k_hw_target_file),
        DiagnosticKeys.HW_USB_IDS to stringResource(R.string.dinfo_k_hw_usb),
        DiagnosticKeys.HW_MANUFACTURER to stringResource(R.string.dinfo_k_hw_manufacturer),
        DiagnosticKeys.HW_TARGET_ID to stringResource(R.string.dinfo_k_hw_target_id),
        DiagnosticKeys.HW_BOOT_SIGNATURE to stringResource(R.string.dinfo_k_hw_boot_signature),
        DiagnosticKeys.HW_FLASH_SERIAL to stringResource(R.string.dinfo_k_hw_flash_serial),
        DiagnosticKeys.HW_CONFIG_RAW to stringResource(R.string.dinfo_k_hw_config),
        DiagnosticKeys.HW_SENSOR to stringResource(R.string.dinfo_k_hw_sensor),
        DiagnosticKeys.HW_SENSITIVITY to stringResource(R.string.dinfo_k_hw_sensitivity),
        DiagnosticKeys.LIVE_TEMPERATURE to stringResource(R.string.dinfo_k_live_temperature),
        DiagnosticKeys.LIVE_MCU_TEMPERATURE to stringResource(R.string.dinfo_k_live_mcu_temperature),
        DiagnosticKeys.LIVE_MCU_VREF to stringResource(R.string.dinfo_k_live_mcu_vref),
        DiagnosticKeys.LIVE_SIPM_BIAS to stringResource(R.string.dinfo_k_live_sipm_bias),
        DiagnosticKeys.LIVE_BLE_TX_POWER to stringResource(R.string.dinfo_k_live_ble_tx),
        DiagnosticKeys.LIVE_RSSI to stringResource(R.string.dinfo_k_live_rssi),
        DiagnosticKeys.LIVE_STATUS_FLAGS to stringResource(R.string.dinfo_k_live_status),
        DiagnosticKeys.LIVE_TEXT_MESSAGE to stringResource(R.string.dinfo_k_live_text),
        DiagnosticKeys.LINK_MTU to stringResource(R.string.dinfo_k_link_mtu),
        DiagnosticKeys.LINK_EXCHANGE to stringResource(R.string.dinfo_k_link_exchange),
        DiagnosticKeys.LINK_LAYOUTS to stringResource(R.string.dinfo_k_link_layouts),
        DiagnosticKeys.LINK_SPEC_FORMAT to stringResource(R.string.dinfo_k_link_spec_format),
        DiagnosticKeys.BUF_POLLS to stringResource(R.string.dinfo_k_buf_polls),
        DiagnosticKeys.BUF_RECORDS to stringResource(R.string.dinfo_k_buf_records),
        DiagnosticKeys.BUF_INCOMPLETE to stringResource(R.string.dinfo_k_buf_incomplete),
        DiagnosticKeys.BUF_LAST_STOP to stringResource(R.string.dinfo_k_buf_last_stop),
        DiagnosticKeys.EXP_FW_DESCRIPTOR to stringResource(R.string.dinfo_k_exp_fw_descriptor),
        DiagnosticKeys.AUDIO_INPUT to stringResource(R.string.dinfo_k_audio_input),
        DiagnosticKeys.AUDIO_PROFILE_KEY to stringResource(R.string.dinfo_k_audio_profile_key),
        DiagnosticKeys.AUDIO_TUBE to stringResource(R.string.dinfo_k_audio_tube),
        DiagnosticKeys.AUDIO_SAMPLE_RATE to stringResource(R.string.dinfo_k_audio_sample_rate),
        DiagnosticKeys.AUDIO_THRESHOLD to stringResource(R.string.dinfo_k_audio_threshold),
        DiagnosticKeys.AUDIO_NOISE to stringResource(R.string.dinfo_k_audio_noise),
        DiagnosticKeys.AUDIO_POLARITY to stringResource(R.string.dinfo_k_audio_polarity),
        DiagnosticKeys.AUDIO_DEAD_TIME to stringResource(R.string.dinfo_k_audio_dead_time),
        DiagnosticKeys.AUDIO_LEVEL_PEAK to stringResource(R.string.dinfo_k_audio_level_peak),
        DiagnosticKeys.AUDIO_LEVEL_RMS to stringResource(R.string.dinfo_k_audio_level_rms),
        DiagnosticKeys.AUDIO_CLIPPED to stringResource(R.string.dinfo_k_audio_clipped),
        DiagnosticKeys.AUDIO_FEEDBACK to stringResource(R.string.dinfo_k_audio_feedback),
        DiagnosticKeys.AUDIO_REJECTS to stringResource(R.string.dinfo_k_audio_rejects),
        DiagnosticKeys.AUDIO_TOTAL to stringResource(R.string.dinfo_k_audio_total),
        DiagnosticKeys.AUDIO_BLOCKS to stringResource(R.string.dinfo_k_audio_blocks),
        DiagnosticKeys.AUDIO_LOST_FRAMES to stringResource(R.string.dinfo_k_audio_lost_frames),
        DiagnosticKeys.AUDIO_SOURCE to stringResource(R.string.dinfo_k_audio_source),
        DiagnosticKeys.AUDIO_REQUESTED_RATE to stringResource(R.string.dinfo_k_audio_requested_rate),
        DiagnosticKeys.AUDIO_ACTUAL_RATE to stringResource(R.string.dinfo_k_audio_actual_rate),
        DiagnosticKeys.AUDIO_DEVICE_RATES to stringResource(R.string.dinfo_k_audio_device_rates),
        DiagnosticKeys.AUDIO_ENCODING to stringResource(R.string.dinfo_k_audio_encoding),
    )
    return remember(map) { { key, fallback -> map[key] ?: fallback } }
}

private fun formatTime(wallMs: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(wallMs))

private val BUILD_STAMP = DateTimeFormatter.ofPattern("MMM d yyyy HH:mm:ss", java.util.Locale.ENGLISH)

/**
 * Firmware build stamps arrive as the compiler's English `__DATE__ __TIME__` text ("Oct 15 2026 10:18:57"); shown in the
 * phone's date format like the other timestamps on this screen. Anything else is shown as received.
 */
internal fun localizedBuildStamp(raw: String, locale: java.util.Locale = java.util.Locale.getDefault()): String = try {
    val parsed = java.time.LocalDateTime.parse(raw.trim().replace(Regex("\\s+"), " "), BUILD_STAMP)
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withLocale(locale).format(parsed)
} catch (_: java.time.format.DateTimeParseException) {
    raw
}
