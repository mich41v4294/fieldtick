package app.fieldtick.ui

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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.ble.FoundDevice
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.service.formatDose
import app.fieldtick.session.Reading
import app.fieldtick.session.SessionState
import app.fieldtick.wear.WatchLinkStatus
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import kotlin.math.max

data class LiveActions(
    val onScan: () -> Unit,
    val onPick: (FoundDevice) -> Unit,
    val onSimulator: () -> Unit,
    val onDisconnect: () -> Unit,
    val onPingWatch: () -> Unit,
    val onLocator: () -> Unit,
    val onReadSpectrum: () -> Unit,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveScreen(
    state: SessionState,
    log: List<String>,
    watch: WatchLinkStatus,
    scanning: Boolean,
    found: List<FoundDevice>,
    actions: LiveActions,
) {
    Scaffold { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 8.dp, bottom = pad.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { StatusLine(state) }
            item { Hero(state) }
            item { SecondaryRow(state) }
            item { HistoryCard(state.history, state.alarm) }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.link == LinkState.DISCONNECTED) {
                        Button(onClick = actions.onScan) { Text(if (scanning) "Scanning…" else "Find detector") }
                        FilledTonalButton(onClick = actions.onSimulator) { Text("Simulator") }
                    } else {
                        OutlinedButton(onClick = actions.onDisconnect) { Text("Release detector") }
                        FilledTonalButton(onClick = actions.onLocator) { Text("Locator beep") }
                        FilledTonalButton(onClick = actions.onReadSpectrum) { Text("Read spectrum") }
                    }
                    FilledTonalButton(onClick = actions.onPingWatch) { Text("Ping watch") }
                }
            }
            if (state.link == LinkState.DISCONNECTED && (scanning || found.isNotEmpty())) {
                item { Text("Nearby detectors", style = MaterialTheme.typography.titleMedium) }
                items(found, key = { it.address }) { d ->
                    Card(Modifier.fillMaxWidth().clickable { actions.onPick(d) }) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(d.name, style = MaterialTheme.typography.titleMedium)
                                Text(d.address, style = MaterialTheme.typography.bodySmall)
                            }
                            Text("${d.rssi} dBm", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            item { WatchCard(watch) }
            item { DiagnosticsCard(state, log) }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StatusLine(state: SessionState) {
    val text = when (state.link) {
        LinkState.DISCONNECTED -> "Not connected"
        LinkState.SCANNING -> "Scanning"
        LinkState.CONNECTING -> "Connecting to ${targetName(state)}"
        LinkState.CONNECTED -> "${state.identity?.serial ?: "Connected"} · fw ${state.identity?.firmware?.display ?: "?"}"
        LinkState.RECONNECTING -> "Reconnecting to ${targetName(state)}"
        LinkState.NO_DATA -> "No data from detector"
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.link == LinkState.CONNECTING) LoadingIndicator(Modifier.size(28.dp))
            Text(text, style = MaterialTheme.typography.titleMedium)
        }
        if (state.link == LinkState.RECONNECTING || state.link == LinkState.NO_DATA) {
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

private fun targetName(s: SessionState) = when (val t = s.target) {
    is app.fieldtick.session.Target.Ble -> t.name
    app.fieldtick.session.Target.Simulator -> "simulator"
    null -> "detector"
}

/**
 * Signature element: the reading sits in an expressive shape that gets spikier and warmer as
 * the level rises, and slowly turns while data is flowing.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Hero(state: SessionState) {
    val level = state.alarm
    val color by animateColorAsState(LevelColors.of(level), label = "level")
    val shape = when (level) {
        AlarmLevel.NONE -> MaterialShapes.Cookie12Sided
        AlarmLevel.NOTICE -> MaterialShapes.SoftBurst
        AlarmLevel.WARNING, AlarmLevel.DANGER -> MaterialShapes.Burst
        AlarmLevel.CONNECTION_LOST -> MaterialShapes.Cookie4Sided
    }.toShape()
    val r = state.reading
    val live = state.link == LinkState.CONNECTED && r != null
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
            val onColor = if (live || level == AlarmLevel.CONNECTION_LOST) Color.White else MaterialTheme.colorScheme.onSurface
            Text(
                if (r != null) formatDose(r.doseRateMicroSvH) else "–",
                fontSize = 64.sp, fontWeight = FontWeight.Black, color = onColor,
                fontFamily = FontFamily.Default, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
            )
            Text("µSv/h", style = MaterialTheme.typography.titleLarge, color = onColor)
            if (level == AlarmLevel.CONNECTION_LOST) Text("CONNECTION LOST", style = MaterialTheme.typography.labelLarge, color = onColor)
        }
    }
}

@Composable
private fun SecondaryRow(state: SessionState) {
    val r = state.reading
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Metric("cps", r?.let { String.format(java.util.Locale.ROOT, "%.1f", it.cps) } ?: "–", r?.let { "±${it.cpsErrPct.toInt()}%" }, Modifier.weight(1f))
        Metric("dose", state.doseMicroSv?.let { String.format(java.util.Locale.ROOT, "%.2f", it) } ?: "–", "µSv", Modifier.weight(1f))
        Metric("battery", if (state.batteryPct >= 0) "${state.batteryPct}" else "–", "%", Modifier.weight(1f))
        Metric("temp", state.temperatureC?.let { String.format(java.util.Locale.ROOT, "%.0f", it) } ?: "–", "°C", Modifier.weight(1f))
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
private fun HistoryCard(history: List<Reading>, level: AlarmLevel) {
    val line = LevelColors.of(level)
    val band = line.copy(alpha = 0.18f)
    val grid = MaterialTheme.colorScheme.outlineVariant
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Count rate · last ${history.size / 2} s", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            Canvas(Modifier.fillMaxWidth().height(140.dp)) {
                if (history.size < 2) return@Canvas
                val maxY = max(5.0, history.maxOf { it.cps * (1 + it.cpsErrPct / 100) }) * 1.1
                val dx = size.width / (history.size - 1)
                fun y(v: Double) = (size.height - (v / maxY * size.height)).toFloat()
                for (i in 1..3) drawLine(grid, Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4), 1f)
                val upper = Path(); val lower = Path(); val mid = Path()
                history.forEachIndexed { i, r ->
                    val x = i * dx
                    val e = r.cps * r.cpsErrPct / 100
                    if (i == 0) { upper.moveTo(x, y(r.cps + e)); mid.moveTo(x, y(r.cps)) } else { upper.lineTo(x, y(r.cps + e)); mid.lineTo(x, y(r.cps)) }
                }
                for (i in history.indices.reversed()) {
                    val r = history[i]
                    upper.lineTo(i * dx, y(max(0.0, r.cps - r.cps * r.cpsErrPct / 100)))
                }
                upper.close()
                drawPath(upper, band)
                drawPath(mid, line, style = Stroke(width = 3.dp.toPx()))
            }
        }
    }
}

@Composable
private fun WatchCard(w: WatchLinkStatus) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Watch", style = MaterialTheme.typography.titleSmall)
            Text(if (w.nodes.isEmpty()) "No watch connected via Wear OS" else "Nodes: ${w.nodes.joinToString()}", style = MaterialTheme.typography.bodyMedium)
            w.lastPingMs?.let { Text("Ping round trip: $it ms", style = MaterialTheme.typography.bodyMedium) }
            Text("Frames sent: ${w.framesSent}", style = MaterialTheme.typography.bodySmall)
            w.lastError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun DiagnosticsCard(s: SessionState, log: List<String>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Diagnostics", style = MaterialTheme.typography.titleSmall)
            Text("Layouts: ${s.configSource ?: "–"} · reconnects: ${s.reconnects} · incomplete buffers: ${s.incompleteBuffers}", style = MaterialTheme.typography.bodySmall)
            if (s.recordCounts.isNotEmpty()) Text("Records: " + s.recordCounts.entries.joinToString { "${it.key}=${it.value}" }, style = MaterialTheme.typography.bodySmall)
            s.lastError?.let { Text("Last error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            log.takeLast(14).reversed().forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
        }
    }
}
