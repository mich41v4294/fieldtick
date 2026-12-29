package app.fieldtick.map.ui

import app.fieldtick.designsystem.levelColor
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import app.fieldtick.designsystem.FtTonalButton
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FieldTickTheme
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import app.fieldtick.map.GeoMath
import app.fieldtick.map.Guidance
import app.fieldtick.map.R
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.Navigation
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * "Navigate back to the find": distance and a simple arrow that points at the target. The arrow
 * turns on screen to the target direction ([Guidance.arrowDeg]): relative to the user's heading when
 * one is known, north-up (absolute bearing) otherwise.
 *
 * @param headingDeg device heading (compass); falls back to [MapPosition.headingDeg] (GPS course).
 *   As documented on [MapPosition.headingDeg] the compass input is magnetic-north referenced and the
 *   GPS course true-north referenced; the heading is used as given, exactly like the phone's own
 *   compass app.
 * @param accentColor e.g. the find's level colour (`levelColor(level)`).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NavigateToFindCard(
    targetName: String,
    target: LatLon,
    position: MapPosition?,
    modifier: Modifier = Modifier,
    headingDeg: Float? = position?.headingDeg,
    subtitle: String? = null,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    onClose: (() -> Unit)? = null,
    /** Spoken guidance switch (null = the card has none); [onVoiceGuidance] receives the new state. */
    voiceGuidance: Boolean? = null,
    onVoiceGuidance: (Boolean) -> Unit = {},
    /** An extra action under the card (e.g. "Mark as find" for the estimated peak); null = none. */
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    val g: Guidance? = Navigation.guidance(position, target, headingDeg)
    // Short-way-round animation of the arrow rotation (the target direction on screen).
    val last = remember { floatArrayOf(0f) }
    val unwrapped = g?.let { Navigation.continuousRotation(last[0], it.arrowDeg.toFloat()).also { v -> last[0] = v } } ?: last[0]
    val arrow by animateFloatAsState(unwrapped, spring(dampingRatio = 0.8f, stiffness = 120f), label = "navArrow")
    val distance = g?.let { GeoMath.formatDistance(it.distanceM, LocalConfiguration.current.locales[0]) } ?: ""
    val cd = describe(targetName, g, distance)

    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = MaterialShapes.Cookie9Sided.toShape(),
                color = accentColor.copy(alpha = 0.16f),
                modifier = Modifier.size(if (LocalDensity.current.fontScale >= 1.3f) 64.dp else 96.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    when {
                        g == null -> Text("–", style = MaterialTheme.typography.headlineMedium)
                        g.arrived -> Text("★", style = MaterialTheme.typography.displaySmall, color = accentColor)
                        else -> Icon(
                            MapIcons.Navigation,
                            contentDescription = null, // the merged column below describes the card
                            tint = if (g.lowConfidence) MaterialTheme.colorScheme.outline else accentColor,
                            modifier = Modifier
                                .size(if (LocalDensity.current.fontScale >= 1.3f) 36.dp else 56.dp)
                                .rotate(arrow), // up = straight ahead, clockwise toward the target
                        )
                    }
                }
            }
            Spacer(Modifier.size(16.dp))
            Column(
                Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = cd
                    },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(targetName, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(
                    when {
                        g == null -> stringResource(R.string.nav_waiting_gps)
                        g.arrived -> stringResource(R.string.nav_arrived)
                        else -> distance
                    },
                    // The distance is the hero; the waiting / arrived phrases are words, so they use the smaller headline.
                    style = (if (g == null || g.arrived) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.displaySmall).copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val dir = g?.let {
                    val line = when {
                        it.arrived -> stringResource(R.string.nav_within_accuracy)
                        it.relativeDeg != null ->
                            stringResource(R.string.nav_turn_line, turnText(it.relativeDeg), cardinal(it.bearingDeg), it.bearingDeg.roundToInt())
                        else -> stringResource(R.string.nav_head, cardinal(it.bearingDeg), it.bearingDeg.roundToInt())
                    }
                    if (it.lowConfidence) stringResource(R.string.nav_weak_gps, line) else line
                }
                if (dir != null) Text(dir, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (voiceGuidance != null) {
                IconButton(onClick = { onVoiceGuidance(!voiceGuidance) }, modifier = Modifier.size(56.dp)) {
                    Icon(
                        if (voiceGuidance) MapIcons.VolumeUp else MapIcons.VolumeOff,
                        contentDescription = stringResource(if (voiceGuidance) R.string.nav_voice_off else R.string.nav_voice_on),
                    )
                }
            }
            if (onClose != null) {
                IconButton(onClick = onClose, modifier = Modifier.size(56.dp)) {
                    Icon(MapIcons.Close, contentDescription = stringResource(R.string.nav_stop))
                }
            }
        }
        if (actionLabel != null) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.End) {
                FtTonalButton(onClick = onAction) { Text(actionLabel) }
            }
        }
        }
    }
}

/** Which way to turn for a target [rel] degrees off the heading (pure, for tests). */
internal sealed interface Turn {
    data object Straight : Turn
    data object Behind : Turn
    data class Right(val deg: Int) : Turn
    data class Left(val deg: Int) : Turn
}

internal fun turnOf(rel: Double): Turn = when {
    abs(rel) <= 15 -> Turn.Straight
    abs(rel) >= 165 -> Turn.Behind
    rel > 0 -> Turn.Right(rel.roundToInt())
    else -> Turn.Left((-rel).roundToInt())
}

@Composable
@ReadOnlyComposable
private fun turnText(rel: Double): String = when (val t = turnOf(rel)) {
    Turn.Straight -> stringResource(R.string.nav_straight)
    Turn.Behind -> stringResource(R.string.nav_behind)
    is Turn.Right -> stringResource(R.string.nav_turn_right, t.deg)
    is Turn.Left -> stringResource(R.string.nav_turn_left, t.deg)
}

@Composable
@ReadOnlyComposable
private fun cardinal(bearingDeg: Double, long: Boolean = false): String =
    stringResource(if (long) R.string.nav_cardinals_long else R.string.nav_cardinals).split(',')[GeoMath.cardinalIndex(bearingDeg)]

@Composable
@ReadOnlyComposable
private fun describe(name: String, g: Guidance?, distance: String): String = when {
    g == null -> stringResource(R.string.nav_cd_waiting, name)
    g.arrived -> stringResource(R.string.nav_cd_arrived, name)
    g.relativeDeg != null -> stringResource(R.string.nav_cd_turn, name, distance, turnText(g.relativeDeg))
    else -> stringResource(R.string.nav_cd_towards, name, distance, cardinal(g.bearingDeg, long = true))
}

@Preview(widthDp = 380)
@Composable
private fun NavigateToFindCardPreview() {
    FieldTickTheme {
        NavigateToFindCard(
            targetName = "Pitchblende pile #3",
            target = LatLon(50.0905, 12.9101),
            position = MapPosition(50.0897, 12.9090, accuracyM = 4f, headingDeg = 20f),
            subtitle = "2.4 μSv/h · ×18 background",
            onClose = {},
        )
    }
}

@Preview(widthDp = 380)
@Composable
private fun NavigateToFindCardNoHeadingPreview() {
    FieldTickTheme {
        NavigateToFindCard(
            targetName = "Detector last heard here",
            target = LatLon(50.0905, 12.9101),
            position = MapPosition(50.09048, 12.91008, accuracyM = 6f),
        )
    }
}
