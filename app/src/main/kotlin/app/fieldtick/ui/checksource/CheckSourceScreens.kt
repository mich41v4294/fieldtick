package app.fieldtick.ui.checksource

import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtSnackbarHost
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.data.db.CheckSourceRecord
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.settings.components.NumberInputDialog
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.SwitchRow
import app.fieldtick.settings.components.ValueRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import app.fieldtick.signal.CheckPhase
import app.fieldtick.signal.CheckStopReason
import app.fieldtick.signal.DriftState
import app.fieldtick.signal.RunEvaluation
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.launch
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

// ---- formatting helpers --------------------------------------------------------------------------------------------

@Composable
private fun locale(): Locale = LocalConfiguration.current.locales[0]

/** [v] with as many decimals as [sigma]'s two leading digits need (90.0 ± 2.2; 50.00 ± 0.17). */
internal fun fmtWithSigma(v: Double, sigma: Double, locale: Locale): String {
    val decimals = if (sigma > 0 && sigma.isFinite()) (1 - floor(log10(sigma)).toInt()).coerceIn(0, 4) else 2
    return String.format(locale, "%.${decimals}f", v)
}

internal fun fmtPlain(v: Double, decimals: Int, locale: Locale): String = String.format(locale, "%.${decimals}f", v)

/** Percent of a deviation: whole numbers from 10 up, one decimal below. */
internal fun fmtPercentDeviation(abs: Double, locale: Locale): String =
    if (abs >= 10) String.format(locale, "%.0f", abs) else String.format(locale, "%.1f", abs)

@Composable
private fun rateText(cps: Double, sigma: Double): String {
    val l = locale()
    return stringResource(R.string.ft_cs_fmt_rate, fmtWithSigma(cps, sigma, l), fmtWithSigma(sigma, sigma, l))
}

@Composable
private fun doseText(v: Double, sigma: Double): String {
    val l = locale()
    val s = if (sigma > 0) sigma else abs(v)
    return stringResource(R.string.ft_cs_fmt_dose, fmtWithSigma(v, s, l), fmtWithSigma(sigma, s, l))
}

@Composable
private fun dateTimeText(wallMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale()).format(Date(wallMs))

@Composable
private fun detectorLabel(d: DetectorChoice): String {
    val base = if (d.tail != null) stringResource(R.string.ft_cs_detector_tail, d.model, d.tail) else d.model
    return if (d.simulated) stringResource(R.string.ft_cs_detector_sim, base) else base
}

private fun mmss(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun verdictText(e: RunEvaluation): String {
    val l = locale()
    return when (e.state) {
        DriftState.REFERENCE_RUN -> stringResource(R.string.ft_cs_verdict_reference)
        DriftState.NO_REFERENCE -> stringResource(R.string.ft_cs_verdict_no_reference)
        DriftState.INDETERMINATE -> stringResource(R.string.ft_cs_verdict_indeterminate)
        DriftState.WITHIN_LIMITS -> stringResource(R.string.ft_cs_verdict_within, app.fieldtick.model.DoseFormat.displayMinus(String.format(l, "%+.1f", (e.deviationPercent ?: 0.0).let { if (abs(it) < 0.05) 0.0 else it })))
        DriftState.BELOW -> {
            val pct = fmtPercentDeviation(abs(e.deviationPercent ?: 0.0), l)
            if (e.beyondSpread) stringResource(R.string.ft_cs_verdict_below_spread, pct) else stringResource(R.string.ft_cs_verdict_below_pct, pct)
        }
        DriftState.ABOVE -> {
            val pct = fmtPercentDeviation(abs(e.deviationPercent ?: 0.0), l)
            if (e.beyondSpread) stringResource(R.string.ft_cs_verdict_above_spread, pct) else stringResource(R.string.ft_cs_verdict_above_pct, pct)
        }
    }
}

// ---- sources list and history --------------------------------------------------------------------------------------

/** Check sources (list, [sourceId] = null) or one source's history. CONTRACT with the navigation graph. */
@Composable
fun CheckSourceRoute(sourceId: Long?, onBack: () -> Unit, onOpenSource: (Long) -> Unit, onRun: (Long) -> Unit) {
    val context = LocalContext.current
    val vm: CheckSourceViewModel = viewModel(key = "check-source-${sourceId ?: "list"}", factory = CheckSourceViewModel.factory(context.app, sourceId))
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val saved = stringResource(R.string.ft_cs_export_done)
    val failed = stringResource(R.string.ft_cs_export_failed)

    var pending by remember { mutableStateOf<CsvExport?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val export = pending
        pending = null
        if (uri == null || export == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(export.text.toByteArray(Charsets.UTF_8)) } ?: error("no stream") }.isSuccess
            }
            snackbar.showSnackbar(if (ok) saved else failed)
        }
    }
    LaunchedEffect(vm) { vm.exports.collect { pending = it; saver.launch(it.fileName) } }
    val goBack by rememberUpdatedState(onBack)
    // A deleted source ends its own history screen.
    LaunchedEffect(state.detailMissing) { if (state.detailMissing) goBack() }

    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth()) {
        if (sourceId == null) {
            CheckSourceListScreen(state, vm, onBack, onOpenSource)
        } else {
            state.detail?.let { CheckSourceDetailScreen(it, state, vm, onBack, onRun) }
        }
        FtSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
internal fun CheckSourceListScreen(state: CheckSourceUiState, vm: CheckSourceViewModel, onBack: () -> Unit, onOpenSource: (Long) -> Unit) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SettingEdit?>(null) }
    val l = locale()
    val p = state.prefs

    SettingsScaffold(title = stringResource(R.string.ft_cs_title), onBack = onBack) {
        block("intro", topPadding = false) {
            NoticeCard(
                NoticeKind.INFO, title = stringResource(R.string.ft_cs_intro_title),
                body = stringResource(R.string.ft_cs_intro_body) + "\n\n" + stringResource(R.string.ft_cs_geometry_hint),
                icon = Icons.Rounded.FactCheck,
            )
        }
        if (state.loaded && state.sources.isEmpty()) {
            block("empty") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.ft_cs_empty_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.ft_cs_empty_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            group("sources") {
                for (c in state.sources) row {
                    val summary = if (c.runCount == 0) stringResource(R.string.ft_cs_card_no_runs)
                    else stringResource(R.string.ft_cs_card_runs, c.runCount, dateTimeText(c.lastRunWallMs ?: 0L))
                    NavRow(
                        it, c.source.name, onClick = { onOpenSource(c.source.id) },
                        summary = if (c.flagged) summary + "\n" + stringResource(R.string.ft_cs_card_flagged) else summary,
                        leading = { RowIcon(if (c.flagged) Icons.Rounded.WarningAmber else Icons.Rounded.FactCheck, if (c.flagged) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
                    )
                }
            }
        }
        block("add") {
            Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.ft_cs_add))
            }
        }
        group("counting", header = { stringResource(R.string.ft_cs_settings_counting_header) }) {
            row {
                ValueRow(it, stringResource(R.string.ft_cs_set_target), stringResource(R.string.ft_cs_fmt_percent, fmtPlain(p.checkSourceTargetPercent.toDouble(), 1, l)),
                    onClick = { editing = SettingEdit.Target }, summary = stringResource(R.string.ft_cs_set_target_summary))
            }
            row {
                ValueRow(it, stringResource(R.string.ft_cs_set_max_minutes), stringResource(R.string.ft_cs_fmt_minutes, p.checkSourceMaxMinutes),
                    onClick = { editing = SettingEdit.MaxMinutes }, summary = stringResource(R.string.ft_cs_set_max_minutes_summary))
            }
        }
        group("drift", header = { stringResource(R.string.ft_cs_settings_drift_header) }) {
            row {
                ValueRow(it, stringResource(R.string.ft_cs_set_reference_runs), p.checkSourceReferenceRuns.toString(),
                    onClick = { editing = SettingEdit.ReferenceRuns }, summary = stringResource(R.string.ft_cs_set_reference_runs_summary))
            }
            row {
                ValueRow(it, stringResource(R.string.ft_cs_set_drift_percent), stringResource(R.string.ft_cs_fmt_percent, p.checkSourceDriftPercent.toString()),
                    onClick = { editing = SettingEdit.DriftPercent }, summary = stringResource(R.string.ft_cs_set_drift_percent_summary))
            }
            row {
                ValueRow(it, stringResource(R.string.ft_cs_set_drift_sigma), "${fmtPlain(p.checkSourceDriftSigma.toDouble(), 1, l)} σ",
                    onClick = { editing = SettingEdit.DriftSigma }, summary = stringResource(R.string.ft_cs_set_drift_sigma_summary))
            }
        }
        group("reminder", header = { stringResource(R.string.ft_cs_settings_reminder_header) }) {
            row {
                SwitchRow(it, stringResource(R.string.ft_cs_set_reminder), p.checkSourceReminder,
                    onCheckedChange = { on -> vm.update { u -> u.copy(checkSourceReminder = on) } }, summary = stringResource(R.string.ft_cs_set_reminder_summary))
            }
            if (p.checkSourceReminder) row {
                ValueRow(it, stringResource(R.string.ft_cs_set_reminder_days), stringResource(R.string.ft_cs_days_value, p.checkSourceReminderDays),
                    onClick = { editing = SettingEdit.ReminderDays }, summary = stringResource(R.string.ft_cs_set_reminder_days_summary))
            }
        }
        if (state.sources.any { it.runCount > 0 }) {
            group("export") {
                row {
                    NavRow(it, stringResource(R.string.ft_cs_export_all), onClick = { vm.exportCsv(null) }, leading = { RowIcon(Icons.Rounded.FileDownload) }, showChevron = false)
                }
            }
        }
    }

    if (adding) SourceDialog(null, onDismiss = { adding = false }) { name, note, half -> vm.addSource(name, note, half) { id -> onOpenSource(id) } }
    editing?.let { e -> SettingDialog(e, p, onDismiss = { editing = null }, update = vm::update) }
}

private enum class SettingEdit { Target, MaxMinutes, ReferenceRuns, DriftPercent, DriftSigma, ReminderDays }

@Composable
private fun SettingDialog(edit: SettingEdit, p: app.fieldtick.prefs.UiPrefs, onDismiss: () -> Unit, update: ((app.fieldtick.prefs.UiPrefs) -> app.fieldtick.prefs.UiPrefs) -> Unit) {
    val l = locale()
    val parse: (String) -> Double? = { it.trim().replace(',', '.').toDoubleOrNull() }
    val whole = edit != SettingEdit.Target && edit != SettingEdit.DriftSigma
    val (title, initial, lo, hi) = when (edit) {
        SettingEdit.Target -> Quad(R.string.ft_cs_set_target, fmtPlain(p.checkSourceTargetPercent.toDouble(), 1, l), 0.5, 25.0)
        SettingEdit.MaxMinutes -> Quad(R.string.ft_cs_set_max_minutes, p.checkSourceMaxMinutes.toString(), 1.0, 60.0)
        SettingEdit.ReferenceRuns -> Quad(R.string.ft_cs_set_reference_runs, p.checkSourceReferenceRuns.toString(), 2.0, 10.0)
        SettingEdit.DriftPercent -> Quad(R.string.ft_cs_set_drift_percent, p.checkSourceDriftPercent.toString(), 0.0, 90.0)
        SettingEdit.DriftSigma -> Quad(R.string.ft_cs_set_drift_sigma, fmtPlain(p.checkSourceDriftSigma.toDouble(), 1, l), 1.0, 10.0)
        SettingEdit.ReminderDays -> Quad(R.string.ft_cs_set_reminder_days, p.checkSourceReminderDays.toString(), 1.0, 365.0)
    }
    val rangeError = stringResource(R.string.ft_cs_err_range, fmtPlain(lo, if (lo % 1.0 == 0.0) 0 else 1, l), fmtPlain(hi, 0, l))
    NumberInputDialog(
        title = stringResource(title), initial = initial, unit = null, parse = parse, decimal = !whole,
        validate = { v -> if (v < lo || v > hi || (whole && v % 1.0 != 0.0)) rangeError else null },
        onConfirm = { v ->
            update { u ->
                when (edit) {
                    SettingEdit.Target -> u.copy(checkSourceTargetPercent = v.toFloat())
                    SettingEdit.MaxMinutes -> u.copy(checkSourceMaxMinutes = v.toInt())
                    SettingEdit.ReferenceRuns -> u.copy(checkSourceReferenceRuns = v.toInt())
                    SettingEdit.DriftPercent -> u.copy(checkSourceDriftPercent = v.toInt())
                    SettingEdit.DriftSigma -> u.copy(checkSourceDriftSigma = v.toFloat())
                    SettingEdit.ReminderDays -> u.copy(checkSourceReminderDays = v.toInt())
                }
            }
        },
        onDismiss = onDismiss,
    )
}

private data class Quad(val title: Int, val initial: String, val lo: Double, val hi: Double)

/** Name, note and optional half-life (entered in years) of a source. */
@Composable
private fun SourceDialog(initial: CheckSourceRecord?, onDismiss: () -> Unit, onConfirm: (String, String, Double?) -> Unit) {
    val l = locale()
    var name by rememberSaveable { mutableStateOf(initial?.name.orEmpty()) }
    var note by rememberSaveable { mutableStateOf(initial?.note.orEmpty()) }
    var half by rememberSaveable { mutableStateOf(initial?.halfLifeDays?.let { trimYears(it / DAYS_PER_YEAR, l) }.orEmpty()) }
    val years = half.trim().replace(',', '.').toDoubleOrNull()
    val halfInvalid = half.isNotBlank() && (years == null || years <= 0.0 || !years.isFinite())
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial == null) R.string.ft_cs_new_title else R.string.ft_cs_edit_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    name, { if (it.length <= 60) name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.ft_cs_name)) }, placeholder = { Text(stringResource(R.string.ft_cs_name_hint)) },
                )
                OutlinedTextField(
                    note, { if (it.length <= 200) note = it }, modifier = Modifier.fillMaxWidth(), minLines = 1, maxLines = 3,
                    label = { Text(stringResource(R.string.ft_cs_note)) }, placeholder = { Text(stringResource(R.string.ft_cs_note_hint)) },
                )
                OutlinedTextField(
                    half, { half = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    label = { Text(stringResource(R.string.ft_cs_half_life)) },
                    isError = halfInvalid,
                    supportingText = { Text(if (halfInvalid) stringResource(R.string.ft_cs_half_life_invalid) else stringResource(R.string.ft_cs_half_life_hint)) },
                )
            }
        },
        confirmButton = {
            FtDialogConfirmButton(
                onClick = { onConfirm(name.trim(), note.trim(), years?.takeIf { !halfInvalid }?.let { it * DAYS_PER_YEAR }); onDismiss() },
                enabled = name.isNotBlank() && !halfInvalid,
            ) { Text(stringResource(R.string.ft_cs_save)) }
        },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.ft_cs_cancel)) } },
    )
}

private const val DAYS_PER_YEAR = 365.25

private fun trimYears(v: Double, l: Locale): String = String.format(l, "%.2f", v).trimEnd('0').trimEnd('.', ',')

@Composable
internal fun CheckSourceDetailScreen(detail: DetailUi, state: CheckSourceUiState, vm: CheckSourceViewModel, onBack: () -> Unit, onRun: (Long) -> Unit) {
    val source = detail.source
    val history = detail.history
    var editing by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var deletingRun by remember { mutableStateOf<Long?>(null) }
    val l = locale()

    SettingsScaffold(
        title = source.name, onBack = onBack,
        actions = {
            IconButton(onClick = { vm.exportCsv(source.id) }, enabled = history.rows.isNotEmpty()) {
                Icon(Icons.Rounded.FileDownload, contentDescription = stringResource(R.string.ft_cs_export_csv))
            }
            IconButton(onClick = { editing = true }) { Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.ft_cs_edit)) }
            IconButton(onClick = { deleting = true }) { Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.ft_cs_delete)) }
        },
    ) {
        block("run", topPadding = false) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onRun(source.id) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.ft_cs_run))
                }
                if (state.connected == null) {
                    Text(stringResource(R.string.ft_cs_run_need_detector), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    listOf(source.note.takeIf { it.isNotBlank() }, stringResource(R.string.ft_cs_geometry_hint)).filterNotNull().joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (history.detectors.size > 1) {
            block("detectors") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (d in history.detectors) {
                        FilterChip(selected = d.id == history.selected?.id, onClick = { vm.selectDetector(d.id) }, label = { Text(detectorLabel(d)) })
                    }
                }
            }
        }
        history.latest?.let { latest ->
            val flagged = latest.evaluation.flagged
            if (latest.evaluation.state != DriftState.REFERENCE_RUN && latest.evaluation.state != DriftState.NO_REFERENCE) block("verdict") {
                NoticeCard(
                    if (flagged) NoticeKind.WARNING else NoticeKind.SUCCESS,
                    title = verdictText(latest.evaluation),
                    body = null,
                )
            }
        }
        if (history.rows.isNotEmpty()) {
            block("chart") {
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh), shape = MaterialTheme.shapes.large) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val latest = history.rows.last().run
                        val cd = stringResource(R.string.ft_cs_chart_cd, history.rows.size, rateText(latest.netCps, latest.netCpsSigma))
                        CheckSourceChart(history.rows, Modifier.fillMaxWidth().height(200.dp).semantics { contentDescription = cd })
                        Text(stringResource(R.string.ft_cs_chart_legend), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val ref = history.reference
                        Text(
                            if (ref != null) stringResource(R.string.ft_cs_reference_value, fmtWithSigma(ref.netCps, ref.netSigma, l), fmtWithSigma(ref.netSigma, ref.netSigma, l), ref.runs)
                            else stringResource(R.string.ft_cs_reference_building, history.referenceRuns, history.rows.size),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        source.halfLifeDays?.let {
                            Text(stringResource(R.string.ft_cs_reference_decay, trimYears(it / DAYS_PER_YEAR, l)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            group("runs", header = { stringResource(R.string.ft_cs_runs_header) }) {
                for (row in history.rows.asReversed()) row { shapes ->
                    ContentRow(
                        shapes,
                        title = { Text(rateText(row.run.netCps, row.run.netCpsSigma)) },
                        supporting = {
                            Column {
                                Text(dateTimeText(row.run.wallMs))
                                Text(verdictText(row.evaluation), color = if (row.evaluation.flagged) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        trailing = {
                            IconButton(onClick = { deletingRun = row.run.id }) {
                                Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.ft_cs_delete_run_title))
                            }
                        },
                    )
                }
            }
        }
    }

    if (editing) SourceDialog(source, onDismiss = { editing = false }) { name, note, half -> vm.updateSource(source.id, name, note, half) }
    if (deleting) FtAlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text(stringResource(R.string.ft_cs_delete_source_title, source.name)) },
        text = { Text(stringResource(R.string.ft_cs_delete_source_text)) },
        confirmButton = { FtDialogConfirmButton(onClick = { deleting = false; vm.deleteSource(source.id) }, destructive = true) { Text(stringResource(R.string.ft_cs_delete)) } },
        dismissButton = { FtDialogDismissButton(onClick = { deleting = false }) { Text(stringResource(R.string.ft_cs_cancel)) } },
    )
    deletingRun?.let { id ->
        FtAlertDialog(
            onDismissRequest = { deletingRun = null },
            title = { Text(stringResource(R.string.ft_cs_delete_run_title)) },
            text = { Text(stringResource(R.string.ft_cs_delete_run_text)) },
            confirmButton = { FtDialogConfirmButton(onClick = { deletingRun = null; vm.deleteRun(id) }, destructive = true) { Text(stringResource(R.string.ft_cs_delete)) } },
            dismissButton = { FtDialogDismissButton(onClick = { deletingRun = null }) { Text(stringResource(R.string.ft_cs_cancel)) } },
        )
    }
}

/**
 * Net rate over time: a dot with a ±2σ bar per run (flagged runs in the error colour), the reference as a dashed line
 * (following the decay when a half-life is set) and its ±2σ as a band.
 */
@Composable
internal fun CheckSourceChart(rows: List<HistoryRow>, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = cs.onSurfaceVariant)
    val l = locale()
    Canvas(modifier) {
        if (rows.isEmpty()) return@Canvas
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (r in rows) {
            lo = min(lo, r.run.netCps - 2 * r.run.netCpsSigma); hi = max(hi, r.run.netCps + 2 * r.run.netCpsSigma)
            val e = r.evaluation.expectedCps
            val sg = r.evaluation.expectedSigma
            if (e != null && sg != null) {
                lo = min(lo, e - 2 * sg); hi = max(hi, e + 2 * sg)
            }
        }
        if (!(hi > lo)) { lo -= 1.0; hi += 1.0 }
        val pad = (hi - lo) * 0.08
        lo -= pad; hi += pad
        val leftPad = 44.dp.toPx()
        val plotW = size.width - leftPad - 8.dp.toPx()
        val plotH = size.height - 4.dp.toPx()
        val t0 = rows.first().run.wallMs
        val span = (rows.last().run.wallMs - t0).coerceAtLeast(1L)
        fun x(ms: Long) = if (rows.size == 1) leftPad + plotW / 2 else leftPad + plotW * ((ms - t0).toFloat() / span)
        fun y(v: Double) = 2.dp.toPx() + plotH * (1f - ((v - lo) / (hi - lo)).toFloat())

        for (i in 0..2) { // grid and y labels
            val v = lo + (hi - lo) * i / 2.0
            val yy = y(v)
            drawLine(cs.outlineVariant, Offset(leftPad, yy), Offset(size.width, yy), strokeWidth = 1.dp.toPx())
            val text = measurer.measure(fmtPlain(v, if (hi - lo >= 20) 0 else 1, l), labelStyle)
            drawText(text, topLeft = Offset(0f, yy - text.size.height / 2f))
        }
        val withRef = rows.filter { it.evaluation.expectedCps != null && it.evaluation.expectedSigma != null }
        if (withRef.size >= 2) {
            val band = Path()
            withRef.forEachIndexed { i, r ->
                val e = r.evaluation.expectedCps ?: return@forEachIndexed
                val sg = r.evaluation.expectedSigma ?: return@forEachIndexed
                val p = Offset(x(r.run.wallMs), y(e + 2 * sg))
                if (i == 0) band.moveTo(p.x, p.y) else band.lineTo(p.x, p.y)
            }
            withRef.asReversed().forEach { r ->
                val e = r.evaluation.expectedCps ?: return@forEach
                val sg = r.evaluation.expectedSigma ?: return@forEach
                band.lineTo(x(r.run.wallMs), y(e - 2 * sg))
            }
            band.close()
            drawPath(band, cs.tertiaryContainer.copy(alpha = 0.7f))
            val line = Path()
            withRef.forEachIndexed { i, r -> val p = Offset(x(r.run.wallMs), y(r.evaluation.expectedCps!!)); if (i == 0) line.moveTo(p.x, p.y) else line.lineTo(p.x, p.y) }
            drawPath(line, cs.tertiary, style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))))
        } else if (withRef.size == 1) {
            val e = withRef.single().evaluation.expectedCps ?: 0.0
            drawLine(cs.tertiary, Offset(leftPad, y(e)), Offset(size.width, y(e)), strokeWidth = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
        }
        for (r in rows) {
            val color: Color = if (r.evaluation.flagged) cs.error else cs.primary
            val xx = x(r.run.wallMs)
            val top = y(r.run.netCps + 2 * r.run.netCpsSigma)
            val bottom = y(r.run.netCps - 2 * r.run.netCpsSigma)
            drawLine(color, Offset(xx, top), Offset(xx, bottom), strokeWidth = 2.dp.toPx())
            drawLine(color, Offset(xx - 4.dp.toPx(), top), Offset(xx + 4.dp.toPx(), top), strokeWidth = 2.dp.toPx())
            drawLine(color, Offset(xx - 4.dp.toPx(), bottom), Offset(xx + 4.dp.toPx(), bottom), strokeWidth = 2.dp.toPx())
            drawCircle(color, 4.dp.toPx(), Offset(xx, y(r.run.netCps)))
        }
    }
}

// ---- a guided run ----------------------------------------------------------------------------------------------

/** Guided check run. CONTRACT with the navigation graph. */
@Composable
fun CheckRunRoute(sourceId: Long, onBack: () -> Unit, onOpenHistory: (Long) -> Unit) {
    val context = LocalContext.current
    val vm: CheckRunViewModel = viewModel(key = "check-run-$sourceId", factory = CheckRunViewModel.factory(context.app, sourceId))
    val state by vm.state.collectAsStateWithLifecycle()
    val goBack by rememberUpdatedState(onBack)
    LaunchedEffect(vm) { vm.effects.collect { if (it is CheckRunEffect.Close) goBack() } }

    val active = state.step == RunStep.BACKGROUND || state.step == RunStep.PLACE_SOURCE || state.step == RunStep.SOURCE
    val counting = state.step == RunStep.BACKGROUND || state.step == RunStep.SOURCE
    var confirmCancel by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = active || state.step == RunStep.RESULT) { confirmCancel = true }
    val view = LocalView.current
    DisposableEffect(counting) {
        view.keepScreenOn = counting
        onDispose { view.keepScreenOn = false }
    }

    CheckRunScreen(state, vm, onBack = { if (active || state.step == RunStep.RESULT) confirmCancel = true else onBack() }, onOpenHistory = { onOpenHistory(sourceId) })

    if (confirmCancel) FtAlertDialog(
        onDismissRequest = { confirmCancel = false },
        title = { Text(stringResource(R.string.ft_cs_run_cancel_title)) },
        text = { Text(stringResource(R.string.ft_cs_run_cancel_text)) },
        confirmButton = { FtDialogConfirmButton(onClick = { confirmCancel = false; vm.cancel(); onBack() }, destructive = true) { Text(stringResource(R.string.ft_cs_run_cancel)) } },
        dismissButton = { FtDialogDismissButton(onClick = { confirmCancel = false }) { Text(stringResource(R.string.ft_cs_run_keep)) } },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CheckRunScreen(state: CheckRunUiState, vm: CheckRunViewModel, onBack: () -> Unit, onOpenHistory: () -> Unit) {
    val l = locale()
    val title = stringResource(R.string.ft_cs_run_title, state.source?.name.orEmpty())
    SettingsScaffold(title = title, onBack = onBack, subtitle = state.detector?.let { detectorLabel(it) }) {
        if (state.interrupted && state.step == RunStep.READY) {
            block("interrupted", topPadding = false) { NoticeCard(NoticeKind.WARNING, title = stringResource(R.string.ft_cs_run_interrupted)) }
        }
        when (state.step) {
            RunStep.NO_DETECTOR -> block("nodetector", topPadding = false) {
                if (state.loaded) NoticeCard(NoticeKind.WARNING, title = stringResource(R.string.ft_cs_run_no_detector_title), body = stringResource(R.string.ft_cs_run_no_detector_body))
            }
            RunStep.READY -> {
                block("ready") {
                    NoticeCard(
                        NoticeKind.INFO, title = stringResource(R.string.ft_cs_geometry_hint),
                        body = stringResource(R.string.ft_cs_run_ready_body, fmtPlain(state.targetPercent, 1, l), state.maxMinutes),
                        icon = Icons.Rounded.FactCheck,
                    )
                }
                block("start") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.start(reuseBackground = false) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_cs_run_start)) }
                        state.reusable?.let { r ->
                            OutlinedButton(onClick = { vm.start(reuseBackground = true) }, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.ft_cs_run_reuse, stringResource(R.string.ft_cs_fmt_minutes, (r.ageMs / 60_000L).toInt())))
                            }
                            Text(
                                rateText(r.record.backgroundCps, r.record.backgroundCpsSigma),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                    }
                }
            }
            RunStep.BACKGROUND, RunStep.SOURCE -> counting(state, vm)
            RunStep.PLACE_SOURCE -> {
                block("place", topPadding = false) {
                    NoticeCard(NoticeKind.INFO, title = stringResource(R.string.ft_cs_run_place_title), body = stringResource(R.string.ft_cs_run_place_body), icon = Icons.Rounded.FactCheck)
                }
                state.progress?.background?.let { bg ->
                    block("placebg") { Text(stringResource(R.string.ft_cs_run_live_background) + ": " + rateText(bg.cps, bg.sigma), style = MaterialTheme.typography.bodyMedium) }
                }
                block("placego") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = vm::beginSource, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_cs_run_place_go)) }
                        OutlinedButton(onClick = vm::cancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_cs_run_cancel)) }
                    }
                }
            }
            RunStep.RESULT -> result(state, vm)
            RunStep.SAVED -> saved(state, vm, onOpenHistory)
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.counting(state: CheckRunUiState, vm: CheckRunViewModel) {
    val bgPhase = state.step == RunStep.BACKGROUND
    block("counting", topPadding = false) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            NoticeCard(
                NoticeKind.INFO,
                title = stringResource(if (bgPhase) R.string.ft_cs_run_bg_title else R.string.ft_cs_run_src_title),
                body = stringResource(if (bgPhase) R.string.ft_cs_run_bg_body else R.string.ft_cs_run_src_body),
                icon = Icons.Rounded.FactCheck,
            )
            LinearProgressIndicator(progress = { state.progress?.fraction ?: 0f }, modifier = Modifier.fillMaxWidth())
            if (state.waitingForDetector) {
                NoticeCard(NoticeKind.WARNING, title = stringResource(R.string.ft_cs_run_waiting_title), body = stringResource(R.string.ft_cs_run_waiting_body))
            }
        }
    }
    group("live") {
        val p = state.progress
        row {
            ContentRow(it, title = { Text(stringResource(R.string.ft_cs_run_elapsed)) }, trailing = { Text(mmss(p?.phaseElapsedMs ?: 0L)) })
        }
        if (bgPhase) {
            row {
                ContentRow(it, title = { Text(stringResource(R.string.ft_cs_run_live_background)) }, trailing = {
                    val bg = p?.background
                    Text(if (bg == null) stringResource(R.string.ft_cs_run_settling) else rateText(bg.cps, bg.sigma))
                })
            }
        } else {
            row {
                ContentRow(it, title = { Text(stringResource(R.string.ft_cs_run_live_net)) }, trailing = {
                    val net = p?.net
                    Text(if (net == null) stringResource(R.string.ft_cs_run_settling) else rateText(net.cps, net.sigma))
                })
            }
            row {
                ContentRow(it, title = { Text(stringResource(R.string.ft_cs_run_live_uncertainty)) }, trailing = {
                    val rel = p?.net?.relativeUncertainty
                    val l = locale()
                    Text(
                        if (rel == null || !rel.isFinite()) stringResource(R.string.ft_cs_run_settling)
                        else stringResource(R.string.ft_cs_run_unc_value, fmtPlain(rel * 100, 1, l), fmtPlain(state.targetPercent, 1, l)),
                    )
                })
            }
        }
    }
    block("countingbuttons") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!bgPhase) Button(onClick = vm::finishNow, enabled = state.progress?.source != null, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_cs_run_stop)) }
            OutlinedButton(onClick = vm::cancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_cs_run_cancel)) }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.result(state: CheckRunUiState, vm: CheckRunViewModel) {
    val r = state.result ?: return
    block("result", topPadding = false) {
        val l = locale()
        val pct = fmtPlain(state.targetPercent, 1, l)
        val noSignal = r.net.cps <= 0.0
        NoticeCard(
            if (noSignal || r.stopReason != CheckStopReason.TARGET_REACHED) NoticeKind.WARNING else NoticeKind.SUCCESS,
            title = stringResource(R.string.ft_cs_res_title),
            body = when {
                noSignal -> stringResource(R.string.ft_cs_res_no_signal)
                r.stopReason == CheckStopReason.TARGET_REACHED -> stringResource(R.string.ft_cs_stop_target, pct)
                r.stopReason == CheckStopReason.LIMITED_BY_BACKGROUND -> stringResource(R.string.ft_cs_stop_background)
                r.stopReason == CheckStopReason.TIME_CAP -> stringResource(R.string.ft_cs_stop_cap, pct)
                else -> stringResource(R.string.ft_cs_stop_user, pct)
            },
        )
    }
    group("resultvalues") {
        row { ContentRow(it, title = { Text(stringResource(R.string.ft_cs_res_net)) }, trailing = { Text(rateText(r.net.cps, r.net.sigma), style = MaterialTheme.typography.titleMedium) }) }
        val dose = r.net.doseMicroSvH
        val doseSigma = r.net.doseSigma
        if (dose != null && doseSigma != null) {
            row { ContentRow(it, title = { Text(stringResource(R.string.ft_cs_res_dose)) }, trailing = { Text(doseText(dose, doseSigma)) }) }
        }
        row {
            ContentRow(it, title = { Text(stringResource(R.string.ft_cs_res_uncertainty)) }, trailing = {
                val rel = r.net.relativeUncertainty
                Text(if (rel.isFinite()) stringResource(R.string.ft_cs_fmt_percent, fmtPlain(rel * 100, 1, locale())) else "–")
            })
        }
        row { ContentRow(it, title = { Text(stringResource(R.string.ft_cs_res_source)) }, trailing = { Text(rateText(r.source.cps, r.source.sigma)) }) }
        row {
            ContentRow(it, title = { Text(stringResource(if (r.backgroundReused) R.string.ft_cs_res_background_reused else R.string.ft_cs_res_background)) }, trailing = { Text(rateText(r.background.cps, r.background.sigma)) })
        }
        row { ContentRow(it, title = { Text(stringResource(R.string.ft_cs_res_counted)) }, trailing = { Text(mmss(r.source.accumulatedMs)) }) }
        state.temperatureC?.let { t ->
            row { ContentRow(it, title = { Text(stringResource(R.string.ft_cs_res_temperature)) }, trailing = { Text(stringResource(R.string.ft_cs_fmt_temperature, fmtPlain(t, 1, locale()))) }) }
        }
        state.batteryPct?.let { b ->
            row { ContentRow(it, title = { Text(stringResource(R.string.ft_cs_res_battery)) }, trailing = { Text(stringResource(R.string.ft_cs_fmt_battery, b)) }) }
        }
    }
    block("resultbuttons") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = vm::save, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_cs_res_save)) }
            OutlinedButton(onClick = vm::cancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_cs_res_discard)) }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.saved(state: CheckRunUiState, vm: CheckRunViewModel, onOpenHistory: () -> Unit) {
    block("saved", topPadding = false) {
        val e = state.saved?.evaluation
        NoticeCard(
            if (e?.flagged == true) NoticeKind.WARNING else NoticeKind.SUCCESS,
            title = stringResource(R.string.ft_cs_saved_title),
            body = e?.let { verdictOrBuilding(it, state) },
        )
    }
    block("savedbuttons") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onOpenHistory, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_cs_open_history)) }
            OutlinedButton(onClick = vm::again, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_cs_run_again)) }
            FtTonalButton(onClick = vm::close, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_cs_done)) }
        }
    }
}

@Composable
private fun verdictOrBuilding(e: RunEvaluation, state: CheckRunUiState): String =
    if (e.state == DriftState.NO_REFERENCE) stringResource(R.string.ft_cs_reference_building, state.referenceRuns, state.runsOnDetector) else verdictText(e)
