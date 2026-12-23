package app.fieldtick.live.rock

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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.fieldtick.designsystem.LevelColors

/*
 * Simple vector illustrations of the two protocol geometries (no bitmap assets). Colours come from the theme, so
 * they work in dark, light and sunlight modes.
 */

/** Detector with its sensor mark pressed on the hottest spot of a bagged hand specimen. */
@Composable
fun SpecimenIllustration(description: String, modifier: Modifier = Modifier) {
    val body = MaterialTheme.colorScheme.onSurface
    val screen = MaterialTheme.colorScheme.surfaceContainerHighest
    val rock = MaterialTheme.colorScheme.tertiaryContainer
    val rockEdge = MaterialTheme.colorScheme.tertiary
    val bag = MaterialTheme.colorScheme.outline
    val mark = MaterialTheme.colorScheme.primary
    val hot = LevelColors.warning
    Canvas(modifier.fillMaxWidth().aspectRatio(2.2f).semantics { contentDescription = description }) {
        val w = size.width
        val h = size.height
        // Rock blob (lower half) inside a dashed bag outline.
        val rockPath = Path().apply {
            moveTo(w * 0.22f, h * 0.62f)
            cubicTo(w * 0.28f, h * 0.48f, w * 0.62f, h * 0.44f, w * 0.76f, h * 0.56f)
            cubicTo(w * 0.86f, h * 0.66f, w * 0.80f, h * 0.92f, w * 0.60f, h * 0.94f)
            cubicTo(w * 0.42f, h * 0.97f, w * 0.20f, h * 0.90f, w * 0.18f, h * 0.78f)
            cubicTo(w * 0.17f, h * 0.70f, w * 0.19f, h * 0.66f, w * 0.22f, h * 0.62f)
            close()
        }
        drawPath(rockPath, rock)
        drawPath(rockPath, rockEdge, style = Stroke(width = 2.5f * density))
        drawRoundRect(
            bag, Offset(w * 0.13f, h * 0.40f), Size(w * 0.74f, h * 0.58f), CornerRadius(28f * density),
            style = Stroke(width = 1.8f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f * density, 7f * density))),
        )
        // Hot spot glow where the sensor touches.
        val spot = Offset(w * 0.48f, h * 0.48f)
        drawCircle(Brush.radialGradient(listOf(hot.copy(alpha = 0.85f), hot.copy(alpha = 0f)), spot, h * 0.22f), h * 0.22f, spot)
        detector(Offset(w * 0.30f, h * 0.06f), Size(w * 0.40f, h * 0.38f), body, screen, mark, markAt = Offset(w * 0.48f, h * 0.40f))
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
        // The rock "seen" by the detector: half-space below, ~30 cm deep.
        val c = Offset(w * 0.5f, top)
        drawArc(field, 0f, 180f, true, Offset(c.x - h * 0.42f, c.y - h * 0.42f), Size(h * 0.84f, h * 0.84f))
        detector(Offset(w * 0.30f, top - h * 0.20f), Size(w * 0.40f, h * 0.20f), body, screen, mark, markAt = Offset(w * 0.5f, top - h * 0.02f), flat = true)
    }
}

private fun DrawScope.detector(topLeft: Offset, s: Size, body: androidx.compose.ui.graphics.Color, screen: androidx.compose.ui.graphics.Color, mark: androidx.compose.ui.graphics.Color, markAt: Offset, flat: Boolean = false) {
    val r = CornerRadius(minOf(s.width, s.height) * 0.28f)
    drawRoundRect(body, topLeft, s, r)
    val inset = minOf(s.width, s.height) * 0.18f
    val scrW = if (flat) s.width * 0.42f else s.width * 0.5f
    drawRoundRect(screen, Offset(topLeft.x + inset, topLeft.y + inset), Size(scrW, s.height - 2 * inset), CornerRadius(r.x * 0.5f))
    // Sensor mark: ring + cross.
    val m = 9f * density
    drawCircle(mark, m * 1.25f, markAt)
    drawCircle(body, m * 0.95f, markAt)
    drawLine(mark, Offset(markAt.x - m, markAt.y), Offset(markAt.x + m, markAt.y), 2.5f * density)
    drawLine(mark, Offset(markAt.x, markAt.y - m), Offset(markAt.x, markAt.y + m), 2.5f * density)
}
