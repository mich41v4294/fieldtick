package app.fieldtick.spectrum.calibration

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAction
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtBannerStack
import app.fieldtick.designsystem.FtButtonKind
import app.fieldtick.designsystem.FtButtonRow
import app.fieldtick.designsystem.FtCheckbox
import app.fieldtick.designsystem.FtContentRow
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtEmptyState
import app.fieldtick.designsystem.FtFilterChip
import app.fieldtick.designsystem.FtIconButton
import app.fieldtick.designsystem.FtInfoButton
import app.fieldtick.designsystem.FtLegend
import app.fieldtick.designsystem.FtLegendItem
import app.fieldtick.designsystem.FtProgressBar
import app.fieldtick.designsystem.FtRowGroup
import app.fieldtick.designsystem.FtScreenScaffold
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.designsystem.FtSection
import app.fieldtick.designsystem.FtSnackbarHost
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtStatusChip
import app.fieldtick.designsystem.FtSupportingText
import app.fieldtick.designsystem.FtSwitch
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.FtTone
import app.fieldtick.signal.calibration.FitDegree
import app.fieldtick.signal.calibration.FitKept
import app.fieldtick.signal.calibration.FitWarning
import app.fieldtick.signal.calibration.PeakNote
import app.fieldtick.signal.calibration.ReferenceSource
import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.spectrum.R
import app.fieldtick.spectrum.countsText
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private fun num(v: Double, digits: Int): String {
    // A residual that rounds to zero must not read "-0.00" (the fit passes exactly through two peaks).
    val scale = Math.pow(10.0, digits.toDouble())
    val clean = if (Math.round(Math.abs(v) * scale) == 0L) 0.0 else v
    return String.format(Locale.getDefault(), "%.${digits}f", clean)
}

/** a0 / a1 / a2 as shown in tables and dialogs. */
/** Medium date + short time; the spaces inside "24. 12. 2025" are no-break so a date never splits across lines. */
private fun stamp(ms: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms)).replace(Regex("(?<=\\d\\.) (?=\\d)"), "\u00A0")

internal fun coefText(c: List<Double>): String =
    // Trailing zero terms (a linear calibration has no a2, a3) are left out; a0 and a1 always show.
    c.withIndex().filter { (i, v) -> i < 2 || c.drop(i).any { it != 0.0 } }.joinToString(", ") { (i, v) -> "a$i = " + if (i >= 2) String.format(Locale.getDefault(), "%.3e", v) else num(v, if (i == 0) 3 else 5) }

@Composable
private fun sourceName(s: ReferenceSource): String = stringResource(
    when (s) {
        ReferenceSource.K40 -> R.string.ec_source_k40
        ReferenceSource.TH232 -> R.string.ec_source_th232
        ReferenceSource.RA226 -> R.string.ec_source_ra226
        ReferenceSource.CS137 -> R.string.ec_source_cs137
        ReferenceSource.AM241 -> R.string.ec_source_am241
        ReferenceSource.BACKGROUND -> R.string.ec_source_background
    },
)

private fun shortName(s: ReferenceSource): String = when (s) {
    ReferenceSource.K40 -> "K-40"
    ReferenceSource.TH232 -> "Th-232"
    ReferenceSource.RA226 -> "Ra-226"
    ReferenceSource.CS137 -> "Cs-137"
    ReferenceSource.AM241 -> "Am-241"
    ReferenceSource.BACKGROUND -> "BG"
}

@Composable
private fun noteText(n: PeakNote): String = stringResource(
    when (n) {
        PeakNote.NOT_FOUND -> R.string.ec_note_not_found
        PeakNote.WEAK -> R.string.ec_note_weak
        PeakNote.ODD_WIDTH -> R.string.ec_note_odd_width
        PeakNote.MANUAL -> R.string.ec_note_manual
        PeakNote.CONFLICT -> R.string.ec_note_conflict
        PeakNote.CROWDED -> R.string.ec_note_crowded
    },
)

/** The energy calibration wizard: sources, measuring, peaks, fit and apply; history on its own page. */
@Composable
fun CalibrationWizardScreen(
    state: CalibrationUiState,
    actions: CalibrationActions,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
) {
    val page = state.page
    val steps = listOf(CalibrationPage.SOURCES, CalibrationPage.MEASURE, CalibrationPage.PEAKS, CalibrationPage.FIT)
    val stepNames = listOf(R.string.ec_step_sources, R.string.ec_step_measure, R.string.ec_step_peaks, R.string.ec_step_fit)
    val idx = steps.indexOf(page)
    val subtitle = if (idx >= 0) stringResource(R.string.ec_step_of, idx + 1, steps.size) + " · " + stringResource(stepNames[idx]) else null
    FtScreenScaffold(
        title = if (page == CalibrationPage.HISTORY) stringResource(R.string.ec_history_title) else stringResource(R.string.ec_title),
        subtitle = subtitle ?: state.deviceLabel,
        onBack = actions::onBack,
        titleMaxLines = 2, // "Energetická kalibrace" no longer ends in "…" on a narrow phone
        contentMaxWidth = 720.dp, // tablets: a centred column instead of rows 600 px apart
        snackbarHost = { FtSnackbarHost(snackbar) },
        actions = {
            if (page == CalibrationPage.SOURCES) {
                FtIconButton(Icons.Rounded.History, stringResource(R.string.ec_history), onClick = { actions.onGoToPage(CalibrationPage.HISTORY) })
            }
        },
    ) { padding ->
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(padding).padding(horizontal = FtSpacing.l, vertical = FtSpacing.s),
            verticalArrangement = Arrangement.spacedBy(FtSpacing.xl),
        ) {
            // A calibration that could not be saved lasts only until FieldTick is closed: say so, with a retry.
            if (state.saveFailed) {
                FtBanner(
                    stringResource(R.string.ec_save_failed_body), tone = FtTone.Error, title = stringResource(R.string.ec_save_failed_title),
                    actionLabel = stringResource(R.string.ec_save_retry), onAction = actions::onRetrySave,
                )
            }
            LinkBanners(state, actions)
            when {
                // Only without a run of its own: a run whose detector dropped out stays on its page (banner above).
                !state.connected && !state.held && page != CalibrationPage.HISTORY -> FtEmptyState(
                    title = stringResource(R.string.ec_connect_title),
                    message = stringResource(if (state.noSpectrometer) R.string.ec_no_spectrometer else R.string.ec_connect_body),
                )
                else -> when (page) {
                    CalibrationPage.SOURCES -> SourcesPage(state, actions)
                    CalibrationPage.MEASURE -> MeasurePage(state, actions)
                    CalibrationPage.PEAKS -> PeaksPage(state, actions)
                    CalibrationPage.FIT -> FitPage(state, actions)
                    CalibrationPage.HISTORY -> HistoryPage(state, actions)
                }
            }
        }
    }
    if (state.confirmPoorApply) {
        FtAlertDialog(
            onDismissRequest = actions::onDismissPoorApply,
            title = { Text(stringResource(R.string.ec_poor_title)) },
            text = { Text(stringResource(R.string.ec_poor_body)) },
            confirmButton = { FtDialogConfirmButton({ actions.onApply(true) }) { Text(stringResource(R.string.ec_apply_anyway)) } },
            dismissButton = { FtDialogDismissButton(actions::onDismissPoorApply) { Text(stringResource(R.string.sp_cancel)) } },
        )
    }
    WriteDialogs(state, actions)
}

/** The run's detector is away, another one is connected, or the run was continued from before FieldTick was closed. */
@Composable
private fun LinkBanners(state: CalibrationUiState, actions: CalibrationActions) {
    val other = state.otherUnit
    when {
        other != null -> FtBanner(
            stringResource(R.string.ec_link_other_body, state.deviceLabel ?: "", other), tone = FtTone.Warn,
            title = stringResource(R.string.ec_link_other_title),
            actionLabel = stringResource(R.string.ec_start_over), onAction = actions::onStartOver,
        )
        state.linkLost -> FtBanner(
            stringResource(R.string.ec_link_lost_body), tone = FtTone.Warn, title = stringResource(R.string.ec_link_lost_title),
        )
    }
    val resumed = state.resumedFromMs
    if (resumed != null && other == null) {
        // No "Start over" while a write is unconfirmed: that is settled first, when the detector is back.
        val canStartOver = state.device.result != WriteResult.UNCONFIRMED
        FtBanner(
            stringResource(R.string.ec_resumed_body, stamp(resumed)),
            actionLabel = if (canStartOver) stringResource(R.string.ec_start_over) else null,
            onAction = if (canStartOver) actions::onStartOver else null, onDismiss = actions::onDismissResumed,
        )
    }
}

// ---- sources ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CurrentCalibrationCard(state: CalibrationUiState, actions: CalibrationActions) {
    val cur = state.current ?: return
    FtSection(header = stringResource(R.string.ec_current_title)) {
        Text(
            if (cur.version == 0) stringResource(R.string.ec_current_detector) else stringResource(R.string.ec_current_app, cur.version),
            style = MaterialTheme.typography.titleMedium,
        )
        if (cur.version != 0 && cur.wallMs != null) {
            Text(
                stringResource(
                    R.string.ec_current_app_detail, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(cur.wallMs)),
                    cur.peaks, num(cur.rmsKeV ?: 0.0, 2),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(coefText(cur.coefficients), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (cur.deviceChanged) FtBanner(stringResource(R.string.ec_current_changed), tone = FtTone.Warn)
        if (cur.version != 0) {
            // A wrapping row, not an overflow menu: "Use the detector's calibration" must always be visible.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s), verticalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
                FtTonalButton(actions::onUndo, enabled = state.canUndo) { Text(stringResource(R.string.ec_undo)) }
                FtSecondaryButton(actions::onUseDetectorCalibration) { Text(stringResource(R.string.ec_use_detector)) }
            }
        }
    }
}

@Composable
private fun SourcesPage(state: CalibrationUiState, actions: CalibrationActions) {
    CurrentCalibrationCard(state, actions)
    if (state.nothingMeasured) FtBanner(stringResource(R.string.ec_sources_nothing_measured), tone = FtTone.Warn)
    Text(stringResource(R.string.ec_sources_intro), style = MaterialTheme.typography.bodyMedium)
    FtRowGroup {
        for (s in state.sources) row { shapes ->
            FtContentRow(
                shapes = shapes,
                modifier = Modifier.clickable(role = Role.Checkbox) { actions.onToggleSource(s.source) },
                leading = { FtCheckbox(checked = s.selected, onCheckedChange = null) },
                supporting = {
                    Column {
                        Text(stringResource(R.string.ec_source_lines, s.source.lines.joinToString(", ") { num(it.energyKeV, 1) }))
                        Text(sourceTimeText(s.source.suggestedMinutes))
                        // Below the text, not beside the title: a trailing chip squeezes long names at large font scales.
                        if (s.captured) FtStatusChip(stringResource(R.string.ec_source_captured), FtTone.Ok, modifier = Modifier.padding(top = FtSpacing.xs))
                    }
                },
                title = { Text(sourceName(s.source)) },
            )
        }
    }
    val any = state.sources.any { it.selected }
    if (!any) FtSupportingText(stringResource(R.string.ec_sources_none))
    FtButtonRow(
        buildList {
            add(FtAction(stringResource(R.string.ec_sources_continue), actions::onContinueToMeasure, FtButtonKind.Filled, enabled = any))
            if (state.capturedAny) add(FtAction(stringResource(R.string.ec_sources_review), { actions.onGoToPage(CalibrationPage.PEAKS) }, FtButtonKind.Tonal))
        },
    )
    DriftSection(state, actions)
}

@Composable
private fun DriftSection(state: CalibrationUiState, actions: CalibrationActions) {
    val d = state.drift
    FtSection(header = stringResource(R.string.ec_drift_title)) {
        Text(stringResource(R.string.ec_drift_body), style = MaterialTheme.typography.bodyMedium)
        when {
            d.noPeak -> FtBanner(stringResource(R.string.ec_drift_none))
            d.measuredKeV != null && d.offsetKeV != null -> {
                Text(
                    stringResource(R.string.ec_drift_result, num(d.measuredKeV, 1), num(d.offsetKeV, 1), num(d.sigmaKeV ?: 0.0, 1)),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (d.drifted) FtBanner(stringResource(R.string.ec_drift_drifted), tone = FtTone.Warn)
                else FtStatusChip(stringResource(R.string.ec_drift_ok), FtTone.Ok)
            }
        }
        if (d.log.isNotEmpty()) {
            Text(stringResource(R.string.ec_drift_log), style = MaterialTheme.typography.labelLarge)
            for ((ms, off) in d.log.take(6)) {
                Text(
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms)) + ": " + num(off, 1) + "\u00A0keV",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        FtButtonRow(listOf(FtAction(stringResource(R.string.ec_drift_button), actions::onDriftCheck, FtButtonKind.Tonal, enabled = !d.checking && state.detectorReady)))
    }
}

// ---- measure ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeasurePage(state: CalibrationUiState, actions: CalibrationActions) {
    val c = state.capture ?: return
    Text(stringResource(R.string.ec_measure_title, sourceName(c.source)), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    Text(stringResource(R.string.ec_measure_of, c.index, c.of), style = MaterialTheme.typography.labelLarge)
    Text(stringResource(R.string.ec_measure_instruction), style = MaterialTheme.typography.bodyMedium)
    c.channelsChangedTo?.let { now ->
        // The detector's spectrum size changed: this capture cannot continue; offer the restart (not a silent stall).
        FtBanner(
            stringResource(R.string.ec_measure_channels_changed, c.channels, now) +
                if (c.earlierCaptures > 0) " " + stringResource(R.string.ec_measure_channels_changed_earlier) else "",
            tone = FtTone.Error, title = stringResource(R.string.ec_measure_channels_changed_title),
            actionLabel = stringResource(R.string.ec_measure_restart), onAction = actions::onRestartCapture,
        )
        return
    }
    if (c.running) {
        FtProgressBar(progress = { c.fraction })
        // Wraps instead of running the three values together at large font scales.
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FtSpacing.l), verticalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
            Stat(stringResource(R.string.ec_measure_time), formatDuration(c.elapsedS))
            Stat(stringResource(R.string.ec_measure_counts), countsText(c.totalCounts.toDouble()))
            Stat(stringResource(R.string.ec_measure_window, num(c.source.anchorKeV, 1)).replace("\u00A0", " "), countsText(c.windowCounts.toDouble()))
        }
        if (c.paused) FtSupportingText(stringResource(R.string.ec_measure_paused))
        if (c.restarted) FtBanner(stringResource(R.string.ec_measure_restarted), tone = FtTone.Warn)
        if (c.ready) FtBanner(stringResource(R.string.ec_measure_ready, num(c.source.anchorKeV, 1)), tone = FtTone.Ok)
        else FtSupportingText(stringResource(R.string.ec_measure_waiting, num(c.source.anchorKeV, 1), c.source.suggestedMinutes))
    }
    FtButtonRow(
        buildList {
            if (c.running) add(FtAction(stringResource(R.string.ec_measure_stop), actions::onStopCapture, FtButtonKind.Filled))
            else {
                add(FtAction(stringResource(R.string.ec_measure_start), actions::onStartCapture, FtButtonKind.Filled, enabled = state.detectorReady))
                add(FtAction(stringResource(R.string.ec_measure_skip), actions::onSkipSource, FtButtonKind.Outlined))
            }
        },
    )
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleMedium)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun formatDuration(s: Double): String {
    val t = s.toLong()
    return if (t >= 3600) String.format(Locale.getDefault(), "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60)
    else String.format(Locale.getDefault(), "%d:%02d", t / 60, t % 60)
}

// ---- peaks -----------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceChips(state: CalibrationUiState, actions: CalibrationActions, withAll: Boolean) {
    if (state.chartSources.size < 2 && !withAll) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
        if (withAll) FtFilterChip(state.chartSource == null, { actions.onChartSource(null) }, label = { Text(stringResource(R.string.ec_chart_all)) })
        for (s in state.chartSources) FtFilterChip(state.chartSource == s, { actions.onChartSource(s) }, label = { Text(shortName(s)) })
    }
}

/** Colour key of the chart: the dashed old-calibration lines and the solid new ones. */
@Composable
private fun CalibrationLegend() {
    FtLegend(
        listOf(
            FtLegendItem(stringResource(R.string.ec_legend_old), MaterialTheme.colorScheme.outline, RoundedCornerShape(2.dp)),
            FtLegendItem(stringResource(R.string.ec_legend_new), MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)),
        ),
    )
}

@Composable
private fun PeaksPage(state: CalibrationUiState, actions: CalibrationActions) {
    Text(stringResource(R.string.ec_peaks_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    Text(stringResource(R.string.ec_peaks_intro), style = MaterialTheme.typography.bodyMedium)
    SourceChips(state, actions, withAll = false)
    state.chartCounts?.let { counts ->
        val markers = buildList {
            for (p in state.peaks) {
                if (state.chartSource != null && p.source != state.chartSource) continue
                p.expectedChannel?.let { add(ChartMarker(it, dashed = true)) }
                p.channel?.let { add(ChartMarker(it, dashed = false, selected = p.energyKeV == state.selectedPeak)) }
            }
        }
        CalibrationChart(
            counts, markers, stringResource(R.string.ec_chart_desc), onTapChannel = if (state.selectedPeak != null) actions::onPlacePeak else null,
            calibration = EnergyCalibration.fromStored(state.oldCoefficients),
        )
        CalibrationLegend()
    }
    FtRowGroup {
        for (p in state.peaks) row { shapes ->
            FtContentRow(
                shapes = shapes,
                modifier = Modifier.clickable { actions.onSelectPeak(p.energyKeV) },
                supporting = {
                    Column {
                        if (p.channel != null) Text(stringResource(R.string.ec_peak_found, num(p.channel, 1), num(p.channelSigma ?: 0.0, 2), num(p.significance ?: 0.0, 0)))
                        else Text(stringResource(R.string.ec_peak_not_found))
                        p.expectedChannel?.let { Text(stringResource(R.string.ec_peak_expected, num(it, 0))) }
                        p.note?.takeIf { it != PeakNote.NOT_FOUND }?.let { Text(noteText(it), color = MaterialTheme.colorScheme.tertiary) }
                        if (p.energyKeV == state.selectedPeak && p.manual) {
                            FtSecondaryButton({ actions.onResetPeak(p.energyKeV) }) { Text(stringResource(R.string.ec_peak_reset)) }
                        }
                    }
                },
                trailing = {
                    FtSwitch(
                        checked = p.enabled, onCheckedChange = { actions.onTogglePeak(p.energyKeV, it) }, enabled = p.channel != null,
                    )
                },
                title = {
                    Text(
                        stringResource(R.string.ec_peak_title, p.nuclide, num(p.energyKeV, 1)),
                        fontWeight = if (p.energyKeV == state.selectedPeak) FontWeight.Bold else null,
                    )
                },
            )
        }
    }
    Text(pluralStringResource(R.plurals.ec_peaks_selected, state.selectedCount, state.selectedCount), style = MaterialTheme.typography.labelLarge)
    if (state.selectedCount < 1) FtSupportingText(stringResource(R.string.ec_fit_need_more))
    FtButtonRow(
        listOf(
            FtAction(stringResource(R.string.ec_peaks_next), { actions.onGoToPage(CalibrationPage.FIT) }, FtButtonKind.Filled, enabled = state.selectedCount >= 1),
            FtAction(stringResource(R.string.ec_step_measure), { actions.onGoToPage(CalibrationPage.SOURCES) }, FtButtonKind.Outlined),
        ),
    )
}

// ---- fit and apply ---------------------------------------------------------------------------------------

@Composable
private fun warningText(w: FitWarning): String = stringResource(
    when (w) {
        FitWarning.FEW_POINTS -> R.string.ec_warn_few_points
        FitWarning.NARROW_RANGE -> R.string.ec_warn_narrow_range
        FitWarning.LARGE_RESIDUAL -> R.string.ec_warn_large_residual
        FitWarning.HIGH_CHI2 -> R.string.ec_warn_high_chi2
        FitWarning.NOT_MONOTONIC -> R.string.ec_warn_not_monotonic
        FitWarning.IMPLAUSIBLE_OFFSET -> R.string.ec_warn_offset
    },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FitPage(state: CalibrationUiState, actions: CalibrationActions) {
    Text(stringResource(R.string.ec_fit_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    FlowRow(
        verticalArrangement = Arrangement.spacedBy(FtSpacing.s), horizontalArrangement = Arrangement.spacedBy(FtSpacing.s),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.ec_degree_label), style = MaterialTheme.typography.labelLarge)
        FtFilterChip(state.degree == FitDegree.LINEAR, { actions.onDegree(FitDegree.LINEAR) }, label = { Text(stringResource(R.string.ec_degree_linear)) })
        FtFilterChip(
            state.degree == FitDegree.QUADRATIC, { actions.onDegree(FitDegree.QUADRATIC) },
            enabled = state.canQuadratic, label = { Text(stringResource(R.string.ec_degree_quadratic)) },
        )
    }
    if (!state.canQuadratic) FtSupportingText(stringResource(R.string.ec_degree_quadratic_hint))
    val fit = state.fit
    if (fit == null) {
        FtBanner(stringResource(R.string.ec_fit_need_more), tone = FtTone.Warn)
        FtButtonRow(listOf(FtAction(stringResource(R.string.ec_step_peaks), { actions.onGoToPage(CalibrationPage.PEAKS) }, FtButtonKind.Tonal)))
        return
    }
    FtBannerStack {
        for (w in fit.warnings) FtBanner(warningText(w), tone = if (w == FitWarning.NOT_MONOTONIC) FtTone.Error else FtTone.Warn)
        val sigmaA0 = fit.sigma.firstOrNull() ?: 0.0
        if (fit.largeOffsetShift) {
            val shift = (fit.coefficients.firstOrNull() ?: 0.0) - (state.oldCoefficients.firstOrNull() ?: 0.0)
            FtBanner(stringResource(R.string.ec_warn_offset_shift, num(shift, 1), num(sigmaA0, 1)), tone = FtTone.Warn)
        }
        if (fit.uncertainOffset) FtBanner(stringResource(R.string.ec_warn_offset_uncertain, num(sigmaA0, 1)), tone = FtTone.Warn)
    }
    if (fit.warnings.isEmpty() && !fit.largeOffsetShift && !fit.uncertainOffset) FtStatusChip(stringResource(R.string.ec_fit_good), FtTone.Ok)
    // Which part of the current calibration the peaks did not touch (and why).
    when (fit.kept) {
        FitKept.GAIN_ONLY -> FtBanner(stringResource(R.string.ec_fit_kept_gain), tone = FtTone.Neutral)
        FitKept.CURVATURE -> FtBanner(stringResource(R.string.ec_fit_kept_curve), tone = FtTone.Neutral)
        FitKept.NOTHING -> Unit
    }
    FtSection {
        val names = listOf(R.string.ec_coef_a0, R.string.ec_coef_a1, R.string.ec_coef_a2, R.string.ec_coef_a3)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
            Text("", Modifier.weight(0.8f))
            Text(stringResource(R.string.ec_col_current), Modifier.weight(1.1f), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End)
            Text(stringResource(R.string.ec_col_new), Modifier.weight(1.3f), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End)
        }
        val cubicOld = state.oldCoefficients.getOrElse(3) { 0.0 } != 0.0
        val count = if (cubicOld) 4 else if (fit.degree == FitDegree.QUADRATIC || state.oldCoefficients.getOrElse(2) { 0.0 } != 0.0) 3 else 2
        for (i in 0 until count) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FtSpacing.s), verticalAlignment = Alignment.Top) {
                Text(stringResource(names[i]), Modifier.weight(0.8f), style = MaterialTheme.typography.bodySmall)
                Text(coefValue(i, state.oldCoefficients.getOrElse(i) { 0.0 }), Modifier.weight(1.1f), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End, softWrap = false)
                Column(Modifier.weight(1.3f), horizontalAlignment = Alignment.End) {
                    Text(coefValue(i, fit.coefficients.getOrElse(i) { 0.0 }), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, softWrap = false)
                    // A kept (not fitted) term has no uncertainty: "± 0" would suggest a measured, perfect value.
                    val sigma = fit.sigma.getOrElse(i) { 0.0 }
                    if (sigma > 0.0) Text(
                        "± " + coefValue(i, sigma), style = MaterialTheme.typography.labelSmall, softWrap = false,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.ec_fit_quality, if (fit.reducedChi2.isFinite()) num(fit.reducedChi2, 2) else "–", num(fit.rmsKeV, 2), fit.ndf),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            // χ² and the residual are jargon: one short explanation each.
            FtInfoButton(stringResource(R.string.ec_info_chi2_title), stringResource(R.string.ec_info_chi2_body))
        }
    }
    FtSection(header = stringResource(R.string.ec_residuals)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.ec_residuals_caption),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            FtInfoButton(stringResource(R.string.ec_info_residual_title), stringResource(R.string.ec_info_residual_body))
        }
        for (r in fit.residuals) {
            Column {
                Text(num(r.energyKeV, 1) + "\u00A0keV · " + r.label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                Text(
                    stringResource(R.string.ec_resid_row, num(r.channel, 1), num(r.residualKeV, 2), num(r.sigmas, 1)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    // A cubic detector calibration (KC761): say plainly what happens to its a3.
    if (state.cubicDetector && fit.degree == FitDegree.QUADRATIC) FtBanner(stringResource(R.string.ec_cubic_note), tone = FtTone.Neutral)
    state.chartCounts?.let { counts ->
        Text(stringResource(R.string.ec_preview_title), style = MaterialTheme.typography.titleMedium)
        SourceChips(state, actions, withAll = true)
        // The table's coefficients are in the detector's (stored) convention; markers need the channel-centre form.
        val newCal = EnergyCalibration.fromStored(fit.coefficients)
        val markers = buildList {
            for (p in state.peaks.filter { it.enabled && (state.chartSource == null || it.source == state.chartSource) }) {
                p.expectedChannel?.let { add(ChartMarker(it, dashed = true)) }
                newCal.channel(p.energyKeV)?.let { add(ChartMarker(it, dashed = false)) }
            }
        }
        CalibrationChart(counts, markers, stringResource(R.string.ec_chart_desc), calibration = newCal)
        CalibrationLegend()
    }
    FtSection(header = stringResource(R.string.ec_apply_title)) {
        Text(stringResource(R.string.ec_apply_app_body), style = MaterialTheme.typography.bodyMedium)
        FtButtonRow(listOf(FtAction(stringResource(R.string.ec_apply_app), { actions.onApply(false) }, FtButtonKind.Filled, enabled = !fit.blocked && !state.busy)))
    }
    DeviceWriteSection(state, actions)
}

private fun coefValue(i: Int, v: Double): String = if (i >= 2) String.format(Locale.getDefault(), "%.2e", v) else num(v, if (i == 0) 2 else 5)

// ---- writing to the detector -----------------------------------------------------------------------------

@Composable
private fun DeviceWriteSection(state: CalibrationUiState, actions: CalibrationActions) {
    val d = state.device
    FtSection(header = stringResource(R.string.ec_device_title)) {
        if (!d.supported) {
            Text(stringResource(R.string.ec_device_unsupported), style = MaterialTheme.typography.bodyMedium)
            return@FtSection
        }
        Text(stringResource(R.string.ec_device_body), style = MaterialTheme.typography.bodyMedium)
        d.problem?.let { p ->
            FtBanner(
                stringResource(
                    when (p) {
                        WriteProblem.NOT_SUPPORTED -> R.string.ec_device_unsupported
                        WriteProblem.UNIT_UNKNOWN -> R.string.ec_device_problem_unit
                        WriteProblem.NO_BACKUP -> R.string.ec_device_problem_backup
                        WriteProblem.DEGREE_UNSUPPORTED -> R.string.ec_device_problem_degree
                        WriteProblem.INVALID -> R.string.ec_device_problem_invalid
                        WriteProblem.POOR_FIT -> R.string.ec_device_problem_fit
                        WriteProblem.DISCONNECTED -> R.string.ec_device_problem_disconnected
                    },
                ),
                tone = FtTone.Warn,
            )
        }
        d.original?.let { Text(stringResource(R.string.ec_device_original, coefText(it)), style = MaterialTheme.typography.bodySmall) }
        d.result?.let { r ->
            if (r == WriteResult.UNCONFIRMED) {
                // The detector may or may not hold the new values: not dismissible, checked again when it is back.
                FtBanner(
                    stringResource(R.string.ec_result_unconfirmed), tone = FtTone.Error, title = stringResource(R.string.ec_result_unconfirmed_title),
                    actionLabel = if (state.detectorReady && !d.busy) stringResource(R.string.ec_result_check) else null,
                    onAction = if (state.detectorReady && !d.busy) actions::onCheckWrite else null,
                )
            } else {
                FtBanner(
                    stringResource(
                        when (r) {
                            WriteResult.WRITTEN -> R.string.ec_result_written
                            WriteResult.RESTORED -> R.string.ec_result_restored
                            WriteResult.FAILED -> R.string.ec_result_failed
                            WriteResult.MISMATCH -> R.string.ec_result_mismatch
                            WriteResult.UNCONFIRMED -> R.string.ec_result_unconfirmed
                        },
                    ),
                    tone = if (r == WriteResult.WRITTEN || r == WriteResult.RESTORED) FtTone.Ok else FtTone.Error,
                    onDismiss = actions::onClearResult,
                )
            }
        }
        val unconfirmed = d.result == WriteResult.UNCONFIRMED
        FtButtonRow(
            buildList {
                add(FtAction(stringResource(R.string.ec_device_button), actions::onAskWrite, FtButtonKind.Tonal, enabled = state.fit != null && d.problem == null && !d.busy && state.fit?.blocked != true && !unconfirmed))
                if (d.original != null) add(FtAction(stringResource(R.string.ec_device_restore), actions::onAskRestore, FtButtonKind.Outlined, enabled = !d.busy && !unconfirmed && state.detectorReady))
            },
        )
        if (d.busy) FtProgressBar()
    }
}

@Composable
private fun WriteDialogs(state: CalibrationUiState, actions: CalibrationActions) {
    val d = state.device
    when (d.dialog) {
        WriteDialog.WRITE -> {
            var understood by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(Unit) { understood = false }
            FtAlertDialog(
                onDismissRequest = actions::onDismissWriteDialog,
                title = { Text(stringResource(R.string.ec_write_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(FtSpacing.m)) {
                        Text(stringResource(R.string.ec_write_body, coefText(d.deviceCoefficients ?: state.oldCoefficients), coefText(state.fit?.coefficients.orEmpty())))
                        Row(Modifier.clickable(role = Role.Checkbox) { understood = !understood }, verticalAlignment = Alignment.CenterVertically) {
                            FtCheckbox(checked = understood, onCheckedChange = null)
                            Text(stringResource(R.string.ec_write_understand), Modifier.padding(start = FtSpacing.s))
                        }
                    }
                },
                confirmButton = { FtDialogConfirmButton(actions::onConfirmWrite, enabled = understood) { Text(stringResource(R.string.ec_write_confirm)) } },
                dismissButton = { FtDialogDismissButton(actions::onDismissWriteDialog) { Text(stringResource(R.string.sp_cancel)) } },
            )
        }
        WriteDialog.RESTORE -> FtAlertDialog(
            onDismissRequest = actions::onDismissWriteDialog,
            title = { Text(stringResource(R.string.ec_restore_title)) },
            text = { Text(stringResource(R.string.ec_restore_body, coefText(d.original.orEmpty()))) },
            confirmButton = { FtDialogConfirmButton(actions::onConfirmRestore) { Text(stringResource(R.string.ec_restore_confirm)) } },
            dismissButton = { FtDialogDismissButton(actions::onDismissWriteDialog) { Text(stringResource(R.string.sp_cancel)) } },
        )
        null -> Unit
    }
}

// ---- history ---------------------------------------------------------------------------------------------

@Composable
private fun HistoryPage(state: CalibrationUiState, actions: CalibrationActions) {
    if (state.history.isEmpty()) {
        Text(stringResource(R.string.ec_history_empty), style = MaterialTheme.typography.bodyMedium)
    } else {
        FtRowGroup {
            for (h in state.history.reversed()) row { shapes ->
                FtContentRow(
                    shapes = shapes,
                    supporting = {
                        Column {
                            Text(
                                stringResource(
                                    R.string.ec_history_detail, stamp(h.wallMs),
                                    stringResource(
                                        when (h.origin) {
                                            HistoryOrigin.APP -> R.string.ec_origin_app
                                            HistoryOrigin.DEVICE_WRITE -> R.string.ec_origin_device_write
                                            HistoryOrigin.DEVICE_RESTORE -> R.string.ec_origin_device_restore
                                        },
                                    ),
                                ),
                            )
                            if (h.peaks > 0) Text(stringResource(R.string.ec_history_peaks, h.peaks, num(h.rmsKeV, 2)))
                            Text(coefText(h.coefficients), style = MaterialTheme.typography.bodySmall)
                            // Below the text, not beside it: next to the badge the date wrapped one word per line.
                            if (h.active) FtStatusChip(stringResource(R.string.ec_history_active), FtTone.Ok, Modifier.padding(top = FtSpacing.s))
                            else if (h.origin == HistoryOrigin.APP) FtTonalButton({ actions.onReactivate(h.id) }, Modifier.padding(top = FtSpacing.s)) { Text(stringResource(R.string.ec_history_use)) }
                        }
                    },
                    title = { Text(stringResource(R.string.ec_history_row, h.version)) },
                )
            }
        }
    }
    state.device.original?.let { Text(stringResource(R.string.ec_device_original, coefText(it)), style = MaterialTheme.typography.bodySmall) }
}

/** "Measure for at least 30 min" / "12 h": whole hours from two hours up (720 min reads as 12 h). */
@Composable
internal fun sourceTimeText(minutes: Int): String =
    if (minutes >= 120 && minutes % 60 == 0) stringResource(R.string.ec_source_time_hours, minutes / 60)
    else stringResource(R.string.ec_source_time, minutes)
