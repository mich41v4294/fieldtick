package app.fieldtick.sessions.fixtures

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Deterministic, photo-like test images (a rock on soil/grass) so screenshots look realistic. */
object SyntheticPhotos {

    enum class Scene { DUMP, MEADOW, CLOSE_UP }

    fun rock(width: Int = 1200, height: Int = 900, seed: Int = 1, scene: Scene = Scene.DUMP): Bitmap {
        val rnd = Random(seed)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val (top, bottom) = when (scene) {
            Scene.DUMP -> Color.rgb(122, 112, 98) to Color.rgb(72, 62, 52)
            Scene.MEADOW -> Color.rgb(108, 138, 72) to Color.rgb(52, 78, 38)
            Scene.CLOSE_UP -> Color.rgb(90, 84, 80) to Color.rgb(48, 44, 42)
        }
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, height.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        })
        // Gravel / grass texture.
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        repeat(1400) {
            val x = rnd.nextFloat() * width
            val y = rnd.nextFloat() * height
            val shade = rnd.nextInt(-40, 40)
            p.color = when (scene) {
                Scene.MEADOW -> Color.rgb((70 + shade).coerceIn(0, 255), (120 + shade).coerceIn(0, 255), (50 + shade / 2).coerceIn(0, 255))
                else -> Color.rgb((110 + shade).coerceIn(0, 255), (100 + shade).coerceIn(0, 255), (90 + shade).coerceIn(0, 255))
            }
            c.drawCircle(x, y, rnd.nextFloat() * width / 160f + 1.5f, p)
        }
        // The rock: an irregular polygon with radial shading.
        val cx = width * (0.45f + rnd.nextFloat() * 0.1f)
        val cy = height * (0.48f + rnd.nextFloat() * 0.08f)
        val r = minOf(width, height) * (if (scene == Scene.CLOSE_UP) 0.42f else 0.30f)
        val path = Path()
        val n = 11
        for (i in 0 until n) {
            val a = (i.toDouble() / n) * 2 * Math.PI
            val rr = r * (0.75f + rnd.nextFloat() * 0.35f)
            val x = cx + (cos(a) * rr * 1.25f).toFloat()
            val y = cy + (sin(a) * rr).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        // Shadow.
        c.save(); c.translate(r * 0.08f, r * 0.12f)
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(110, 0, 0, 0) })
        c.restore()
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(cx - r * 0.3f, cy - r * 0.35f, r * 1.6f, Color.rgb(150, 146, 140), Color.rgb(46, 44, 46), Shader.TileMode.CLAMP)
        })
        // Mineral speckles (yellow-green autunite / black pitchblende veins).
        c.save(); c.clipPath(path)
        repeat(260) {
            val x = cx + (rnd.nextFloat() - 0.5f) * r * 2.4f
            val y = cy + (rnd.nextFloat() - 0.5f) * r * 2f
            p.color = if (rnd.nextInt(4) == 0) Color.rgb(196, 214, 60) else Color.rgb(30 + rnd.nextInt(30), 30, 34)
            c.drawCircle(x, y, rnd.nextFloat() * r / 22f + 1f, p)
        }
        p.color = Color.rgb(24, 22, 26); p.strokeWidth = r / 30f; p.style = Paint.Style.STROKE
        c.drawLine(cx - r * 0.7f, cy - r * 0.1f, cx + r * 0.6f, cy + r * 0.25f, p)
        p.style = Paint.Style.FILL
        c.restore()
        return bmp
    }
}
