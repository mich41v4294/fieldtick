package app.fieldtick.map.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import app.fieldtick.map.Guidance
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.Navigation
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * "Navigate back to the find": distance and an arrow pointing to the target, relative to the
 * phone/watch heading when known (otherwise a north-up arrow with the compass direction).
 *
 * @param headingDeg device heading (compass); falls back to [MapPosition.headingDeg] (GPS course).
 * @param accentColor e.g. the find's level colour (`LevelColors.of(level)`).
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
) {
    val g: Guidance? = Navigation.guidance(position, target, headingDeg)
    // Short-way-round animation of the arrow.
    val last = remember { floatArrayOf(0f) }
    val unwrapped = g?.let { Navigation.continuousRotation(last[0], it.arrowDeg.toFloat()).also { v -> last[0] = v } } ?: last[0]
    val angle by animateFloatAsState(unwrapped, spring(dampingRatio = 0.8f, stiffness = 120f), label = "arrow")

    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = MaterialShapes.Cookie9Sided.toShape(),
                color = accentColor.copy(alpha = 0.16f),
                modifier = Modifier.size(96.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    when {
                        g == null -> Text("–", style = MaterialTheme.typography.headlineMedium)
                        g.arrived -> Text("★", style = MaterialTheme.typography.displaySmall, color = accentColor)
                        else -> Icon(
                            MapIcons.Navigation,
                            contentDescription = null,
                            tint = if (g.lowConfidence) MaterialTheme.colorScheme.outline else accentColor,
                            modifier = Modifier.size(64.dp).rotate(angle),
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
                        contentDescription = describe(targetName, g)
                    },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(targetName, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(
                    when {
                        g == null -> "Waiting for GPS…"
                        g.arrived -> "You're there"
                        else -> g.distanceText
                    },
                    style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val dir = g?.let {
                    when {
                        it.arrived -> "Within GPS accuracy"
                        it.relativeDeg != null -> "${turnText(it.relativeDeg)} · ${it.cardinal} ${it.bearingDeg.roundToInt()}°"
                        else -> "Head ${it.cardinal} (${it.bearingDeg.roundToInt()}°) · arrow is north-up"
                    } + if (it.lowConfidence) " · weak GPS" else ""
                }
                if (dir != null) Text(dir, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (onClose != null) {
                IconButton(onClick = onClose, modifier = Modifier.size(56.dp)) {
                    Icon(MapIcons.Close, contentDescription = "Stop navigating")
                }
            }
        }
    }
}

internal fun turnText(rel: Double): String = when {
    abs(rel) <= 15 -> "Straight ahead"
    abs(rel) >= 165 -> "Behind you"
    rel > 0 -> "Turn right ${rel.roundToInt()}°"
    else -> "Turn left ${(-rel).roundToInt()}°"
}

private fun describe(name: String, g: Guidance?): String = when {
    g == null -> "$name. Waiting for GPS."
    g.arrived -> "$name. You are there."
    g.relativeDeg != null -> "$name, ${g.distanceText}, ${turnText(g.relativeDeg)}."
    else -> "$name, ${g.distanceText}, towards ${g.cardinal}."
}

@Preview(widthDp = 380)
@Composable
private fun NavigateToFindCardPreview() {
    FieldTickTheme {
        NavigateToFindCard(
            targetName = "Pitchblende pile #3",
            target = LatLon(50.0905, 12.9101),
            position = MapPosition(50.0897, 12.9090, accuracyM = 4f, headingDeg = 20f),
            subtitle = "2.4 µSv/h · ×18 background",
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
