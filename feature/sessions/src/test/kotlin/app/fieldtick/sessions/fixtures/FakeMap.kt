package app.fieldtick.sessions.fixtures

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import app.fieldtick.sessions.playback.LocalSessionPlayback
import app.fieldtick.sessions.playback.PlaybackMath
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.sin

/** Stand-in for the caller-provided map slot: a topo-ish background and a dose-coloured track. */
@Composable
fun FakeMap(modifier: Modifier) {
    val playback = LocalSessionPlayback.current
    val cursor = playback?.cursorMs
    val fraction = if (cursor != null) PlaybackMath.fraction(cursor, playback.data.startMs, playback.data.endMs) else null
    Canvas(modifier) {
        drawRect(Color(0xFFE8EDDF))
        for (i in 0 until 9) {
            val p = Path()
            for (x in 0..40) {
                val xx = size.width * x / 40f
                val yy = size.height * (0.1f + i * 0.11f) + 14f * sin(x / 5f + i).toFloat()
                if (x == 0) p.moveTo(xx, yy) else p.lineTo(xx, yy)
            }
            drawPath(p, Color(0xFFC9B99A), style = Stroke(2f))
        }
        drawLine(Color(0xFF9FB8D9), Offset(0f, size.height * 0.8f), Offset(size.width, size.height * 0.6f), 10f)
        val colors = listOf(Color(0xFF2E7D5B), Color(0xFF2E7D5B), Color(0xFFC77700), Color(0xFFD84315), Color(0xFFC77700), Color(0xFF2E7D5B))
        var prev = Offset(size.width * 0.1f, size.height * 0.75f)
        for (i in 1..30) {
            val next = Offset(size.width * (0.1f + i * 0.027f), size.height * (0.75f - 0.45f * sin(i / 9f).toFloat()))
            drawLine(colors[(i / 5).coerceAtMost(colors.lastIndex)], prev, next, 10f, StrokeCap.Round)
            prev = next
        }
        // The playback marker rides the same polyline.
        if (fraction != null) {
            val i = fraction * 30
            val p = Offset(size.width * (0.1f + i * 0.027f), size.height * (0.75f - 0.45f * sin(i / 9f).toFloat()))
            drawCircle(Color.White, 16f, p)
            drawCircle(Color(0xFF1A5FB4), 11f, p)
        }
    }
}
