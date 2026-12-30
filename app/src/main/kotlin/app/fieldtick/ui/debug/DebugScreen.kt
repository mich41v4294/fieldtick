package app.fieldtick.ui.debug

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.R
import app.fieldtick.ble.FoundDevice
import app.fieldtick.designsystem.levelColor
import app.fieldtick.designsystem.levelInk
import app.fieldtick.engine.HistoryPoint
import app.fieldtick.engine.SurveyState
import app.fieldtick.engine.WatchInfo
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.model.UnitFormat
import app.fieldtick.service.formatDose
import kotlin.math.max

data class DebugActions(
    val onScan: () -> Unit,
    val onPick: (FoundDevice) -> Unit,
    val onSimulator: () -> Unit,
    val onDisconnect: () -> Unit,
    val onPingWatch: () -> Unit,
    val onLocator: () -> Unit,
    val onReadSpectrum: () -> Unit,
    val onCaptureBackground: () -> Unit = {},
    val onAcknowledge: () -> Unit = {},
    val onAnnounce: () -> Unit = {},
    val onToggleMute: () -> Unit = {},
    val onMarkFind: () -> Unit = {},
    val onRock: () -> Unit = {},
    val onToggleRecording: () -> Unit = {},
    val onEnableAudio: () -> Unit = {},
)

/** Developer debug screen over the raw [SurveyState] (reachable from Diagnostics in developer mode). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DebugScreen(
    state: SurveyState,
    scanning: Boolean,
    found: List<FoundDevice>,
    actions: DebugActions,
    /** Group mode counters for battery tests; null hides the panel. */
    groupPower: app.fieldtick.ui.group.GroupPowerPort? = null,
) {
    val link = state.link.state
    Scaffold { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 8.dp, bottom = pad.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { StatusLine(state) }
            item { Hero(state) }
            item { SecondaryRow(state) }
            if (state.alarms.active.isNotEmpty()) item { AlarmCard(state) }
            item { HistoryCard(state.history, state.alarms.level) }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!state.isRunning) {
                        Button(onClick = actions.onScan) { Text(stringResource(if (scanning) R.string.dbg_scanning else R.string.dbg_find_detector)) }
                        FilledTonalButton(onClick = actions.onSimulator) { Text(stringResource(R.string.dbg_simulator)) }
                    } else {
                        OutlinedButton(onClick = actions.onDisconnect) { Text(stringResource(R.string.dbg_release)) }
                        if (state.audio.backgroundAudioBlocked) Button(onClick = actions.onEnableAudio) { Text(stringResource(R.string.dbg_enable_audio)) }
                        FilledTonalButton(onClick = actions.onAnnounce) { Text(stringResource(R.string.dbg_announce)) }
                        FilledTonalButton(onClick = actions.onToggleMute) { Text(stringResource(if (state.audio.muted) R.string.dbg_unmute else R.string.dbg_mute)) }
                        FilledTonalButton(onClick = actions.onCaptureBackground) {
                            Text(state.background.captureProgress?.let { stringResource(R.string.dbg_background_progress, (it * 100).toInt()) } ?: stringResource(R.string.dbg_set_background))
                        }
                        FilledTonalButton(onClick = actions.onMarkFind) { Text(stringResource(R.string.dbg_mark_find, state.finds.count)) }
                        FilledTonalButton(onClick = actions.onRock) {
                            Text(if (state.rock.running) stringResource(R.string.dbg_finish_rock, (state.rock.progress.coerceAtLeast(0f) * 100).toInt()) else stringResource(R.string.dbg_measure_rock))
                        }
                        FilledTonalButton(onClick = actions.onToggleRecording) { Text(stringResource(if (state.recording.active) R.string.dbg_stop_recording else R.string.dbg_record)) }
                        FilledTonalButton(onClick = actions.onLocator) { Text(stringResource(R.string.dbg_locator)) }
                        FilledTonalButton(onClick = actions.onReadSpectrum) { Text(stringResource(R.string.dbg_read_spectrum)) }
                    }
                    FilledTonalButton(onClick = actions.onPingWatch) { Text(stringResource(R.string.dbg_ping_watch)) }
                }
            }
            if (!state.isRunning && (scanning || found.isNotEmpty())) {
                item { Text(stringResource(R.string.dbg_nearby), style = MaterialTheme.typography.titleMedium) }
                items(found, key = { it.address }) { d ->
                    Card(Modifier.fillMaxWidth().clickable { actions.onPick(d) }) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(d.name, style = MaterialTheme.typography.titleMedium)
                                Text(d.address, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(stringResource(R.string.dbg_rssi, d.rssi), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            state.rock.result?.let { r -> item { RockCard(state) } }
            state.spectrum.latest?.let { item { SpectrumCard(state) } }
            item { WatchCard(state.watch) }
            item { DiagnosticsCard(state) }
            if (groupPower != null) item { GroupPowerCard(groupPower) }
            if (link == LinkState.DISCONNECTED && state.log.isEmpty()) item { Spacer(Modifier.height(1.dp)) }
        }
    }
}

@Composable
private fun AlarmCard(state: SurveyState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dbg_alarms), style = MaterialTheme.typography.titleSmall)
            state.alarms.active.forEach { a ->
                Text(if (a.acknowledged) stringResource(R.string.dbg_alarm_acked, a.level.toString(), a.text) else "${a.level}: ${a.text}", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun RockCard(state: SurveyState) {
    val r = state.rock.result ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dbg_rock_title, state.rock.phase?.toString() ?: UnitFormat.DASH), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.dbg_rock_dose, formatDose(r.grossMicroSvH), formatDose(r.netMicroSvH), formatDose(r.netMicroSvHSigma)), style = MaterialTheme.typography.bodyMedium)
            r.ratio?.let { Text(stringResource(R.string.dbg_rock_ratio, UnitFormat.ratioValue(it, java.util.Locale.ROOT)), style = MaterialTheme.typography.bodyMedium) }
            state.rock.savedRockId?.let { Text(stringResource(R.string.dbg_rock_saved, it.toString(), state.rock.savedFindId?.toString() ?: UnitFormat.DASH), style = MaterialTheme.typography.bodySmall) }
            state.rock.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun SpectrumCard(state: SurveyState) {
    val sp = state.spectrum.latest ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dbg_spectrum_title, sp.durationS.toString(), sp.totalCounts.toString()), style = MaterialTheme.typography.titleSmall)
            state.spectrum.hint?.let { Text(stringResource(R.string.dbg_spectrum_hint, it.hint.toString(), it.confidence.toString()), style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StatusLine(state: SurveyState) {
    val text = when (state.link.state) {
        LinkState.DISCONNECTED -> stringResource(R.string.dbg_not_connected)
        LinkState.SCANNING -> stringResource(R.string.dbg_scanning_short)
        LinkState.CONNECTING -> stringResource(R.string.dbg_connecting_to, targetName(state))
        LinkState.CONNECTED -> stringResource(
            R.string.dbg_connected_fw,
            state.device?.serial ?: stringResource(R.string.dbg_connected),
            state.device?.firmware ?: "?",
        )
        LinkState.RECONNECTING -> stringResource(R.string.dbg_reconnecting_to, targetName(state))
        LinkState.NO_DATA -> stringResource(R.string.dbg_no_data)
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.link.state == LinkState.CONNECTING) LoadingIndicator(Modifier.size(28.dp))
            Text(text, style = MaterialTheme.typography.titleMedium)
        }
        if (state.link.state == LinkState.RECONNECTING || state.link.state == LinkState.NO_DATA) {
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun targetName(s: SurveyState): String = when (val t = s.target) {
    is app.fieldtick.session.Target.Ble -> t.name
    is app.fieldtick.session.Target.Usb -> t.name
    is app.fieldtick.session.Target.Spp -> t.name
    is app.fieldtick.session.Target.Lan -> t.name
    is app.fieldtick.session.Target.Audio -> t.label.ifBlank { t.inputName }
    app.fieldtick.session.Target.Simulator -> stringResource(R.string.dbg_target_simulator)
    is app.fieldtick.session.Target.DriverSimulator -> stringResource(R.string.dbg_target_driver_simulator, t.driverId)
    null -> stringResource(R.string.dbg_target_detector)
}

/**
 * Signature element: the reading sits in an expressive shape that gets spikier and warmer as
 * the level rises, and slowly turns while data is flowing.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Hero(state: SurveyState) {
    val level = state.alarms.level
    val color by animateColorAsState(levelColor(level), label = "level")
    val shape = when (level) {
        AlarmLevel.NONE -> MaterialShapes.Cookie12Sided
        AlarmLevel.NOTICE -> MaterialShapes.SoftBurst
        AlarmLevel.WARNING, AlarmLevel.DANGER -> MaterialShapes.Burst
        AlarmLevel.CONNECTION_LOST -> MaterialShapes.Cookie4Sided
    }.toShape()
    val r = state.reading
    val live = state.link.state == LinkState.CONNECTED && r != null
    val angle = if (live) {
        val spin = rememberInfiniteTransition(label = "spin")
        spin.animateFloat(
            0f, 360f,
            infiniteRepeatable(tween(if (level == AlarmLevel.NONE) 40_000 else 8_000, easing = LinearEasing), RepeatMode.Restart),
            label = "angle",
        )
    } else null
    Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(290.dp).graphicsLayer { rotationZ = angle?.value ?: 0f }.clip(shape)
                .background(if (live || level == AlarmLevel.CONNECTION_LOST) color else MaterialTheme.colorScheme.surfaceContainerHighest),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val onColor = if (live || level == AlarmLevel.CONNECTION_LOST) levelInk(level) else MaterialTheme.colorScheme.onSurface
            Text(
                if (r != null) formatDose(r.doseRateMicroSvH) else UnitFormat.DASH,
                fontSize = 64.sp, fontWeight = FontWeight.Black, color = onColor,
                fontFamily = FontFamily.Default, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
            )
            Text("μSv/h", style = MaterialTheme.typography.titleLarge, color = onColor)
            if (level == AlarmLevel.CONNECTION_LOST) Text(stringResource(R.string.dbg_connection_lost), style = MaterialTheme.typography.labelLarge, color = onColor)
        }
    }
}

@Composable
private fun SecondaryRow(state: SurveyState) {
    val r = state.reading
    val f = { v: Double, p: String -> String.format(java.util.Locale.ROOT, p, v) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Metric("cps", r?.let { f(it.cps, "%.1f") } ?: UnitFormat.DASH, r?.let { "±${it.cpsErrPct.toInt()}%" }, Modifier.weight(1f))
            Metric(stringResource(R.string.dbg_metric_bg), r?.smoothedRatio?.let { UnitFormat.ratioValue(it, java.util.Locale.ROOT) } ?: UnitFormat.DASH, state.background.source.name.lowercase(), Modifier.weight(1f))
            Metric("σ", r?.sigma?.let { f(it, "%.1f") } ?: UnitFormat.DASH, r?.trend?.name?.lowercase(), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Metric(stringResource(R.string.dbg_metric_dose), f(state.sessionDoseMicroSv, "%.3f"), stringResource(R.string.dbg_metric_session), Modifier.weight(1f))
            Metric(stringResource(R.string.dbg_metric_battery), state.device?.batteryPct?.toString() ?: UnitFormat.DASH, "%", Modifier.weight(1f))
            Metric(stringResource(R.string.dbg_metric_temp), state.device?.temperatureC?.let { f(it, "%.0f") } ?: UnitFormat.DASH, "°C", Modifier.weight(1f))
        }
    }
}

@Composable
private fun Metric(label: String, value: String, unit: String?, modifier: Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.Bold)
            if (unit != null) Text(unit, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun HistoryCard(history: List<HistoryPoint>, level: AlarmLevel) {
    val line = levelColor(level)
    val band = line.copy(alpha = 0.18f)
    val grid = MaterialTheme.colorScheme.outlineVariant
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.dbg_history_title, history.size), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            Canvas(Modifier.fillMaxWidth().height(140.dp)) {
                if (history.size < 2) return@Canvas
                val maxY = max(5.0, history.maxOf { it.cps + it.cpsSigma }) * 1.1
                val dx = size.width / (history.size - 1)
                fun y(v: Double) = (size.height - (v / maxY * size.height)).toFloat()
                for (i in 1..3) drawLine(grid, Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4), 1f)
                val upper = Path(); val lower = Path(); val mid = Path()
                history.forEachIndexed { i, r ->
                    val x = i * dx
                    val e = r.cpsSigma
                    if (i == 0) { upper.moveTo(x, y(r.cps + e)); mid.moveTo(x, y(r.cps)) } else { upper.lineTo(x, y(r.cps + e)); mid.lineTo(x, y(r.cps)) }
                }
                for (i in history.indices.reversed()) {
                    val r = history[i]
                    upper.lineTo(i * dx, y(max(0.0, r.cps - r.cpsSigma)))
                }
                upper.close()
                drawPath(upper, band)
                drawPath(mid, line, style = Stroke(width = 3.dp.toPx()))
            }
        }
    }
}

@Composable
private fun WatchCard(w: WatchInfo) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dbg_watch), style = MaterialTheme.typography.titleSmall)
            Text(if (w.nodes.isEmpty()) stringResource(R.string.dbg_watch_none) else stringResource(R.string.dbg_watch_nodes, w.nodes.joinToString()), style = MaterialTheme.typography.bodyMedium)
            w.lastPingMs?.let { Text(stringResource(R.string.dbg_ping_rtt, it.toString()), style = MaterialTheme.typography.bodyMedium) }
            Text(stringResource(if (w.reachable) R.string.dbg_frames_sent_reachable else R.string.dbg_frames_sent, w.framesSent.toString()), style = MaterialTheme.typography.bodySmall)
            w.lastError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun DiagnosticsCard(s: SurveyState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dbg_diagnostics), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.dbg_layouts_line, s.device?.configSource?.toString() ?: UnitFormat.DASH, s.link.reconnects, s.device?.incompleteBuffers ?: 0),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(R.string.dbg_gps_audio_line, s.gps.status.toString(), s.gps.accuracyM?.let { " ±${it.toInt()} m" } ?: "", s.audio.outputRoute.toString()) +
                    (if (s.audio.speechLanguageFallback) stringResource(R.string.dbg_speech_fallback, s.audio.speechLanguage.toString()) else "") +
                    (if (s.recording.active) stringResource(R.string.dbg_recording_suffix, s.recording.samples, s.recording.distanceM.toInt()) else ""),
                style = MaterialTheme.typography.bodySmall,
            )
            s.device?.recordCounts?.takeIf { it.isNotEmpty() }?.let {
                Text(stringResource(R.string.dbg_records, it.entries.joinToString { e -> "${e.key}=${e.value}" }), style = MaterialTheme.typography.bodySmall)
            }
            s.link.lastError?.let { Text(stringResource(R.string.dbg_last_error, it.toString()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            s.log.takeLast(14).reversed().forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
        }
    }
}

/** Developer only: per-transport counters of group mode (bytes, frames, link-up time, wakeups, events/s, crypto operations). */
@Composable
private fun GroupPowerCard(port: app.fieldtick.ui.group.GroupPowerPort) {
    val stats by port.stats.collectAsState(initial = null)
    val context = androidx.compose.ui.platform.LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dbg_group_power), style = MaterialTheme.typography.titleSmall)
            val s = stats
            if (s == null) {
                Text(stringResource(R.string.dbg_group_power_none), style = MaterialTheme.typography.bodySmall)
            } else {
                Text(stringResource(R.string.dbg_group_power_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                s.transports.forEach { t ->
                    app.fieldtick.ui.group.GroupPowerFormat.transportLines(t).forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                }
                Text(app.fieldtick.ui.group.GroupPowerFormat.totalsLine(s), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { port.reset() }) { Text(stringResource(R.string.dbg_group_power_reset)) }
                    OutlinedButton(onClick = {
                        context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(
                            android.content.ClipData.newPlainText("group power", app.fieldtick.ui.group.GroupPowerFormat.text(s, System.currentTimeMillis())),
                        )
                    }) { Text(stringResource(R.string.dbg_group_power_copy)) }
                }
            }
        }
    }
}
