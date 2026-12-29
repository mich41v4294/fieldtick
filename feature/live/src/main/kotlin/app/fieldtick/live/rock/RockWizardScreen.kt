package app.fieldtick.live.rock

import app.fieldtick.designsystem.levelColor
import app.fieldtick.model.AlarmLevel
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.fieldtick.live.LiveFormat
import app.fieldtick.live.LiveTheme
import app.fieldtick.live.LocalLiveTokens
import app.fieldtick.live.R
import kotlin.math.abs
import kotlin.math.roundToInt
import app.fieldtick.designsystem.FtTonalButton

/**
 * Guided standard rock measurement: prepare → background → hottest spot → count → result. Each step has one
 * big primary action at the bottom (glove friendly); the engine also speaks the steps, and the watch's rock
 * button starts counting while the wizard is open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RockWizardScreen(state: RockWizardUiState, actions: RockWizardActions, modifier: Modifier = Modifier) {
    LiveTheme(state.display, state.reduceMotion) {
        Scaffold(
            modifier = modifier,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(stringResource(R.string.rw_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text(
                                stringResource(R.string.rw_protocol),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = actions::onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.rw_back)) }
                    },
                    actions = {
                        IconButton(onClick = actions::onHelp) { Icon(Icons.AutoMirrored.Rounded.HelpOutline, stringResource(R.string.rw_help)) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            },
            bottomBar = { BottomActions(state, actions) },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                    .padding(horizontal = LocalLiveTokens.current.pad, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(LocalLiveTokens.current.gap),
            ) {
                StepIndicator(state.step)
                if (!state.connected && state.step != WizardStep.RESULT) Banner(Icons.Rounded.WarningAmber, stringResource(R.string.rw_not_connected), levelColor(AlarmLevel.NOTICE))
                state.error?.let { Banner(Icons.Rounded.WarningAmber, it, levelColor(AlarmLevel.WARNING)) }
                AnimatedContent(
                    targetState = state.step,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "step",
                ) { step ->
                    Column(verticalArrangement = Arrangement.spacedBy(LocalLiveTokens.current.gap)) {
                        when (step) {
                            WizardStep.PREPARE -> PrepareStep(state, actions)
                            WizardStep.BACKGROUND -> BackgroundStep(state)
                            WizardStep.SEARCH -> SearchStep(state, actions)
                            WizardStep.MEASURE -> MeasureStep(state)
                            WizardStep.RESULT -> ResultStep(state, actions)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

// ---- chrome ------------------------------------------------------------------------------------

@Composable
private fun StepIndicator(step: WizardStep) {
    val labels = listOf(
        R.string.rw_step_prepare, R.string.rw_step_background, R.string.rw_step_search, R.string.rw_step_measure, R.string.rw_step_result,
    )
    val i = step.ordinal
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            WizardStep.entries.forEach { s ->
                val color = when {
                    s.ordinal < i -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                    s.ordinal == i -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.surfaceContainerHighest
                }
                Box(Modifier.weight(if (s.ordinal == i) 2.2f else 1f).height(8.dp).background(color, CircleShape))
            }
        }
        Text(
            stringResource(R.string.rw_step_of, i + 1, WizardStep.entries.size) + " · " + stringResource(labels[i]),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun Banner(icon: ImageVector, text: String, color: Color) {
    Surface(shape = MaterialTheme.shapes.large, color = color.copy(alpha = 0.18f), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, tint = color)
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun StepTitle(title: String, body: String?) {
    Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
    body?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun BottomActions(state: RockWizardUiState, actions: RockWizardActions) {
    val touch = LocalLiveTokens.current.touch + 8.dp
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.navigationBarsPadding().padding(horizontal = LocalLiveTokens.current.pad, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (state.step) {
                WizardStep.PREPARE -> Primary(stringResource(R.string.rw_next), null, touch, enabled = true, onClick = actions::onNext)
                WizardStep.BACKGROUND -> when {
                    state.backgroundCapture != null -> Secondary(stringResource(R.string.rw_cancel), Icons.Rounded.Close, touch, actions::onCancelBackground)
                    state.background == WizardBackground.OK -> {
                        Primary(stringResource(R.string.rw_bg_use), Icons.Rounded.CheckCircle, touch, enabled = true, onClick = actions::onNext)
                        Secondary(stringResource(R.string.rw_bg_again), Icons.Rounded.Refresh, touch, actions::onCaptureBackground)
                    }
                    else -> {
                        Primary(stringResource(R.string.rw_bg_measure, state.backgroundCaptureSeconds), Icons.Rounded.PlayArrow, touch, enabled = state.connected, onClick = actions::onCaptureBackground)
                        FtTonalButton(onClick = actions::onSkipBackground, modifier = Modifier.fillMaxWidth().heightIn(min = LocalLiveTokens.current.touch)) {
                            Text(stringResource(R.string.rw_bg_skip))
                        }
                    }
                }
                WizardStep.SEARCH -> Primary(stringResource(R.string.rw_start_counting), Icons.Rounded.PlayArrow, touch, enabled = state.connected, onClick = actions::onStartCounting)
                WizardStep.MEASURE -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = actions::onCancelMeasurement,
                        shape = CircleShape,
                        modifier = Modifier.weight(1f).heightIn(min = touch),
                    ) { Text(stringResource(R.string.rw_cancel)) }
                    FilledTonalButton(
                        onClick = actions::onStop,
                        shape = CircleShape,
                        modifier = Modifier.weight(1.4f).heightIn(min = touch),
                    ) {
                        Icon(Icons.Rounded.Stop, null, Modifier.size(ButtonDefaults.IconSize))
                        // Past the protocol time stopping is fine ("Stop"); before it, it makes the result non-standard.
                        val done = !state.warmingUp && state.accumulatedMs >= state.targetMs
                        Text(stringResource(if (done) R.string.rw_stop else R.string.rw_stop_early), Modifier.padding(start = 8.dp))
                    }
                }
                WizardStep.RESULT -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = actions::onRepeat, shape = CircleShape, modifier = Modifier.weight(1f).heightIn(min = touch), enabled = state.connected && state.result?.spectrumPending != true) {
                            Icon(Icons.Rounded.Replay, null, Modifier.size(ButtonDefaults.IconSize))
                            Text(stringResource(R.string.rw_repeat), Modifier.padding(start = 6.dp), textAlign = TextAlign.Center)
                        }
                        OutlinedButton(onClick = actions::onOpenFind, shape = CircleShape, modifier = Modifier.weight(1f).heightIn(min = touch), enabled = state.result?.saved == true) {
                            Icon(Icons.Rounded.PhotoCamera, null, Modifier.size(ButtonDefaults.IconSize))
                            Text(stringResource(R.string.rw_open_find), Modifier.padding(start = 6.dp), textAlign = TextAlign.Center)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FtTonalButton(onClick = actions::onDiscard, modifier = Modifier.heightIn(min = touch)) { Text(stringResource(R.string.rw_discard)) }
                        Button(onClick = actions::onDone, shape = CircleShape, modifier = Modifier.weight(1f).heightIn(min = touch)) {
                            Icon(Icons.Rounded.CheckCircle, null, Modifier.size(ButtonDefaults.IconSize))
                            Text(stringResource(R.string.rw_done), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Primary(text: String, icon: ImageVector?, height: androidx.compose.ui.unit.Dp, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, shape = CircleShape, modifier = Modifier.fillMaxWidth().heightIn(min = height)) {
        icon?.let { Icon(it, null, Modifier.size(ButtonDefaults.IconSize)) }
        Text(text, Modifier.padding(start = if (icon != null) 8.dp else 0.dp), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun Secondary(text: String, icon: ImageVector, height: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, shape = CircleShape, modifier = Modifier.fillMaxWidth().heightIn(min = height)) {
        Icon(icon, null, Modifier.size(ButtonDefaults.IconSize))
        Text(text, Modifier.padding(start = 8.dp))
    }
}

// ---- steps --------------------------------------------------------------------------------------

@Composable
private fun ColumnScope.PrepareStep(state: RockWizardUiState, actions: RockWizardActions) {
    StepTitle(stringResource(R.string.rw_prepare_title), stringResource(R.string.rw_prepare_body))
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        WizardGeometry.entries.forEachIndexed { i, g ->
            SegmentedButton(
                selected = state.geometry == g,
                onClick = { actions.onGeometry(g) },
                shape = SegmentedButtonDefaults.itemShape(i, WizardGeometry.entries.size),
                icon = { Icon(if (g == WizardGeometry.SPECIMEN) Icons.Rounded.Diamond else Icons.Rounded.Landscape, null, Modifier.size(18.dp)) },
                modifier = Modifier.heightIn(min = LocalLiveTokens.current.touch),
            ) {
                Text(stringResource(if (g == WizardGeometry.SPECIMEN) R.string.rw_geometry_specimen else R.string.rw_geometry_outcrop))
            }
        }
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.geometry == WizardGeometry.SPECIMEN) {
                SpecimenIllustration(stringResource(R.string.rh_fig_specimen))
            } else {
                OutcropIllustration(stringResource(R.string.rh_fig_outcrop))
            }
            Text(
                stringResource(if (state.geometry == WizardGeometry.SPECIMEN) R.string.rw_geometry_specimen_hint else R.string.rw_geometry_outcrop_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    CheckRow(state.caseRemoved, stringResource(R.string.rw_check_case), stringResource(R.string.rw_check_case_hint), actions::onCaseRemoved)
    CheckRow(state.bagged, stringResource(R.string.rw_check_bag), stringResource(R.string.rw_check_bag_hint), actions::onBagged)
    CheckRow(state.sensorMarkFound, stringResource(R.string.rw_check_mark), stringResource(R.string.rw_check_mark_hint), actions::onSensorMarkFound)
    if (!state.caseRemoved) Banner(Icons.Rounded.WarningAmber, stringResource(R.string.rw_case_on_warning), levelColor(AlarmLevel.NOTICE))
}

/** A big, rounded, whole-row toggle (easier with gloves than a small checkbox). */
@Composable
private fun CheckRow(checked: Boolean, title: String, hint: String, onChange: (Boolean) -> Unit) {
    val on = MaterialTheme.colorScheme.primaryContainer
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = if (checked) on else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (LocalLiveTokens.current.sunlight) BorderStroke(LocalLiveTokens.current.outline, MaterialTheme.colorScheme.onSurface) else null,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LocalLiveTokens.current.touch + 16.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .semantics(mergeDescendants = true) {},
    ) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(
                if (checked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                null,
                Modifier.size(LocalLiveTokens.current.iconSize + 4.dp),
                tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ColumnScope.BackgroundStep(state: RockWizardUiState) {
    StepTitle(stringResource(R.string.rw_bg_title), stringResource(R.string.rw_bg_body))
    val capture = state.backgroundCapture
    val (text, color) = when {
        capture != null -> stringResource(R.string.rw_bg_capturing) to MaterialTheme.colorScheme.primary
        state.background == WizardBackground.OK -> stringResource(R.string.rw_bg_ok, LiveFormat.age(state.backgroundAgeMs ?: 0)) to levelColor(AlarmLevel.NONE)
        state.background == WizardBackground.STALE -> stringResource(R.string.rw_bg_stale, LiveFormat.age(state.backgroundAgeMs ?: 0)) to levelColor(AlarmLevel.NOTICE)
        state.background == WizardBackground.AUTO_ONLY -> stringResource(R.string.rw_bg_auto) to levelColor(AlarmLevel.NOTICE)
        else -> stringResource(R.string.rw_bg_missing) to levelColor(AlarmLevel.NOTICE)
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = color.copy(alpha = 0.16f), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(
                    when {
                        capture != null -> Icons.Rounded.PlayArrow
                        state.background == WizardBackground.OK -> Icons.Rounded.Verified
                        else -> Icons.Rounded.WarningAmber
                    },
                    null,
                    tint = color,
                )
                Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            val cps = state.backgroundCps
            if (cps != null) {
                Text(
                    LiveFormat.cps(cps) + "\u00A0cps" + (state.backgroundMicroSvH?.let { " · " + LiveFormat.doseRateText(it, state.unit) } ?: ""),
                    style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                )
            }
            if (capture != null) {
                LinearWavyProgressIndicator(progress = { capture }, modifier = Modifier.fillMaxWidth().height(14.dp))
                Text(
                    LiveFormat.duration(((1f - capture) * state.backgroundCaptureSeconds * 1000).toLong()),
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.SearchStep(state: RockWizardUiState, actions: RockWizardActions) {
    StepTitle(
        stringResource(R.string.rw_search_title),
        stringResource(if (state.geometry == WizardGeometry.OUTCROP) R.string.rw_search_outcrop_body else R.string.rw_search_body),
    )
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    state.ratio?.let { LiveFormat.ratio(it) } ?: LiveFormat.cps(state.cps ?: Double.NaN),
                    style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Black,
                )
                Text(
                    " " + if (state.ratio != null) stringResource(R.string.live_rock_background) else "cps",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            }
            Text(
                listOfNotNull(
                    state.cps?.let { LiveFormat.cps(it) + "\u00A0cps" },
                    state.doseRateMicroSvH?.let { LiveFormat.doseRateText(it, state.unit) },
                    state.sigma?.let { LiveFormat.sigma(it) },
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            )
            IntensityBar(state.intensity)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.rw_search_peak, state.peakCps?.let { LiveFormat.cps(it) } ?: "–") +
                        (state.peakRatio?.let { "  ·  " + LiveFormat.ratio(it) } ?: ""),
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                FtTonalButton(onClick = actions::onResetPeak, modifier = Modifier.heightIn(min = LocalLiveTokens.current.touch)) {
                    Icon(Icons.Rounded.Refresh, null, Modifier.size(ButtonDefaults.IconSize))
                    Text(stringResource(R.string.rw_search_reset_peak), Modifier.padding(start = 6.dp))
                }
            }
        }
    }
    Banner(Icons.Rounded.Verified, stringResource(R.string.rw_search_place), MaterialTheme.colorScheme.primary)
}

@Composable
private fun IntensityBar(intensity: Float) {
    val f = intensity.coerceIn(0f, 1f)
    val color = when {
        f > 0.75f -> levelColor(AlarmLevel.WARNING)
        f > 0.35f -> levelColor(AlarmLevel.NOTICE)
        else -> levelColor(AlarmLevel.NONE)
    }
    Box(Modifier.fillMaxWidth().height(18.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)) {
        if (f > 0f) Box(Modifier.fillMaxWidth(f.coerceAtLeast(0.06f)).height(18.dp).background(color, CircleShape))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ColumnScope.MeasureStep(state: RockWizardUiState) {
    if (state.isRepeat) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer) {
            Text(stringResource(R.string.rw_repeat_badge), Modifier.padding(horizontal = 14.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
        }
    }
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        CircularWavyProgressIndicator(
            progress = { state.progress.coerceIn(0f, 1f) },
            modifier = Modifier.size(248.dp),
            stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 8f * androidx.compose.ui.platform.LocalDensity.current.density, cap = androidx.compose.ui.graphics.StrokeCap.Round),
            trackStroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 8f * androidx.compose.ui.platform.LocalDensity.current.density, cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val remaining = (state.targetMs - state.accumulatedMs).coerceAtLeast(0)
            val extending = !state.warmingUp && remaining == 0L
            Text(
                when {
                    state.warmingUp -> stringResource(R.string.rw_measure_warmup)
                    extending -> "+" + LiveFormat.duration(state.accumulatedMs - state.targetMs)
                    else -> LiveFormat.duration(remaining)
                },
                style = MaterialTheme.typography.displayMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Black,
            )
            if (!state.warmingUp && !extending) {
                Text(stringResource(R.string.rw_measure_left), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            state.relErrPct?.let {
                Text(LiveFormat.relErr(it), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    state.ratio?.let { LiveFormat.ratio(it) } ?: LiveFormat.cps(state.netCps ?: Double.NaN),
                    style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    " " + if (state.ratio != null) stringResource(R.string.live_rock_background) else stringResource(R.string.live_rock_net),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            val net = state.netCps
            val sig = state.netCpsSigma
            if (net != null && sig != null) {
                Text(stringResource(R.string.rw_result_netcps, LiveFormat.cps(net), LiveFormat.cps(sig)), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
            }
            Text(
                stringResource(R.string.rw_measure_counted, LiveFormat.duration(state.accumulatedMs), LiveFormat.duration(state.targetMs)),
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    val extending = !state.warmingUp && state.accumulatedMs >= state.targetMs
    Text(
        if (extending) stringResource(R.string.rw_measure_extending, state.targetRelErrPct.roundToInt()) else stringResource(R.string.rw_measure_keep_still),
        style = MaterialTheme.typography.bodyLarge,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    if (!extending) {
        Text(
            stringResource(R.string.rw_stop_early_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ColumnScope.ResultStep(state: RockWizardUiState, actions: RockWizardActions) {
    val r = state.result ?: return
    val compliant = r.compliant
    val badgeColor = when (compliant) {
        true -> levelColor(AlarmLevel.NONE)
        false -> levelColor(AlarmLevel.NOTICE)
        null -> MaterialTheme.colorScheme.secondary
    }
    Surface(shape = CircleShape, color = badgeColor.copy(alpha = 0.2f), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (compliant == false) Icons.Rounded.WarningAmber else Icons.Rounded.Verified, null, tint = badgeColor, modifier = Modifier.size(20.dp))
            Text(
                when (compliant) {
                    true -> stringResource(R.string.rw_result_standard) + " · " + stringResource(R.string.rw_protocol)
                    false -> stringResource(R.string.rw_result_non_standard)
                    null -> stringResource(R.string.rw_result_checking)
                },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
        }
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(22.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    LiveFormat.doseRate(r.netMicroSvH, state.unit),
                    style = MaterialTheme.typography.displayMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Black,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Text(
                    " ± " + LiveFormat.doseRateLike(r.netMicroSvHSigma, r.netMicroSvH, state.unit) + " " + LiveFormat.doseRateUnit(r.netMicroSvH, state.unit),
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }
            Text(stringResource(R.string.rw_result_net), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                r.ratio?.let { Pill(stringResource(R.string.rw_result_ratio, LiveFormat.ratio(it))) }
                Pill(stringResource(R.string.rw_result_netcps, LiveFormat.cps(r.netCps), LiveFormat.cps(r.netCpsSigma)))
                Pill(LiveFormat.sigma(r.significance))
            }
            Text(
                stringResource(R.string.rw_result_counted, LiveFormat.duration(r.accumulatedMs), r.deviceModel.ifBlank { "?" }),
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(top = 6.dp),
            )
            r.rankText?.let { Text(it, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer) }
        }
    }
    r.repeat?.let { rep ->
        val pct = (if (rep.differencePct >= 0) "+" else "−") + abs(rep.differencePct).roundToInt() + "\u00A0%"
        Banner(
            if (rep.reproducible) Icons.Rounded.Verified else Icons.Rounded.WarningAmber,
            if (rep.reproducible) stringResource(R.string.rw_result_repeat_ok, pct) else stringResource(R.string.rw_result_repeat_bad, pct),
            if (rep.reproducible) levelColor(AlarmLevel.NONE) else levelColor(AlarmLevel.NOTICE),
        )
    }
    if (r.flags.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            r.flags.sortedByDescending { it.blocking }.forEach { f -> FlagChip(f) }
        }
    }
    SpectrumCard(state, r)
    if (r.saved) {
        androidx.compose.material3.OutlinedTextField(
            value = state.name,
            onValueChange = actions::onNameChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.rw_name_label)) },
            supportingText = { Text(stringResource(R.string.rw_name_hint)) },
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
                imeAction = androidx.compose.ui.text.input.ImeAction.Done,
            ),
        )
    }
}

@Composable
private fun Pill(text: String) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f)) {
        Text(text, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
    }
}

@Composable
private fun FlagChip(f: WizardFlag) {
    val color = if (f.blocking) levelColor(AlarmLevel.WARNING) else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(shape = CircleShape, color = color.copy(alpha = 0.14f)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (f.blocking) Icon(Icons.Rounded.WarningAmber, null, Modifier.size(16.dp), tint = color)
            Text(stringResource(flagText(f)), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun SpectrumCard(state: RockWizardUiState, r: WizardResult) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.rw_result_spectrum), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            val sp = r.spectrum
            when {
                !state.supportsSpectrum -> Text(
                    state.detectorName?.let { stringResource(R.string.rw_result_spectrum_unsupported, it) } ?: stringResource(R.string.rw_result_spectrum_none),
                    style = MaterialTheme.typography.bodyMedium,
                )
                r.spectrumPending -> Text(stringResource(R.string.rw_result_spectrum_pending), style = MaterialTheme.typography.bodyMedium)
                sp == null -> Text(stringResource(R.string.rw_flag_spectrum_missing), style = MaterialTheme.typography.bodyMedium)
                else -> {
                    Text(stringResource(hintText(sp.hint)) + " · " + stringResource(confidenceText(sp.confidence)), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    if (sp.uShare != null && sp.thShare != null && sp.kShare != null) {
                        Text(
                            stringResource(R.string.rw_share, pct(sp.uShare), pct(sp.thShare), pct(sp.kShare)),
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        )
                    }
                    Text(stringResource(R.string.rw_result_spectrum_disclaimer), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun pct(v: Double) = "${(v * 100).roundToInt()}\u00A0%"

internal fun flagText(f: WizardFlag): Int = when (f) {
    WizardFlag.CASE_ON -> R.string.rw_flag_case_on
    WizardFlag.BACKGROUND_UNKNOWN -> R.string.rw_flag_background_unknown
    WizardFlag.BACKGROUND_NOT_CAPTURED -> R.string.rw_flag_background_not_captured
    WizardFlag.BACKGROUND_STALE -> R.string.rw_flag_background_stale
    WizardFlag.TOO_SHORT -> R.string.rw_flag_too_short
    WizardFlag.MOVED -> R.string.rw_flag_moved
    WizardFlag.INTERRUPTED -> R.string.rw_flag_interrupted
    WizardFlag.PRECISION_NOT_REACHED -> R.string.rw_flag_precision
    WizardFlag.NOT_SIGNIFICANT -> R.string.rw_flag_not_significant
    WizardFlag.HIGH_RATE -> R.string.rw_flag_high_rate
    WizardFlag.NOT_BAGGED -> R.string.rw_flag_not_bagged
    WizardFlag.SPECTRUM_MISSING -> R.string.rw_flag_spectrum_missing
    WizardFlag.OFF_HOT_SPOT -> R.string.rw_flag_off_hot_spot
}

private fun hintText(h: WizardHint): Int = when (h) {
    WizardHint.NONE -> R.string.rw_hint_none
    WizardHint.POTASSIUM -> R.string.rw_hint_potassium
    WizardHint.URANIUM -> R.string.rw_hint_uranium
    WizardHint.THORIUM -> R.string.rw_hint_thorium
    WizardHint.URANIUM_THORIUM -> R.string.rw_hint_uranium_thorium
    WizardHint.CESIUM_137 -> R.string.rw_hint_cesium
}

private fun confidenceText(c: WizardHintConfidence): Int = when (c) {
    WizardHintConfidence.INSUFFICIENT -> R.string.rw_conf_insufficient
    WizardHintConfidence.LOW -> R.string.rw_conf_low
    WizardHintConfidence.MEDIUM -> R.string.rw_conf_medium
    WizardHintConfidence.HIGH -> R.string.rw_conf_high
}
