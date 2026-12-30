@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.audiopulse.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fieldtick.audiopulse.FeedbackAction
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.Polarity
import app.fieldtick.audiopulse.ScopeSnapshot
import app.fieldtick.audiopulse.ThresholdCalibrator
import app.fieldtick.audiopulse.TubePresets
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtRadioButton
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.settings.components.ChoiceRow
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.settings.components.NoticeTextButton
import app.fieldtick.settings.components.NumberInputDialog
import app.fieldtick.designsystem.FtRowIcon
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.SliderRow
import app.fieldtick.settings.components.ValueRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import app.fieldtick.designsystem.FtTonalButton

/**
 * Setup of the audio input: pick the input, say what is connected, watch the waveform against the
 * threshold, calibrate the threshold on the background, pick the tube (or a custom factor) and, in
 * spectrum mode, calibrate energies with two known peaks. Stateless.
 */
@Composable
fun AudioPulseSetupScreen(state: AudioPulseSetupUiState, actions: AudioPulseSetupActions) {
    var editFactor by rememberSaveable { mutableStateOf(false) }
    var editSensitivity by rememberSaveable { mutableStateOf(false) }
    var editPeakEnergy by rememberSaveable { mutableIntStateOf(0) }
    var activePeak by rememberSaveable { mutableIntStateOf(1) }

    SettingsScaffold(title = stringResource(R.string.ap_title), subtitle = stringResource(R.string.ap_subtitle), onBack = actions::back) {
        // ---- blockers and warnings first
        if (state.permission != MicPermission.GRANTED) block("perm", topPadding = false) {
            NoticeCard(
                NoticeKind.WARNING, stringResource(R.string.ap_perm_title),
                body = stringResource(if (state.permission == MicPermission.DENIED) R.string.ap_perm_denied_body else R.string.ap_perm_body),
                icon = Icons.Rounded.Mic,
                actions = { FtPrimaryButton(onClick = actions::requestPermission) { Text(stringResource(R.string.ap_perm_allow)) } },
            )
        }
        feedbackNotice(state)?.let { (kind, title, body) ->
            block("feedback") {
                NoticeCard(kind, stringResource(title), body = stringResource(body), actions = {
                    NoticeTextButton(onClick = actions::openTickSettings) { Text(stringResource(R.string.ap_tick_settings)) }
                })
            }
        }
        if (state.monitoring && state.live.silent) block("silent") {
            NoticeCard(NoticeKind.ERROR, stringResource(R.string.ap_silent_title), body = stringResource(R.string.ap_silent_body))
        }

        // ---- input
        group("input", header = { stringResource(R.string.ap_input_header) }, footer = { stringResource(R.string.ap_input_footer) }) {
            if (state.inputs.isEmpty()) row { s -> ContentRow(s) { Text(stringResource(R.string.ap_input_none)) } }
            for (input in state.inputs) row { s ->
                val selected = input.id == state.selectedInputId
                NavRow(
                    s, title = input.name, onClick = { actions.selectInput(input.id) },
                    summary = listOfNotNull(stringResource(kindLabel(input.kind)).takeIf { it != input.name }, input.rates).joinToString(" · ").ifEmpty { null },
                    leading = { FtRowIcon(kindIcon(input.kind)) },
                    trailing = {
                        Icon(
                            if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, contentDescription = null,
                            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    showChevron = false,
                )
            }
        }

        // ---- mode
        group("mode", header = { stringResource(R.string.ap_mode_header) }) {
            row { s ->
                ChoiceRow(
                    s, stringResource(R.string.ap_mode), InputMode.entries, state.mode, actions::setMode,
                    label = { stringResource(modeLabel(it)) },
                    summary = stringResource(modeSummary(state.mode)),
                )
            }
        }

        // ---- live
        block("live") { LiveCard(state, actions) }

        // ---- detection
        group("detection", header = { stringResource(R.string.ap_detection_header) }) {
            if (state.mode != InputMode.ACOUSTIC) row { s ->
                ChoiceRow(
                    s, stringResource(R.string.ap_polarity), listOf(Polarity.AUTO, Polarity.POSITIVE, Polarity.NEGATIVE), state.polarity,
                    actions::setPolarity, label = { stringResource(polarityLabel(it)) },
                    summary = state.live.polarity?.takeIf { state.polarity == Polarity.AUTO && it != Polarity.BOTH }
                        ?.let { stringResource(R.string.ap_polarity_learned, stringResource(polarityLabel(it))) },
                )
            }
            val fixed = state.fixedThreshold
            if (fixed != null) row { s ->
                ValueRow(
                    s, stringResource(R.string.ap_threshold_fixed), stringResource(R.string.ap_threshold_fixed_value, fmt1(dbfs(fixed))),
                    onClick = actions::useAdaptiveThreshold, summary = stringResource(R.string.ap_threshold_adaptive),
                    leading = { FtRowIcon(Icons.Rounded.Tune) },
                )
            } else row { s ->
                val sigmaFormat = stringResource(R.string.ap_threshold_sigma)
                SliderRow(
                    s, stringResource(R.string.ap_threshold), state.thresholdSigma.toFloat(), 3f..20f,
                    onValueChangeFinished = { actions.setThresholdSigma(it.toDouble()) },
                    valueLabel = { sigmaFormat.replace("%1\$s", fmt1(it.toDouble())) },
                    steps = 33, summary = stringResource(R.string.ap_threshold_summary),
                )
            }
            row { s -> CalibrateRow(s, state, actions) }
        }
        state.calibration?.takeIf { state.calibrationProgress == null }?.let { r ->
            block("calresult") { CalibrationResultCard(r, actions) }
        }

        // ---- conversion (counting modes)
        if (state.mode != InputMode.PULSE_HEIGHT_SPECTRUM) {
            group("tube", header = { stringResource(R.string.ap_conversion_header) }, footer = { stringResource(R.string.ap_conversion_footer) }) {
                for (t in TubePresets.ALL) row { s ->
                    val selected = state.tubeId == t.id
                    NavRow(
                        s, title = t.name, onClick = { actions.selectTube(t.id) },
                        summary = stringResource(R.string.ap_tube_factor, fmt0(t.calibration.cpmPerMicroSvH)),
                        trailing = { SelectedMark(selected) }, showChevron = false,
                    )
                }
                row { s ->
                    ValueRow(
                        s, stringResource(R.string.ap_tube_custom),
                        stringResource(R.string.ap_tube_factor, fmt0(state.customCpmPerMicroSvH)),
                        onClick = { actions.selectTube(null); editFactor = true },
                        leading = { SelectedMark(state.tubeId == null) },
                    )
                }
            }
        } else {
            group("sensitivity", header = { stringResource(R.string.ap_conversion_header) }) {
                row { s ->
                    val v = state.scintillatorSensitivity
                    ValueRow(
                        s, stringResource(R.string.ap_sensitivity),
                        v?.let { stringResource(R.string.ap_sensitivity_value, fmt1(it)) } ?: stringResource(R.string.ap_sensitivity_unset),
                        onClick = { editSensitivity = true }, summary = stringResource(R.string.ap_sensitivity_summary),
                        error = if (v == null) stringResource(R.string.ap_sensitivity_required) else null,
                    )
                }
            }
            block("pha") { PhaCard(state.pha, activePeak, onActivePeak = { activePeak = it }, actions, onEditEnergy = { editPeakEnergy = it }) }
        }

        block("safety") {
            Text(
                stringResource(R.string.ap_safety), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }

    if (editFactor) NumberInputDialog(
        title = stringResource(R.string.ap_tube_custom), initial = fmt0(state.customCpmPerMicroSvH), unit = "CPM / μSv/h",
        parse = { it.replace(',', '.').toDoubleOrNull() }, validate = { if (it in 1.0..100_000.0) null else "1–100000" },
        onConfirm = actions::setCustomFactor, onDismiss = { editFactor = false },
    )
    if (editSensitivity) NumberInputDialog(
        title = stringResource(R.string.ap_sensitivity), initial = state.scintillatorSensitivity?.let { fmt1(it) } ?: "", unit = "cps / μSv/h",
        parse = { it.replace(',', '.').toDoubleOrNull() }, validate = { if (it > 0 && it <= 1_000_000) null else "> 0" },
        onConfirm = actions::setScintillatorSensitivity, onDismiss = { editSensitivity = false },
        supporting = stringResource(R.string.ap_sensitivity_summary),
    )
    if (editPeakEnergy != 0) {
        val peak = if (editPeakEnergy == 1) state.pha.peak1 else state.pha.peak2
        NumberInputDialog(
            title = stringResource(R.string.ap_pha_peak, editPeakEnergy, peak.label), initial = fmt1(peak.energyKeV), unit = "keV",
            parse = { it.replace(',', '.').toDoubleOrNull() }, validate = { if (it in 1.0..10_000.0) null else "1–10000" },
            onConfirm = { actions.setPeakEnergy(editPeakEnergy, it) }, onDismiss = { editPeakEnergy = 0 },
        )
    }
}

private fun feedbackNotice(state: AudioPulseSetupUiState): Triple<NoticeKind, Int, Int>? = when {
    state.live.feedbackDetected -> Triple(NoticeKind.ERROR, R.string.ap_feedback_detected_title, R.string.ap_feedback_detected_body)
    state.feedbackAction == FeedbackAction.MUTE_TICKS -> Triple(NoticeKind.WARNING, R.string.ap_feedback_mute_title, R.string.ap_feedback_mute_body)
    state.feedbackAction == FeedbackAction.WARN -> Triple(NoticeKind.INFO, R.string.ap_feedback_warn_title, R.string.ap_feedback_warn_body)
    else -> null
}

@Composable
private fun SelectedMark(selected: Boolean) = Icon(
    if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, contentDescription = null,
    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
)

// ---------------------------------------------------------------------------------------------
// Live card: waveform with threshold, level meter, rate
// ---------------------------------------------------------------------------------------------

@Composable
private fun LiveCard(state: AudioPulseSetupUiState, actions: AudioPulseSetupActions) {
    val glove = LocalGloveMode.current
    val live = state.live
    Card(
        modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.ap_live_header), style = MaterialTheme.typography.titleMedium)
                    Text(
                        live.cps?.let { stringResource(R.string.ap_live_cps, fmt2(it)) } ?: stringResource(R.string.ap_live_rate_none),
                        style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary, maxLines = 1,
                    )
                    live.cps?.let {
                        Text(
                            stringResource(R.string.ap_live_err, fmt0(live.cpsErrPct ?: 100.0)),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (state.monitoring) {
                    FtTonalButton(onClick = actions::stopMonitoring, modifier = Modifier.heightIn(min = if (glove) 56.dp else 40.dp)) {
                        Icon(Icons.Rounded.Stop, contentDescription = null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ap_live_stop))
                    }
                } else {
                    FtPrimaryButton(
                        onClick = actions::startMonitoring, enabled = state.permission == MicPermission.GRANTED && state.selectedInputId != null,
                        modifier = Modifier.heightIn(min = if (glove) 56.dp else 40.dp),
                    ) { Icon(Icons.Rounded.GraphicEq, contentDescription = null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ap_live_start)) }
                }
            }
            Spacer(Modifier.height(12.dp))
            val scope = live.scope
            if (!state.monitoring || scope == null) {
                Text(stringResource(R.string.ap_live_idle), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val thrLabel = stringResource(R.string.ap_live_threshold)
                val cd = stringResource(R.string.ap_live_waveform_cd)
                Row(Modifier.fillMaxWidth().height(if (glove) 160.dp else 132.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Waveform(scope, Modifier.weight(2.2f).fillMaxWidth().height(if (glove) 160.dp else 132.dp).semantics { contentDescription = cd })
                    LastPulse(scope, Modifier.weight(1f).height(if (glove) 160.dp else 132.dp))
                }
                Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Text("— $thrLabel", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.weight(2.2f))
                    Text(stringResource(R.string.ap_live_last_pulse), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                LevelMeter(live.rmsDbfs, live.peakDbfs, live.clipping)
                Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Text(
                        stringResource(R.string.ap_live_level, fmt0(live.rmsDbfs ?: -120.0), fmt0(live.peakDbfs ?: -120.0)),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                    )
                    live.sampleRate?.let { Text(stringResource(R.string.ap_live_rate_hz, it), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                if (live.clipping) Text(stringResource(R.string.ap_clipping), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** Min/max overview of the last two seconds with the threshold line(s). */
@Composable
private fun Waveform(scope: ScopeSnapshot, modifier: Modifier) {
    val wave = MaterialTheme.colorScheme.primary
    val thr = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier) {
        val peak = max(scope.overviewMax.maxOrNull() ?: 0f, -(scope.overviewMin.minOrNull() ?: 0f))
        val range = max(peak, if (scope.threshold.isNaN()) 0f else scope.threshold * 1.6f).coerceAtLeast(1e-4f) * 1.1f
        val sc = Scale(range, scope.threshold)
        drawBackgroundGrid(grid)
        val n = scope.overviewMax.size
        val w = size.width / n
        for (i in 0 until n) {
            val top = y(scope.overviewMax[i], sc)
            val bottom = y(scope.overviewMin[i], sc)
            drawLine(wave, Offset(i * w + w / 2, top), Offset(i * w + w / 2, max(bottom, top + 1f)), strokeWidth = max(1f, w * 0.8f))
        }
        drawThreshold(scope, sc, thr)
    }
}

/** The last counted pulse at full resolution, threshold drawn in the same scale. */
@Composable
private fun LastPulse(scope: ScopeSnapshot, modifier: Modifier) {
    val wave = MaterialTheme.colorScheme.secondary
    val thr = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val bg = MaterialTheme.colorScheme.surfaceContainer
    Canvas(modifier) {
        drawRect(bg)
        drawBackgroundGrid(grid)
        val p = scope.pulse
        if (p.isEmpty()) return@Canvas
        val range = max(p.maxOf { abs(it) }, if (scope.threshold.isNaN()) 0f else scope.threshold).coerceAtLeast(1e-4f) * 1.15f
        val sc = Scale(range, scope.threshold)
        val dx = size.width / (p.size - 1).coerceAtLeast(1)
        for (i in 1 until p.size) drawLine(wave, Offset((i - 1) * dx, y(p[i - 1], sc)), Offset(i * dx, y(p[i], sc)), strokeWidth = 2.dp.toPx())
        drawThreshold(scope, sc, thr)
    }
}

/**
 * Signed logarithmic scale: pulses tens of dB above the threshold and the noise floor below it are
 * both visible (a linear scale squeezes the threshold onto the zero line). [ref] = a quarter of the
 * threshold maps the noise into the lowest part of each half.
 */
private class Scale(val range: Float, threshold: Float) {
    val ref = (if (threshold.isNaN() || threshold <= 0f) range / 100 else threshold / 4).coerceAtLeast(1e-6f)
    private val top = log10(1 + range / ref)
    fun frac(v: Float): Float = (if (v >= 0) 1 else -1) * log10(1 + abs(v) / ref) / top
}

private fun DrawScope.y(v: Float, scale: Scale) = size.height / 2 - scale.frac(v) * size.height / 2

private fun DrawScope.drawBackgroundGrid(c: Color) {
    drawLine(c, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 1f)
}

private fun DrawScope.drawThreshold(scope: ScopeSnapshot, range: Scale, c: Color) {
    if (scope.threshold.isNaN()) return
    val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 6f))
    val levels = when (scope.polarity) {
        Polarity.POSITIVE -> listOf(scope.threshold)
        Polarity.NEGATIVE -> listOf(-scope.threshold)
        else -> listOf(scope.threshold, -scope.threshold)
    }
    for (t in levels) drawLine(c, Offset(0f, y(t, range)), Offset(size.width, y(t, range)), strokeWidth = 2.dp.toPx(), pathEffect = dash)
}

/** Horizontal meter −60…0 dBFS: RMS bar, peak tick, red when clipping. */
@Composable
private fun LevelMeter(rmsDbfs: Double?, peakDbfs: Double?, clipping: Boolean) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val bar = if (clipping) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val tick = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.fillMaxWidth().height(10.dp)) {
        fun x(db: Double) = ((db + 60) / 60).coerceIn(0.0, 1.0).toFloat() * size.width
        drawRoundRect(track, cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2))
        rmsDbfs?.let { drawRoundRect(bar, size = Size(x(it), size.height), cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2)) }
        peakDbfs?.let { val px = x(it); drawLine(tick, Offset(px, 0f), Offset(px, size.height), strokeWidth = 2.dp.toPx()) }
    }
}

// ---------------------------------------------------------------------------------------------
// Calibration
// ---------------------------------------------------------------------------------------------

@Composable
private fun CalibrateRow(shapes: androidx.compose.material3.ListItemShapes, state: AudioPulseSetupUiState, actions: AudioPulseSetupActions) {
    val progress = state.calibrationProgress
    ContentRow(
        shapes,
        leading = { FtRowIcon(Icons.Rounded.Tune) },
        supporting = {
            Column {
                if (progress == null) Text(stringResource(R.string.ap_calibrate_summary))
                else {
                    Text(stringResource(R.string.ap_calibrate_running, (progress * 100).roundToInt()))
                    Spacer(Modifier.height(8.dp))
                    LinearWavyProgressIndicator(progress = { progress.toFloat() }, modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(8.dp))
                if (progress == null) FtSecondaryButton(onClick = actions::calibrateThreshold, enabled = state.monitoring) { Text(stringResource(R.string.ap_calibrate)) }
                else FtTonalButton(onClick = actions::cancelCalibration) { Text(stringResource(R.string.ap_cancel)) }
            }
        },
    ) { Text(stringResource(R.string.ap_calibrate)) }
}

@Composable
private fun CalibrationResultCard(r: ThresholdCalibrator.Result, actions: AudioPulseSetupActions) {
    val (kind, title, body) = when (r.verdict) {
        ThresholdCalibrator.Verdict.GOOD -> Triple(NoticeKind.SUCCESS, stringResource(R.string.ap_cal_good_title), stringResource(R.string.ap_cal_good_body, r.pulses, fmt0(r.marginDb ?: 0.0)))
        ThresholdCalibrator.Verdict.NO_PULSES -> Triple(NoticeKind.INFO, stringResource(R.string.ap_cal_no_pulses_title), stringResource(R.string.ap_cal_no_pulses_body))
        ThresholdCalibrator.Verdict.NOISY -> Triple(NoticeKind.WARNING, stringResource(R.string.ap_cal_noisy_title), stringResource(R.string.ap_cal_noisy_body))
        ThresholdCalibrator.Verdict.CLIPPING -> Triple(NoticeKind.ERROR, stringResource(R.string.ap_cal_clipping_title), stringResource(R.string.ap_cal_clipping_body))
        ThresholdCalibrator.Verdict.SILENT -> Triple(NoticeKind.ERROR, stringResource(R.string.ap_cal_silent_title), stringResource(R.string.ap_cal_silent_body))
    }
    val usable = r.verdict == ThresholdCalibrator.Verdict.GOOD || r.verdict == ThresholdCalibrator.Verdict.NO_PULSES
    NoticeCard(kind, title, body = body + if (usable) "\n" + stringResource(R.string.ap_cal_threshold, fmt1(dbfs(r.threshold))) else "", actions = if (usable) {
        { FtPrimaryButton(onClick = actions::applyCalibratedThreshold) { Text(stringResource(R.string.ap_apply)) } }
    } else null)
}

// ---------------------------------------------------------------------------------------------
// Spectrum (pulse-height mode)
// ---------------------------------------------------------------------------------------------

@Composable
private fun PhaCard(pha: PhaUi, activePeak: Int, onActivePeak: (Int) -> Unit, actions: AudioPulseSetupActions, onEditEnergy: (Int) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.ap_pha_header), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            val counts = pha.counts
            if (counts == null || counts.sum() == 0L) {
                Text(stringResource(R.string.ap_pha_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val cd = stringResource(R.string.ap_pha_cd)
                Spectrum(counts, pha, onTap = { actions.markPeak(activePeak, it) }, modifier = Modifier.fillMaxWidth().height(160.dp).semantics { contentDescription = cd })
                Text(
                    stringResource(R.string.ap_pha_time, fmt0(pha.seconds), fmt1(pha.pileUpPct ?: 0.0)),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            for ((i, p) in listOf(1 to pha.peak1, 2 to pha.peak2)) {
                PeakRow(i, p, active = activePeak == i, onSelect = { onActivePeak(i) }, onEditEnergy = { onEditEnergy(i) })
            }
            pha.calibration?.let { c ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.ap_pha_result, fmt1(c[0]), fmt3(c.getOrElse(1) { 0.0 })), style = MaterialTheme.typography.bodyMedium)
                }
            }
            FlowRow(Modifier.padding(top = 8.dp)) {
                FtTonalButton(onClick = actions::resetSpectrum) { Text(stringResource(R.string.ap_pha_reset)) }
            }
        }
    }
}

@Composable
private fun PeakRow(index: Int, p: PhaPeakUi, active: Boolean, onSelect: () -> Unit, onEditEnergy: () -> Unit) {
    val glove = LocalGloveMode.current
    Row(Modifier.fillMaxWidth().heightIn(min = if (glove) 56.dp else 44.dp), verticalAlignment = Alignment.CenterVertically) {
        FtRadioButton(selected = active, onClick = onSelect)
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.ap_pha_peak, index, p.label), style = MaterialTheme.typography.bodyLarge)
            Text(
                p.channel?.let { stringResource(R.string.ap_pha_peak_value, fmt1(it), fmt1(p.energyKeV)) } ?: stringResource(R.string.ap_pha_peak_unset),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FtTonalButton(onClick = onEditEnergy) { Text("${fmt1(p.energyKeV)} keV") }
    }
}

/** Log-scale histogram; marked peaks as vertical lines; tap marks the active peak. */
@Composable
private fun Spectrum(counts: LongArray, pha: PhaUi, onTap: (Double) -> Unit, modifier: Modifier) {
    val bar = MaterialTheme.colorScheme.primary
    val mark1 = MaterialTheme.colorScheme.tertiary
    val mark2 = MaterialTheme.colorScheme.secondary
    val bg = MaterialTheme.colorScheme.surfaceContainer
    Canvas(modifier.pointerInput(counts.size) { detectTapGestures { o -> onTap(o.x.toDouble() / size.width * counts.size) } }) {
        drawRect(bg)
        val maxLog = log10((counts.maxOrNull() ?: 1L).toDouble() + 1)
        if (maxLog <= 0) return@Canvas
        val cols = size.width.toInt().coerceAtLeast(1)
        val per = counts.size.toDouble() / cols
        for (x in 0 until cols) {
            val from = (x * per).toInt()
            val to = ((x + 1) * per).toInt().coerceAtLeast(from + 1).coerceAtMost(counts.size)
            var m = 0L
            for (i in from until to) m = max(m, counts[i])
            val h = (log10(m + 1.0) / maxLog * size.height).toFloat()
            drawLine(bar, Offset(x + 0.5f, size.height), Offset(x + 0.5f, size.height - h), strokeWidth = 1f)
        }
        for ((p, c) in listOf(pha.peak1 to mark1, pha.peak2 to mark2)) {
            val ch = p.channel ?: continue
            val px = (ch / counts.size * size.width).toFloat()
            drawLine(c, Offset(px, 0f), Offset(px, size.height), strokeWidth = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f)))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Labels and formatting
// ---------------------------------------------------------------------------------------------

private fun kindLabel(k: InputOptionKind) = when (k) {
    InputOptionKind.BUILT_IN_MIC -> R.string.ap_kind_builtin
    InputOptionKind.USB_ADAPTER -> R.string.ap_kind_usb
    InputOptionKind.USB_AUDIO_INTERFACE -> R.string.ap_kind_usb_interface
    InputOptionKind.WIRED_HEADSET -> R.string.ap_kind_wired
    InputOptionKind.LINE -> R.string.ap_kind_line
}

private fun kindIcon(k: InputOptionKind): ImageVector = when (k) {
    InputOptionKind.BUILT_IN_MIC -> Icons.Rounded.Mic
    InputOptionKind.USB_ADAPTER, InputOptionKind.USB_AUDIO_INTERFACE -> Icons.Rounded.Usb
    InputOptionKind.WIRED_HEADSET -> Icons.Rounded.Headset
    InputOptionKind.LINE -> Icons.Rounded.Cable
}

private fun modeLabel(m: InputMode) = when (m) {
    InputMode.WIRED_PULSES -> R.string.ap_mode_wired
    InputMode.ACOUSTIC -> R.string.ap_mode_acoustic
    InputMode.PULSE_HEIGHT_SPECTRUM -> R.string.ap_mode_pha
}

private fun modeSummary(m: InputMode) = when (m) {
    InputMode.WIRED_PULSES -> R.string.ap_mode_wired_summary
    InputMode.ACOUSTIC -> R.string.ap_mode_acoustic_summary
    InputMode.PULSE_HEIGHT_SPECTRUM -> R.string.ap_mode_pha_summary
}

private fun polarityLabel(p: Polarity) = when (p) {
    Polarity.AUTO, Polarity.BOTH -> R.string.ap_polarity_auto
    Polarity.POSITIVE -> R.string.ap_polarity_pos
    Polarity.NEGATIVE -> R.string.ap_polarity_neg
}

internal fun dbfs(v: Float): Double = if (v <= 0f) -120.0 else 20 * log10(v.toDouble())
private fun fmt0(v: Double) = signed(String.format(java.util.Locale.getDefault(), "%.0f", v))
private fun fmt1(v: Double) = signed(String.format(java.util.Locale.getDefault(), "%.1f", v))
private fun fmt2(v: Double) = signed(String.format(java.util.Locale.getDefault(), "%.2f", v))
private fun fmt3(v: Double) = signed(String.format(java.util.Locale.getDefault(), "%.3f", v))

/** Display text uses the typographic minus U+2212, not the hyphen-minus. */
private fun signed(formatted: String): String = formatted.replace('-', '\u2212')
