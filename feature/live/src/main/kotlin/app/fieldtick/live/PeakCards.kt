package app.fieldtick.live

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingDown
import androidx.compose.material.icons.automirrored.rounded.TrendingFlat
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.AddLocationAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.designsystem.FtTonalButton

private fun sideText(side: PeakSideUi?): Int = when (side) {
    PeakSideUi.BEHIND -> R.string.live_peak_behind
    PeakSideUi.AHEAD -> R.string.live_peak_ahead
    PeakSideUi.LEFT -> R.string.live_peak_left
    PeakSideUi.RIGHT -> R.string.live_peak_right
    null -> R.string.live_peak_away
}

/** "Peak about 6 m behind you": the sentence of the card, the announcement and the content description. */
@Composable
internal fun peakHeadline(e: PeakEstimateUi): String = stringResource(sideText(e.side), LiveFormat.distance(e.distanceM.coerceAtLeast(1.0)))

@Composable
private fun unavailableText(u: PeakUnavailableUi): String = stringResource(
    when (u) {
        PeakUnavailableUi.TOO_LITTLE_DATA -> R.string.live_peak_na_data
        PeakUnavailableUi.POOR_GPS -> R.string.live_peak_na_gps
        PeakUnavailableUi.STATIONARY -> R.string.live_peak_na_still
        PeakUnavailableUi.NO_PEAK -> R.string.live_peak_na_nopeak
        PeakUnavailableUi.TOO_UNCERTAIN -> R.string.live_peak_na_uncertain
    },
)

/**
 * The peak locator's card: where the maximum of the last hotspot was, as an estimate, with the next steps. Shown while
 * an estimate exists, or briefly with the reason when an on-demand request found nothing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PeakCard(peak: PeakUiState, actions: LiveActions, modifier: Modifier = Modifier) {
    val e = peak.estimate
    val u = peak.unavailable
    if (!peak.enabled || (e == null && u == null)) return
    val tokens = LocalLiveTokens.current
    LiveCard(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.tertiaryContainer) {
        Column(Modifier.padding(tokens.pad), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.MyLocation, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onTertiaryContainer)
                val headline = if (e != null) peakHeadline(e) else stringResource(R.string.live_peak_na_title)
                val detail = if (e != null) {
                    val within = stringResource(R.string.live_peak_estimated, LiveFormat.distance(e.radiusM.coerceAtLeast(1.0)))
                    if (e.inside) within + " " + stringResource(R.string.live_peak_inside) else within
                } else unavailableText(u!!)
                Column(
                    Modifier.weight(1f).semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = "$headline. $detail"
                    },
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(headline, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.semantics { heading() })
                    Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
                }
                IconButton(onClick = actions.onPeakDismiss, modifier = Modifier.size(tokens.touch)) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.live_peak_dismiss), tint = MaterialTheme.colorScheme.onTertiaryContainer)
                }
            }
            if (e != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = actions.onPeakNavigate, modifier = Modifier.heightIn(min = tokens.touch)) {
                        Icon(Icons.Rounded.Navigation, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.live_peak_navigate))
                    }
                    FilledTonalButton(onClick = actions.onPinpointStart, modifier = Modifier.heightIn(min = tokens.touch)) {
                        Icon(Icons.Rounded.MyLocation, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.live_peak_pinpoint))
                    }
                    FtTonalButton(onClick = actions.onPeakMarkFind, modifier = Modifier.heightIn(min = tokens.touch)) {
                        Icon(Icons.Rounded.AddLocationAlt, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.live_peak_mark))
                    }
                }
            } else {
                Row(Modifier.align(Alignment.End)) {
                    FtTonalButton(onClick = actions.onPeakLocate, modifier = Modifier.heightIn(min = tokens.touch)) {
                        Text(stringResource(R.string.live_peak_retry))
                    }
                }
            }
        }
    }
}

/**
 * The pinpoint mode: a full-screen overlay over Live. The reading as a share of the peak that raised the alarm, the
 * best share since the last reset (peak hold), a hotter/colder cue and, optionally, a pitch that follows the reading.
 */
@Composable
internal fun PinpointScreen(state: LiveUiState, actions: LiveActions, modifier: Modifier = Modifier) {
    val p = state.peak.pinpoint ?: return
    val tokens = LocalLiveTokens.current
    val unit = state.display.doseRateUnit
    val scheme = MaterialTheme.colorScheme
    val hot = p.atPeak && !p.waiting
    Surface(modifier.fillMaxSize(), color = scheme.surface) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(tokens.pad),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.live_pinpoint_title),
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                FtTonalButton(onClick = actions.onPinpointExit, modifier = Modifier.heightIn(min = tokens.touch)) {
                    Icon(Icons.Rounded.Close, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.live_pinpoint_exit))
                }
            }
            // The number: share of the episode peak. Not a live region (it changes twice a second); the trend label is.
            val percentText = if (p.waiting) "–" else "${p.percent}\u00A0%"
            val percentCd = if (p.waiting) "" else stringResource(R.string.live_pinpoint_percent_cd, p.percent)
            Text(
                percentText,
                style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum", fontSize = 96.sp),
                fontWeight = FontWeight.Bold,
                color = if (hot) scheme.tertiary else scheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { contentDescription = percentCd },
            )
            Text(
                stringResource(R.string.live_pinpoint_of_peak),
                style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant,
            )
            PinpointBar(p, hot)
            val trendText = when {
                p.waiting -> stringResource(R.string.live_pinpoint_waiting)
                hot -> stringResource(R.string.live_pinpoint_at_peak)
                p.trend == PinpointTrendUi.HOTTER -> stringResource(R.string.live_pinpoint_hotter)
                p.trend == PinpointTrendUi.COLDER -> stringResource(R.string.live_pinpoint_colder)
                else -> stringResource(R.string.live_pinpoint_steady)
            }
            val trendIcon = when (p.trend) {
                PinpointTrendUi.HOTTER -> Icons.AutoMirrored.Rounded.TrendingUp
                PinpointTrendUi.COLDER -> Icons.AutoMirrored.Rounded.TrendingDown
                PinpointTrendUi.STEADY -> Icons.AutoMirrored.Rounded.TrendingFlat
            }
            val trendColor by animateColorAsState(
                when {
                    hot || p.trend == PinpointTrendUi.HOTTER -> scheme.tertiary
                    p.trend == PinpointTrendUi.COLDER -> scheme.secondary
                    else -> scheme.onSurfaceVariant
                },
                label = "pinpointTrend",
            )
            Row(
                Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite; contentDescription = trendText },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!p.waiting) Icon(trendIcon, null, Modifier.size(36.dp), tint = trendColor)
                Text(trendText, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = trendColor)
            }
            if (!p.waiting) {
                val hold = p.holdDoseRateMicroSvH?.let { LiveFormat.doseRateText(it, unit) } ?: (LiveFormat.cps(p.holdCps) + "\u00A0cps")
                Text(
                    stringResource(R.string.live_pinpoint_hold, hold, p.holdPercent),
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = scheme.onSurface, textAlign = TextAlign.Center,
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.live_pinpoint_sound), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                val soundCd = stringResource(R.string.live_pinpoint_sound_cd)
                Switch(checked = p.audio, onCheckedChange = actions.onPinpointAudioChange, modifier = Modifier.semantics { contentDescription = soundCd })
            }
            Text(stringResource(R.string.live_pinpoint_hint), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = actions.onPinpointResetHold, modifier = Modifier.weight(1f).heightIn(min = tokens.touch)) {
                    Icon(Icons.Rounded.RestartAlt, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.live_pinpoint_reset))
                }
                Button(onClick = actions.onPinpointMarkFind, modifier = Modifier.weight(1f).heightIn(min = tokens.touch)) {
                    Icon(Icons.Rounded.AddLocationAlt, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.live_pinpoint_mark))
                }
            }
        }
    }
}

/** The share of the peak as a bar with a tick at the peak hold. */
@Composable
private fun PinpointBar(p: PinpointUi, hot: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val fill by animateFloatAsState(p.barFill, label = "pinpointFill")
    val holdFraction = (p.holdPercent / 100f).coerceIn(0f, 1f)
    val track = scheme.surfaceContainerHighest
    Box(
        Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(20.dp)).background(track).clearAndSetSemantics { },
    ) {
        Box(
            Modifier.fillMaxHeight().fillMaxWidth(fill.coerceIn(0f, 1f)).background(if (hot) scheme.tertiary else scheme.primary),
        )
        if (!p.waiting && p.holdPercent > 0) {
            Row(Modifier.fillMaxSize()) {
                if (holdFraction > 0f) Spacer(Modifier.weight(holdFraction.coerceAtLeast(0.001f)))
                Box(Modifier.width3dp().fillMaxHeight().background(scheme.onSurface))
                if (holdFraction < 1f) Spacer(Modifier.weight((1f - holdFraction).coerceAtLeast(0.001f)))
            }
        }
    }
}

private fun Modifier.width3dp(): Modifier = this.then(Modifier.size(3.dp, 40.dp))
