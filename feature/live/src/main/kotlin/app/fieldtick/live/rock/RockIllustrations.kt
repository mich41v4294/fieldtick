package app.fieldtick.live.rock

import app.fieldtick.designsystem.levelColor
import app.fieldtick.model.AlarmLevel
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/*
 * Simple vector illustrations of the two protocol geometries (no bitmap assets). Colours come from the theme, so
 * they work in dark, light and sunlight modes.
 */

// On a RadiaCode (~12 cm long), the CsI(Tl) crystal sits on the rear face roughly 1 cm from the short tip (~14–18%).
private const val SENSOR_X_FRACTION = 0.16f

/** Detector with its sensor mark pressed on the hottest spot of a bagged hand specimen. */
@Composable
fun SpecimenIllustration(description: String, modifier: Modifier = Modifier) {
    val body = MaterialTheme.colorScheme.onSurface
    val screen = MaterialTheme.colorScheme.surfaceContainerHighest
    val rock = MaterialTheme.colorScheme.tertiaryContainer
    val rockEdge = MaterialTheme.colorScheme.tertiary
    val bag = MaterialTheme.colorScheme.outline
    val mark = MaterialTheme.colorScheme.primary
    val hot = levelColor(AlarmLevel.WARNING)
    Canvas(modifier.fillMaxWidth().aspectRatio(2.2f).semantics { contentDescription = description }) {
        val w = size.width
        val h = size.height
        // Rock blob (lower half) inside a dashed bag outline; highest crest sits at ~(0.44w, 0.40h).
        val rockPath = Path().apply {
            moveTo(w * 0.20f, h * 0.56f)
            cubicTo(w * 0.26f, h * 0.37f, w * 0.54f, h * 0.35f, w * 0.66f, h * 0.50f)
            cubicTo(w * 0.72f, h * 0.60f, w * 0.68f, h * 0.84f, w * 0.52f, h * 0.86f)
            cubicTo(w * 0.38f, h * 0.88f, w * 0.20f, h * 0.82f, w * 0.18f, h * 0.71f)
            cubicTo(w * 0.17f, h * 0.63f, w * 0.18f, h * 0.59f, w * 0.20f, h * 0.56f)
            close()
        }
        drawPath(rockPath, rock)
        drawPath(rockPath, rockEdge, style = Stroke(width = 2.5f * density))
        drawRoundRect(
            bag, Offset(w * 0.14f, h * 0.34f), Size(w * 0.60f, h * 0.57f), CornerRadius(h * 0.24f),
            style = Stroke(width = 1.8f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f * density, 7f * density))),
        )
        // Hot spot glow where the rear-face sensor near the left tip touches the bagged rock crest.
        val detTopLeft = Offset(w * 0.35f, h * 0.10f)
        val detSize = Size(w * 0.50f, h * 0.22f)
        val spot = Offset(detTopLeft.x + detSize.width * SENSOR_X_FRACTION, h * 0.39f)
        drawCircle(Brush.radialGradient(listOf(hot.copy(alpha = 0.85f), hot.copy(alpha = 0f)), spot, h * 0.22f), h * 0.22f, spot)
        detector(detTopLeft, detSize, body, screen, mark)
    }
}

/** Detector lying flat on a large rock face (2π "infinite source" geometry). */
@Composable
fun OutcropIllustration(description: String, modifier: Modifier = Modifier) {
    val body = MaterialTheme.colorScheme.onSurface
    val screen = MaterialTheme.colorScheme.surfaceContainerHighest
    val rock = MaterialTheme.colorScheme.tertiaryContainer
    val rockEdge = MaterialTheme.colorScheme.tertiary
    val mark = MaterialTheme.colorScheme.primary
    val field = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    Canvas(modifier.fillMaxWidth().aspectRatio(2.2f).semantics { contentDescription = description }) {
        val w = size.width
        val h = size.height
        val top = h * 0.55f
        drawRect(rock, Offset(0f, top), Size(w, h - top))
        drawLine(rockEdge, Offset(0f, top), Offset(w, top), 3f * density)
        // Hatching = rock mass.
        clipRect(0f, top, w, h) {
            var x = -h
            while (x < w) {
                drawLine(rockEdge.copy(alpha = 0.35f), Offset(x, h), Offset(x + (h - top), top), 1.5f * density)
                x += 22f * density
            }
        }
        // The rock "seen" by the detector: half-space below the rear-face crystal, ~30 cm deep.
        val detSize = Size(w * 0.50f, h * 0.22f)
        val detTopLeft = Offset(w * 0.30f, top - detSize.height)
        val c = Offset(detTopLeft.x + detSize.width * SENSOR_X_FRACTION, top)
        val arcR = h * 0.42f
        drawArc(field, 0f, 180f, true, Offset(c.x - arcR, c.y - arcR), Size(arcR * 2, arcR * 2))
        detector(detTopLeft, detSize, body, screen, mark)
    }
}

private fun DrawScope.detector(topLeft: Offset, s: Size, body: Color, screen: Color, mark: Color) {
    val r = CornerRadius(s.height * 0.30f)
    drawRoundRect(body, topLeft, s, r)
    // Display on the front (top) face toward the left tip: slim bezel strip along the upper edge.
    val scrH = s.height * 0.22f
    drawRoundRect(
        screen,
        Offset(topLeft.x + s.width * 0.09f, topLeft.y + s.height * 0.11f),
        Size(s.width * 0.42f, scrH),
        CornerRadius(scrH * 0.45f),
    )
    // Sensor mark (ring + cross) on the rear (bottom) face near the left tip.
    val markAt = Offset(topLeft.x + s.width * SENSOR_X_FRACTION, topLeft.y + s.height)
    val m = s.height * 0.28f
    val stroke = maxOf(1.2f * density, m * 0.28f)
    drawCircle(mark, m * 1.25f, markAt)
    drawCircle(body, m * 0.92f, markAt)
    drawLine(mark, Offset(markAt.x - m, markAt.y), Offset(markAt.x + m, markAt.y), stroke)
    drawLine(mark, Offset(markAt.x, markAt.y - m), Offset(markAt.x, markAt.y + m), stroke)
}
