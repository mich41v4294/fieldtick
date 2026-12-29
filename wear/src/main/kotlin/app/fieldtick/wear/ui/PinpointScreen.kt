package app.fieldtick.wear.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.CompactButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import app.fieldtick.wear.PinpointStore
import app.fieldtick.wear.R
import app.fieldtick.wearbridge.PinpointMessage
import app.fieldtick.wearbridge.PinpointTrend
import app.fieldtick.wearbridge.WatchAction

/** Leaves the pinpoint mode from the wrist: forgets it here and tells the phone. */
fun exitPinpoint(context: Context) {
    PinpointStore.clear()
    WatchActions.send(context, WatchAction.EXIT_PINPOINT)
}

/**
 * The phone's pinpoint mode on the wrist: the reading as a share of the peak that raised the alarm (the ring fills with
 * it), the held maximum and hotter/colder. The screen is a mirror: the phone does the work, the watch buzzes on changes
 * ([app.fieldtick.wear.PinpointHaptics]) and can leave the mode.
 */
@Composable
fun PinpointScreen(m: PinpointMessage, onExit: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val hot = m.atPeak && !m.waiting
    val color = if (hot || m.trend == PinpointTrend.HOTTER) scheme.tertiary else scheme.primary
    val percentText = if (m.waiting) "–" else "${m.percent}\u00A0%"
    val trendText = when {
        m.waiting -> stringResource(R.string.pinpoint_waiting)
        hot -> stringResource(R.string.pinpoint_at_peak)
        m.trend == PinpointTrend.HOTTER -> stringResource(R.string.pinpoint_hotter)
        m.trend == PinpointTrend.COLDER -> stringResource(R.string.pinpoint_colder)
        else -> stringResource(R.string.pinpoint_steady)
    }
    val holdText = stringResource(R.string.pinpoint_hold, m.holdPercent)
    val cd = stringResource(R.string.pinpoint_cd, m.percent, trendText)
    CapFontScale(max = 1.15f) { Box(modifier.fillMaxSize().semantics(mergeDescendants = true) { contentDescription = cd }, contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            progress = { if (m.waiting) 0f else (m.percent / 100f).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxSize().padding(3.dp),
            strokeWidth = 7.dp,
            colors = androidx.wear.compose.material3.ProgressIndicatorDefaults.colors(indicatorColor = color),
        )
        Column(
            // Top room for the clock of the scaffold: nothing is drawn under it, in any language or font size.
            Modifier.padding(start = 24.dp, end = 24.dp, top = 30.dp, bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(percentText, style = MaterialTheme.typography.numeralMedium, fontWeight = FontWeight.Bold, color = if (hot) scheme.tertiary else scheme.onSurface)
            Text(trendText, style = MaterialTheme.typography.titleSmall, color = color, textAlign = TextAlign.Center, maxLines = 2)
            if (!m.waiting) Text(holdText, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
            CompactButton(onClick = onExit) { Text(stringResource(R.string.pinpoint_exit)) }
        }
    } }
}

@Composable
fun PinpointHost(ambient: Boolean = false, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val received by PinpointStore.state.collectAsStateWithLifecycle()
    // Re-checked every second: a phone that goes silent leaves the mode without a message.
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(received) {
        while (true) {
            now = android.os.SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    val shown = received?.takeIf { now - it.atElapsed <= PinpointStore.FRESH_MS }
    if (shown != null && !ambient) PinpointScreen(shown.message, onExit = { exitPinpoint(context) }) else content()
}
