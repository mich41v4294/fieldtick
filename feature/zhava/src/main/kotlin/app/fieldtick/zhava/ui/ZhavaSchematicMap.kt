package app.fieldtick.zhava.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon

/**
 * Canvas stand-in for the MapLibre map in previews and Robolectric screenshots (no GL there):
 * a paper-like background with contour-ish lines, the places, stations, route and selection.
 */
@Composable
fun ZhavaSchematicMap(p: ZhavaMapParams, modifier: Modifier = Modifier) {
    val bg = MaterialTheme.colorScheme.surfaceContainerHigh
    val line = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val water = Color(0xFF8AB4D8).copy(alpha = 0.45f)
    val all = p.points.map { LatLon(it.lat, it.lon) } + p.stations.map { LatLon(it.lat, it.lon) } +
        (p.routeSamples?.map { LatLon(it.lat, it.lon) } ?: emptyList()) + listOfNotNull(p.position?.let { LatLon(it.lat, it.lon) })
    val box = (GeoBounds.of(all) ?: GeoBounds(49.5, 14.0, 50.2, 15.0)).let {
        val padLat = (it.north - it.south).coerceAtLeast(0.004) * 0.12
        val padLon = (it.east - it.west).coerceAtLeast(0.006) * 0.12
        GeoBounds(it.south - padLat, it.west - padLon, it.north + padLat, it.east + padLon)
    }
    Canvas(modifier.background(bg)) {
        fun xy(lat: Double, lon: Double) = Offset(
            ((lon - box.west) / (box.east - box.west) * size.width).toFloat(),
            ((box.north - lat) / (box.north - box.south) * size.height).toFloat(),
        )
        // Decorative terrain: gentle curves and a river.
        for (i in 0 until 9) {
            val y0 = size.height * (i + 0.5f) / 9f
            val path = Path().apply {
                moveTo(0f, y0)
                cubicTo(size.width * 0.3f, y0 - 40f, size.width * 0.6f, y0 + 50f, size.width, y0 - 10f)
            }
            drawPath(path, line, style = Stroke(width = 2f))
        }
        val river = Path().apply {
            moveTo(0f, size.height * 0.72f)
            cubicTo(size.width * 0.35f, size.height * 0.6f, size.width * 0.55f, size.height * 0.92f, size.width, size.height * 0.78f)
        }
        drawPath(river, water, style = Stroke(width = 14f, cap = StrokeCap.Round))

        p.routeSamples?.let { s ->
            for (i in 1 until s.size) {
                val a = xy(s[i - 1].lat, s[i - 1].lon)
                val b = xy(s[i].lat, s[i].lon)
                drawLine(Color.White, a, b, strokeWidth = 12f, cap = StrokeCap.Round)
                drawLine(Color(p.colors.argb(maxOf(s[i - 1].microSvH, s[i].microSvH))), a, b, strokeWidth = 7f, cap = StrokeCap.Round)
            }
        }
        p.selectedLatLon?.let { s ->
            val c = xy(s.lat, s.lon)
            drawCircle(Color(0x381A73E8), radius = 46f, center = c)
            drawCircle(Color(0xFF1A73E8), radius = 46f, center = c, style = Stroke(width = 5f))
        }
        if (p.heatmap) {
            for (pt in p.points) {
                val c = xy(pt.lat, pt.lon)
                drawCircle(Color(p.colors.argb(pt.reading.microSvH)).copy(alpha = 0.16f), radius = 70f, center = c)
            }
        }
        for (pt in p.points) {
            val c = xy(pt.lat, pt.lon)
            drawCircle(Color.White, radius = if (pt.hasPhoto) 19f else 17f, center = c)
            drawCircle(Color(p.colors.argb(pt.reading.microSvH)), radius = 13f, center = c)
        }
        for (st in p.stations) {
            val c = xy(st.lat, st.lon)
            drawCircle(Color.White, radius = 26f, center = c)
            drawCircle(Color(0xFF1A73E8), radius = 26f, center = c, style = Stroke(width = 6f))
            drawCircle(Color(p.colors.argb(st.latest?.microSvH)), radius = 14f, center = c)
        }
        p.position?.let { me ->
            val c = xy(me.lat, me.lon)
            drawCircle(Color(0x331A73E8), radius = 40f, center = c)
            drawCircle(Color.White, radius = 20f, center = c)
            drawCircle(Color(0xFF1A73E8), radius = 14f, center = c)
        }
    }
}
