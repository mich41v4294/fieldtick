package app.fieldtick.map.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FieldTickTheme
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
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
 * "Navigate back to the find": distance and a compass whose needle physically points at the target.
 * The dial turns with the user's heading so its N mark sits where north is; without a heading the
 * whole compass is north-up and the needle shows the absolute bearing.
 *
 * @param headingDeg device heading (compass); falls back to [MapPosition.headingDeg] (GPS course).
 *   As documented on [MapPosition.headingDeg] the compass input is magnetic-north referenced and the
 *   GPS course true-north referenced; the compass uses the heading as given, exactly like the
 *   phone's own compass app.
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
    // Short-way-round animation of the compass needle (the target direction on screen).
    val last = remember { floatArrayOf(0f) }
    val unwrapped = g?.let { Navigation.continuousRotation(last[0], it.arrowDeg.toFloat()).also { v -> last[0] = v } } ?: last[0]
    val needle by animateFloatAsState(unwrapped, spring(dampingRatio = 0.8f, stiffness = 120f), label = "compassNeedle")
    // The dial turns the other way so its N mark sits where north is relative to the facing
    // (0° without a heading: the compass is then north-up, like the old arrow).
    val lastDial = remember { floatArrayOf(0f) }
    val dialUnwrapped = Navigation.continuousRotation(lastDial[0], compassDialDeg(headingDeg)).also { lastDial[0] = it }
    val dial by animateFloatAsState(dialUnwrapped, spring(dampingRatio = 0.8f, stiffness = 120f), label = "compassDial")
    val distance = g?.let { GeoMath.formatDistance(it.distanceM, LocalConfiguration.current.locales[0]) } ?: ""
    val cd = describe(targetName, g, distance)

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
                        else -> NavigateCompass(
                            dialDeg = dial,
                            needleDeg = needle,
                            needleColor = if (g.lowConfidence) MaterialTheme.colorScheme.outline else accentColor,
                            modifier = Modifier.size(64.dp),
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
                Text(targetName, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(
                    when {
                        g == null -> stringResource(R.string.nav_waiting_gps)
                        g.arrived -> stringResource(R.string.nav_arrived)
                        else -> distance
                    },
                    style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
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
            if (onClose != null) {
                IconButton(onClick = onClose, modifier = Modifier.size(56.dp)) {
                    Icon(MapIcons.Close, contentDescription = stringResource(R.string.nav_stop))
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

/**
 * Compass dial rotation: north sits at −heading relative to the way the user faces. Without a
 * heading (or with a non-finite one) the compass is north-up: 0°.
 */
internal fun compassDialDeg(headingDeg: Float?): Float = 0f - (headingDeg?.takeIf { it.isFinite() } ?: 0f)

/**
 * A small compass: the dial (ring, ticks, N mark) turns with the user's heading so the N mark sits
 * where north is, and the two-tone needle physically points at the target. [needleDeg] is the
 * target direction on screen — [Guidance.arrowDeg]: relative to the heading when known, absolute
 * otherwise. Drawn pointing up at 0°, clockwise like [Guidance] bearings.
 */
@Composable
internal fun NavigateCompass(
    dialDeg: Float,
    needleDeg: Float,
    needleColor: Color,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val ring = cs.outline
    val tick = cs.outlineVariant
    val hub = cs.surfaceContainerHigh
    Canvas(modifier) {
        val r = size.minDimension / 2f
        val cx = size.width / 2f
        val cy = size.height / 2f
        rotate(dialDeg) {
            drawCircle(ring, radius = r * 0.94f, style = Stroke(width = 1.5.dp.toPx()))
            // Eight ticks; the north one is longer and takes the needle's colour.
            for (i in 0 until 8) {
                val a = Math.toRadians(45.0 * i)
                val sin = kotlin.math.sin(a).toFloat()
                val cos = kotlin.math.cos(a).toFloat()
                val inner = if (i == 0) r * 0.66f else r * 0.78f
                drawLine(
                    if (i == 0) needleColor else tick,
                    Offset(cx + inner * sin, cy - inner * cos),
                    Offset(cx + r * 0.9f * sin, cy - r * 0.9f * cos),
                    strokeWidth = if (i == 0) 2.dp.toPx() else 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }
        rotate(needleDeg) {
            val w = r * 0.16f
            val len = r * 0.6f
            drawPath(
                Path().apply {
                    moveTo(cx, cy - len); lineTo(cx + w, cy); lineTo(cx - w, cy); close()
                },
                needleColor,
            )
            drawPath(
                Path().apply {
                    moveTo(cx, cy + len); lineTo(cx + w, cy); lineTo(cx - w, cy); close()
                },
                ring,
            )
            drawCircle(hub, radius = r * 0.09f, center = Offset(cx, cy))
        }
    }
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
