package app.fieldtick.ui.doselog

import app.fieldtick.designsystem.FtSnackbarHost
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.data.doselog.DoseComparison
import app.fieldtick.data.doselog.DoseLogCsv
import app.fieldtick.data.doselog.DoseReport
import app.fieldtick.data.doselog.DoseSource
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtDoseComparison
import app.fieldtick.designsystem.FtEmptyState
import app.fieldtick.designsystem.FtHeroValue
import app.fieldtick.designsystem.FtMetricTile
import app.fieldtick.designsystem.FtNavRow
import app.fieldtick.designsystem.FtRowGroup
import app.fieldtick.designsystem.FtScreenScaffold
import app.fieldtick.designsystem.FtSection
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtSupportingText
import app.fieldtick.designsystem.FtSwitchRow
import app.fieldtick.designsystem.FtTone
import app.fieldtick.designsystem.FtValueRow
import app.fieldtick.settings.components.NumberInputDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

private enum class Export(val mime: String, val ext: String) { CSV("text/csv", "csv"), PDF("application/pdf", "pdf") }

/** Reference dose-rate bounds the user can set, µSv/h. */
private const val MIN_BACKGROUND = 0.001
private const val MAX_BACKGROUND = 100.0

@Composable
fun DoseLogRoute(onBack: () -> Unit, onOpenSession: (Long) -> Unit) {
    val context = LocalContext.current
    val vm: DoseLogViewModel = viewModel(factory = DoseLogViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val saved = stringResource(R.string.ft_dl_export_done)
    val failed = stringResource(R.string.ft_dl_export_failed)
    var pending by remember { mutableStateOf<Export?>(null) }
    var menu by remember { mutableStateOf(false) }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val kind = pending
        pending = null
        val report = state.report
        if (uri == null || kind == null || report == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = when (kind) {
                        Export.CSV -> DoseLogCsv.toString(report, state.config, System.currentTimeMillis()).toByteArray(Charsets.UTF_8)
                        Export.PDF -> DoseLogPdf.render(context, report, state.config, System.currentTimeMillis())
                    }
                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("no stream")
                }.isSuccess
            }
            snackbar.showSnackbar(if (ok) saved else failed)
        }
    }
    fun export(kind: Export) {
        menu = false
        pending = kind
        saver.launch("fieldtick-dose-log-${state.today}.${kind.ext}")
    }

    FtScreenScaffold(
        title = stringResource(R.string.ft_dl_title),
        onBack = onBack,
        snackbarHost = { FtSnackbarHost(snackbar) },
        actions = {
            IconButton(onClick = { menu = true }, enabled = state.report?.isEmpty == false) {
                Icon(Icons.Rounded.FileDownload, contentDescription = stringResource(R.string.ft_dl_export))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.ft_dl_export_csv)) }, onClick = { export(Export.CSV) })
                DropdownMenuItem(text = { Text(stringResource(R.string.ft_dl_export_pdf)) }, onClick = { export(Export.PDF) })
            }
        },
    ) { padding ->
        DoseLogContent(state, vm, onOpenSession, padding)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DoseLogContent(state: DoseLogUiState, vm: DoseLogViewModel, onOpenSession: (Long) -> Unit, padding: PaddingValues) {
    val locale = LocalConfiguration.current.locales[0]
    val report = state.report
    val c = state.config
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var pickingDate by rememberSaveable { mutableStateOf(false) }
    val usvh = stringResource(R.string.ft_dl_unit_usvh)
    val usv = stringResource(R.string.ft_dl_unit_usv)
    val off = stringResource(R.string.ft_dl_off)
    val rangeError = stringResource(R.string.ft_dl_background_range)
    val levelError = stringResource(R.string.ft_dl_level_invalid)
    val notificationGate = app.fieldtick.ui.permissions.rememberPermissionGate()

    LazyColumn(
        // Tablets: a centred column of readable width.
        modifier = Modifier.fillMaxSize().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 720.dp),
        contentPadding = PaddingValues(
            start = FtSpacing.l, end = FtSpacing.l,
            top = padding.calculateTopPadding() + FtSpacing.s, bottom = padding.calculateBottomPadding() + FtSpacing.xl,
        ),
        verticalArrangement = Arrangement.spacedBy(FtSpacing.l),
    ) {
        item("disclaimer") {
            FtBanner(
                message = stringResource(R.string.ft_dl_disclaimer_body), title = stringResource(R.string.ft_dl_disclaimer_title),
                tone = FtTone.Neutral, icon = Icons.Rounded.Info,
            )
        }
        if (!state.loaded || report == null) return@LazyColumn
        if (report.isEmpty) {
            item("empty") {
                FtEmptyState(
                    title = stringResource(R.string.ft_dl_empty_title),
                    message = stringResource(if (report.excludedImported > 0) R.string.ft_dl_empty_excluded else R.string.ft_dl_empty_body),
                )
            }
        } else {
            item("totals") { Totals(report, locale) }
            item("compare") { Comparison(report, c.backgroundMicroSvH, locale, usvh) }
            item("everyday") { FtDoseComparison(report.sinceStart) }
            item("chart") { MonthChart(report, state.today, locale) }
            item("top") { TopSessions(report, locale, onOpenSession) }
            item("sources") { Sources(report) }
        }
        item("counting") {
            FtRowGroup(header = stringResource(R.string.ft_dl_set_header_counting), supporting = stringResource(R.string.ft_dl_set_start_summary)) {
                row { s ->
                    FtValueRow(
                        title = stringResource(R.string.ft_dl_set_start),
                        value = report.startDate?.let { dateText(it, locale) } ?: stringResource(R.string.ft_dl_set_start_none),
                        onClick = { pickingDate = true }, shapes = s,
                    )
                }
                row { s ->
                    FtSwitchRow(
                        title = stringResource(R.string.ft_dl_set_imported), summary = stringResource(R.string.ft_dl_set_imported_summary),
                        checked = c.includeImported, onCheckedChange = vm::setIncludeImported, shapes = s,
                    )
                }
            }
        }
        item("reference") {
            FtRowGroup(header = stringResource(R.string.ft_dl_set_header_reference), supporting = stringResource(R.string.ft_dl_set_background_summary)) {
                row { s ->
                    FtValueRow(
                        title = stringResource(R.string.ft_dl_set_background),
                        value = DoseLogFormat.editable(c.backgroundMicroSvH, locale) + DoseLogFormat.NBSP + usvh,
                        onClick = { editing = "background" }, shapes = s,
                    )
                }
            }
        }
        item("levels") {
            FtRowGroup(header = stringResource(R.string.ft_dl_set_header_levels), supporting = stringResource(R.string.ft_dl_set_levels_summary)) {
                row { s ->
                    FtValueRow(
                        title = stringResource(R.string.ft_dl_set_level_day),
                        value = if (c.dayLevelMicroSv > 0) DoseLogFormat.doseText(c.dayLevelMicroSv, locale) else off,
                        onClick = { editing = "day" }, shapes = s,
                    )
                }
                row { s ->
                    FtValueRow(
                        title = stringResource(R.string.ft_dl_set_level_month),
                        value = if (c.monthLevelMicroSv > 0) DoseLogFormat.doseText(c.monthLevelMicroSv, locale) else off,
                        onClick = { editing = "month" }, shapes = s,
                    )
                }
                row { s ->
                    FtValueRow(
                        title = stringResource(R.string.ft_dl_set_level_year),
                        value = if (c.yearLevelMicroSv > 0) DoseLogFormat.doseText(c.yearLevelMicroSv, locale) else off,
                        onClick = { editing = "year" }, shapes = s,
                    )
                }
            }
        }
    }

    when (editing) {
        "background" -> NumberInputDialog(
            title = stringResource(R.string.ft_dl_set_background), initial = DoseLogFormat.editable(c.backgroundMicroSvH, locale), unit = usvh,
            parse = { parseNumber(it, locale) },
            validate = { if (it < MIN_BACKGROUND || it > MAX_BACKGROUND) rangeError else null },
            onConfirm = { vm.setBackground(it); editing = null }, onDismiss = { editing = null },
            supporting = stringResource(R.string.ft_dl_set_background_summary),
        )
        "day", "month", "year" -> {
            val which = editing
            val current = when (which) { "day" -> c.dayLevelMicroSv; "month" -> c.monthLevelMicroSv; else -> c.yearLevelMicroSv }
            NumberInputDialog(
                title = stringResource(when (which) { "day" -> R.string.ft_dl_set_level_day; "month" -> R.string.ft_dl_set_level_month; else -> R.string.ft_dl_set_level_year }),
                initial = DoseLogFormat.editable(current, locale), unit = usv,
                parse = { if (it.isBlank()) 0.0 else parseNumber(it, locale) },
                validate = { if (it < 0.0) levelError else null },
                onConfirm = {
                    when (which) { "day" -> vm.setDayLevel(it); "month" -> vm.setMonthLevel(it); else -> vm.setYearLevel(it) }
                    // The level alert is a notification: ask just in time, the first time a level is set (no-op once answered).
                    if (it > 0.0) notificationGate.ask(app.fieldtick.ui.permissions.JitFeature.NOTIFICATIONS) { }
                    editing = null
                },
                onDismiss = { editing = null },
                supporting = stringResource(R.string.ft_dl_set_levels_summary),
            )
        }
    }
    if (pickingDate) {
        val initial = report?.startDate ?: state.today
        val picker = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { pickingDate = false },
            confirmButton = {
                FtDialogConfirmButton(onClick = {
                    picker.selectedDateMillis?.let { vm.setStartDate(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    pickingDate = false
                }) { Text(stringResource(R.string.ft_dl_ok)) }
            },
            dismissButton = {
                Row {
                    FtDialogDismissButton(onClick = { vm.setStartDate(null); pickingDate = false }) { Text(stringResource(R.string.ft_dl_set_start_clear)) }
                    FtTonalButton(onClick = { pickingDate = false }) { Text(stringResource(R.string.ft_dl_cancel)) }
                }
            },
        ) { DatePicker(state = picker) }
    }
}

private fun parseNumber(text: String, locale: Locale): Double? =
    text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

private fun dateText(d: LocalDate, locale: Locale): String =
    DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date.from(d.atStartOfDay(ZoneId.systemDefault()).toInstant()))

@Composable
private fun Totals(report: DoseReport, locale: Locale) {
    val total = DoseLogFormat.dose(report.sinceStart, locale)
    val label = report.startDate?.let { stringResource(R.string.ft_dl_total_since, dateText(it, locale)) } ?: stringResource(R.string.ft_dl_total_all)
    Column(verticalArrangement = Arrangement.spacedBy(FtSpacing.m)) {
        Column(verticalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
            Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FtHeroValue(value = total.value, unit = total.unit, description = "$label: ${total.text}")
        }
        // Three tiles side by side clip the unit ("11,5 µ") from font scale 1.3 up: stack them then.
        val stacked = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.25f
        val tiles = listOf(
            stringResource(R.string.ft_dl_today) to report.today,
            stringResource(R.string.ft_dl_month) to report.thisMonth,
            stringResource(R.string.ft_dl_year) to report.thisYear,
        )
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
                for ((l, v) in tiles) {
                    val d = DoseLogFormat.dose(v, locale)
                    FtMetricTile(label = l, value = d.value, unit = d.unit, modifier = Modifier.fillMaxWidth())
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
                for ((l, v) in tiles) {
                    val d = DoseLogFormat.dose(v, locale)
                    FtMetricTile(label = l, value = d.value, unit = d.unit, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Comparison(report: DoseReport, backgroundMicroSvH: Double, locale: Locale, usvh: String) {
    val days = DoseComparison.backgroundDays(report.sinceStart, backgroundMicroSvH)
    val whole = days?.let { DoseLogFormat.wholeDays(it) }
    val perDay = DoseLogFormat.doseText(DoseComparison.microSvPerDay(backgroundMicroSvH), locale)
    val ref = String.format(locale, "%s%s%s", DoseLogFormat.editable(backgroundMicroSvH, locale), DoseLogFormat.NBSP, usvh)
    FtSection(header = stringResource(R.string.ft_dl_comparison_header)) {
        Text(
            if (whole != null) pluralStringResource(R.plurals.ft_dl_cmp_days, whole, whole) else stringResource(R.string.ft_dl_cmp_less),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(stringResource(R.string.ft_dl_cmp_ref, ref, perDay), style = MaterialTheme.typography.bodyMedium)
        FtSupportingText(stringResource(R.string.ft_dl_cmp_scope))
        FtSupportingText(stringResource(R.string.ft_dl_cmp_source))
    }
}

@Composable
private fun MonthChart(report: DoseReport, today: LocalDate, locale: Locale) {
    val months = remember(report, today) {
        val last = YearMonth.from(today)
        (11 downTo 0).map { last.minusMonths(it.toLong()) }
    }
    val values = months.map { report.byMonth[it] ?: 0.0 }
    val max = values.maxOrNull()?.takeIf { it > 0.0 } ?: 1.0
    val best = values.indices.maxByOrNull { values[it] }
    val desc = if (best != null && values[best] > 0.0) {
        stringResource(R.string.ft_dl_chart_desc, DoseLogFormat.doseText(values[best], locale), months[best].month.getDisplayName(TextStyle.FULL_STANDALONE, locale) + " " + months[best].year)
    } else stringResource(R.string.ft_dl_chart_desc_none)
    val bar = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.surfaceContainerHighest
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = labelColor, fontSize = 10.sp)
    val labels = months.map { it.month.getDisplayName(TextStyle.SHORT_STANDALONE, locale).take(3) }
    FtSection(header = stringResource(R.string.ft_dl_chart_header), supporting = desc) {
        Canvas(Modifier.fillMaxWidth().height(160.dp).semantics { contentDescription = desc }) {
            val labelH = 16.dp.toPx()
            val plotH = size.height - labelH
            val slot = size.width / months.size
            val barW = slot * 0.62f
            for (i in months.indices) {
                val x = i * slot + (slot - barW) / 2
                val h = (values[i] / max).toFloat() * plotH
                drawRoundRect(empty, Offset(x, 0f), Size(barW, plotH), CornerRadius(4.dp.toPx()))
                if (h > 0f) drawRoundRect(bar, Offset(x, plotH - h.coerceAtLeast(3.dp.toPx())), Size(barW, h.coerceAtLeast(3.dp.toPx())), CornerRadius(4.dp.toPx()))
                val m = measurer.measure(labels[i], labelStyle)
                drawText(m, topLeft = Offset(i * slot + (slot - m.size.width) / 2, plotH + 2.dp.toPx()))
            }
        }
    }
}

@Composable
private fun TopSessions(report: DoseReport, locale: Locale, onOpenSession: (Long) -> Unit) {
    val top = report.sessions.take(5)
    FtRowGroup(header = stringResource(R.string.ft_dl_top_header)) {
        for (s in top) row { shapes ->
            val x = s.session
            val source = stringResource(if (x.source == DoseSource.DEVICE) R.string.ft_dl_source_device else R.string.ft_dl_source_integrated)
            val reset = if (x.counterResets > 0) " · " + stringResource(R.string.ft_dl_source_reset) else ""
            val date = DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(x.startWallMs))
            FtNavRow(
                title = x.name.ifBlank { date },
                summary = (if (x.name.isBlank()) "" else "$date · ") + source + reset,
                onClick = { onOpenSession(x.id) },
                shapes = shapes,
                trailing = { Text(DoseLogFormat.doseText(s.microSv, locale), style = MaterialTheme.typography.titleSmall) },
            )
        }
    }
}

@Composable
private fun Sources(report: DoseReport) {
    Column(verticalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
        FtSupportingText(stringResource(R.string.ft_dl_sources, report.deviceCounterSessions, report.integratedSessions))
        // QA pass 1: one session read 0.012 µSv in Records and 0.010 here; both are right, the counter just starts at its first reading
        if (report.deviceCounterSessions > 0) FtSupportingText(stringResource(R.string.ft_dl_sources_note))
        if (report.excludedImported > 0) {
            FtSupportingText(stringResource(R.string.ft_dl_excluded, report.excludedImported))
        }
    }
}
