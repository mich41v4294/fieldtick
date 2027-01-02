package app.fieldtick.readme

import java.awt.AlphaComposite
import java.awt.Color
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Composes the README images from the raw Robolectric captures:
 * phones get a device frame and a soft shadow, watch screens a round case with a bezel, the share
 * card rounded corners, and two hero banners (light and dark) combine four phones and the watch.
 *
 * Usage: `Composer <rawDir> <outDir> <emulatorCaptureDir>` (raw files are found by name anywhere under rawDir;
 * the watch-face captures come from the emulator directory).
 * Deterministic: no text, no fonts, own resampling, blur and palette quantisation.
 */
fun main(args: Array<String>) {
    require(args.size == 3) { "usage: Composer <rawDir> <outDir> <emulatorCaptureDir>" }
    val raw = File(args[0])
    val out = File(args[1]).apply { mkdirs() }
    val all = raw.walkTopDown().filter { it.isFile && it.extension == "png" }.toList()
    all.groupBy { it.nameWithoutExtension }.filterValues { it.size > 1 }.forEach { (name, dupes) ->
        error("raw screenshot '$name' was rendered by more than one module: $dupes")
    }
    val files = all.associateBy { it.nameWithoutExtension }
    fun load(name: String): BufferedImage {
        val f = files[name] ?: error("missing raw screenshot '$name' under $raw: run ./gradlew readmeScreenshots")
        return toArgb(ImageIO.read(f))
    }

    // Grid images: raw name -> output name.
    val phones = linkedMapOf(
        "phone_live_calm" to "phone-live",
        "phone_live_hotspot_dark" to "phone-live-hotspot",
        "phone_map" to "phone-map",
        "phone_spectrum" to "phone-spectrum",
        "phone_spectrum_hint_dark" to "phone-spectrum-hint",
        "phone_rock_result" to "phone-rock-result",
        "phone_finds" to "phone-finds",
        "phone_session_detail" to "phone-session",
        "phone_detector_details_dark" to "phone-detector",
        "phone_settings" to "phone-settings",
        "phone_live_hotspot_cs" to "phone-live-cs",
    )
    val watches = linkedMapOf(
        "watch_live" to "watch-live",
        "watch_actions" to "watch-actions",
        "watch_alarm" to "watch-alarm",
        "watch_tile" to "watch-tile",
    )
    // The Watch Face Format faces cannot be rendered in Robolectric: their raw images are emulator captures
    // (tools/wff-shots.sh) kept in docs/screenshots/emulator, named watch_face_<flavour>[_variant].png for every face
    // flavour of :wear-watchface, and framed exactly like the others (output watch-face-<flavour>[-variant].png).
    val emulatorDir = File(args[2])
    val emulatorShots = emulatorDir.listFiles { f -> f.isFile && f.extension == "png" && f.name.startsWith("watch_face_") }
        .orEmpty().sortedBy { it.name }
        .associate { it.nameWithoutExtension to it.nameWithoutExtension.replace('_', '-') }
    require(emulatorShots.isNotEmpty()) { "no watch-face captures in $emulatorDir: run tools/wff-shots.sh <serial>" }
    val written = mutableListOf<File>()
    for ((src, dst) in phones) written += Png.write(Frames.phone(load(src), GRID_PHONE_WIDTH), File(out, "$dst.png"))
    for ((src, dst) in watches) written += Png.write(Frames.watch(load(src), GRID_WATCH_DIAMETER), File(out, "$dst.png"))
    for ((src, dst) in emulatorShots) {
        val f = File(emulatorDir, "$src.png")
        written += Png.write(Frames.watch(toArgb(ImageIO.read(f)), GRID_WATCH_DIAMETER), File(out, "$dst.png"))
    }
    written += Png.write(Frames.card(load("card_find_share"), GRID_CARD_WIDTH), File(out, "card-find.png"))

    for (dark in listOf(false, true)) {
        val suffix = if (dark) "_dark" else ""
        val heroPhones = listOf("phone_live_calm", "phone_map", "phone_spectrum", "phone_finds").map { load(it + suffix) }
        written += Png.write(Hero.compose(heroPhones, load("watch_live"), dark), File(out, if (dark) "hero-dark.png" else "hero-light.png"))
    }

    // Remove images this version no longer produces.
    out.listFiles { f -> f.extension == "png" && written.none { it.name == f.name } }?.forEach { it.delete() }
    val total = written.sumOf { it.length() }
    written.forEach { println("  %-28s %4d KB".format(it.name, (it.length() + 512) / 1024)) }
    println("README screenshots: ${written.size} images, ${(total + 512) / 1024} KB total -> $out")
}

private const val GRID_PHONE_WIDTH = 400
private const val GRID_WATCH_DIAMETER = 320
private const val GRID_CARD_WIDTH = 400

internal fun toArgb(img: BufferedImage): BufferedImage {
    if (img.type == BufferedImage.TYPE_INT_ARGB) return img
    val out = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_ARGB)
    out.createGraphics().apply { drawImage(img, 0, 0, null); dispose() }
    return out
}

internal fun BufferedImage.graphics2d(): Graphics2D = createGraphics().apply {
    setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
}

/** Device frames. Each returns an image with a transparent margin that holds the shadow. */
internal object Frames {
    private val body = Color(0x1C, 0x1F, 0x1B)
    private val edge = Color(0x4A, 0x50, 0x48)
    private val camera = Color(0x08, 0x09, 0x08)

    /** A phone: [screen] scaled to [screenWidth], rounded, inside a slim dark body. */
    fun phone(screen: BufferedImage, screenWidth: Int): BufferedImage {
        val s = Image.resize(screen, screenWidth, (screen.height.toDouble() * screenWidth / screen.width).roundToInt())
        val k = screenWidth / 400.0
        val bezel = (11 * k).roundToInt()
        val screenR = 34 * k
        val bodyR = screenR + bezel
        val pad = (30 * k).roundToInt()
        val bw = s.width + 2 * bezel
        val bh = s.height + 2 * bezel
        val img = BufferedImage(bw + 2 * pad, bh + 2 * pad, BufferedImage.TYPE_INT_ARGB)
        val bodyShape = RoundRectangle2D.Double(pad.toDouble(), pad.toDouble(), bw.toDouble(), bh.toDouble(), 2 * bodyR, 2 * bodyR)
        Shadow.cast(img, bodyShape, blur = 14 * k, dy = 10 * k, alpha = 0.30)
        val g = img.graphics2d()
        g.color = body
        g.fill(bodyShape)
        g.color = edge
        g.stroke = java.awt.BasicStroke((1.6 * k).toFloat())
        g.draw(RoundRectangle2D.Double(pad + 0.8 * k, pad + 0.8 * k, bw - 1.6 * k, bh - 1.6 * k, 2 * bodyR - 1.6 * k, 2 * bodyR - 1.6 * k))
        val screenShape = RoundRectangle2D.Double(0.0, 0.0, s.width.toDouble(), s.height.toDouble(), 2 * screenR, 2 * screenR)
        g.drawImage(Image.masked(s, screenShape), pad + bezel, pad + bezel, null)
        // Punch-hole camera, centred in the status bar (18 dp of the 892 dp screen).
        val cy = pad + bezel + s.height * (18.0 / 892.0)
        val cr = 7.0 * k
        g.color = camera
        g.fill(Ellipse2D.Double(img.width / 2.0 - cr, cy - cr, 2 * cr, 2 * cr))
        g.color = Color(0x2A, 0x30, 0x3A)
        g.fill(Ellipse2D.Double(img.width / 2.0 - cr * 0.35, cy - cr * 0.55, cr * 0.5, cr * 0.5))
        g.dispose()
        return img
    }

    /** A round watch: [screen] cropped to a circle of [diameter], in a dark case with a bezel and two buttons. */
    fun watch(screen: BufferedImage, diameter: Int): BufferedImage {
        val s = Image.resize(screen, diameter, diameter)
        val k = diameter / 320.0
        val bezel = 24 * k
        val caseD = diameter + 2 * bezel
        val pad = (30 * k).roundToInt()
        val button = 9 * k
        val size = (caseD + 2 * pad + 2 * button).roundToInt()
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val c = size / 2.0
        val caseShape = Ellipse2D.Double(c - caseD / 2, c - caseD / 2, caseD, caseD)
        Shadow.cast(img, caseShape, blur = 13 * k, dy = 9 * k, alpha = 0.32)
        val g = img.graphics2d()
        // Side buttons at ±28° on the right.
        g.color = Color(0x2E, 0x32, 0x2F)
        for (deg in listOf(-28.0, 28.0)) {
            val a = deg * PI / 180
            val bx = c + cos(a) * (caseD / 2 - 2 * k)
            val by = c + sin(a) * (caseD / 2 - 2 * k)
            val tx = g.transform
            g.rotate(a, bx, by)
            g.fill(RoundRectangle2D.Double(bx - 2 * k, by - 15 * k, button + 2 * k, 30 * k, 6 * k, 6 * k))
            g.transform = tx
        }
        // Case: brushed dark titanium (vertical gradient) with a light rim.
        g.paint = GradientPaint(0f, (c - caseD / 2).toFloat(), Color(0x4B, 0x50, 0x4C), 0f, (c + caseD / 2).toFloat(), Color(0x1D, 0x20, 0x1E))
        g.fill(caseShape)
        g.color = Color(0x6A, 0x70, 0x6B)
        g.stroke = java.awt.BasicStroke((1.4 * k).toFloat())
        g.draw(Ellipse2D.Double(c - caseD / 2 + 0.7 * k, c - caseD / 2 + 0.7 * k, caseD - 1.4 * k, caseD - 1.4 * k))
        // Bezel ring with minute ticks.
        val bezelD = diameter + 2 * bezel * 0.62
        g.paint = GradientPaint(0f, (c - bezelD / 2).toFloat(), Color(0x2B, 0x2F, 0x2C), 0f, (c + bezelD / 2).toFloat(), Color(0x14, 0x16, 0x15))
        g.fill(Ellipse2D.Double(c - bezelD / 2, c - bezelD / 2, bezelD, bezelD))
        g.color = Color(0x80, 0x86, 0x81)
        for (i in 0 until 60) {
            val a = i * PI / 30
            val r0 = bezelD / 2 - (if (i % 5 == 0) 7.5 else 4.0) * k
            val r1 = bezelD / 2 - 1.5 * k
            g.stroke = java.awt.BasicStroke(((if (i % 5 == 0) 1.6 else 0.9) * k).toFloat())
            g.draw(java.awt.geom.Line2D.Double(c + cos(a) * r0, c + sin(a) * r0, c + cos(a) * r1, c + sin(a) * r1))
        }
        // Black glass gap, then the screen.
        val glassD = diameter + 4 * k
        g.color = Color.BLACK
        g.fill(Ellipse2D.Double(c - glassD / 2, c - glassD / 2, glassD, glassD))
        g.drawImage(Image.masked(s, Ellipse2D.Double(0.0, 0.0, diameter.toDouble(), diameter.toDouble())), (c - diameter / 2.0).roundToInt(), (c - diameter / 2.0).roundToInt(), null)
        g.dispose()
        return img
    }

    /** The share card: scaled to [width], rounded corners, soft shadow. */
    fun card(card: BufferedImage, width: Int): BufferedImage {
        val s = Image.resize(card, width, (card.height.toDouble() * width / card.width).roundToInt())
        val k = width / 400.0
        val pad = (30 * k).roundToInt()
        val img = BufferedImage(s.width + 2 * pad, s.height + 2 * pad, BufferedImage.TYPE_INT_ARGB)
        val shape = RoundRectangle2D.Double(pad.toDouble(), pad.toDouble(), s.width.toDouble(), s.height.toDouble(), 36 * k, 36 * k)
        Shadow.cast(img, shape, blur = 14 * k, dy = 10 * k, alpha = 0.30)
        val g = img.graphics2d()
        g.drawImage(Image.masked(s, RoundRectangle2D.Double(0.0, 0.0, s.width.toDouble(), s.height.toDouble(), 36 * k, 36 * k)), pad, pad, null)
        g.dispose()
        return img
    }
}

/** The banner at the top of the README. */
internal object Hero {
    private const val W = 1800
    private const val H = 880

    fun compose(phones: List<BufferedImage>, watch: BufferedImage, dark: Boolean): BufferedImage {
        val img = BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB)
        val g = img.graphics2d()
        val panel = RoundRectangle2D.Double(0.0, 0.0, W.toDouble(), H.toDouble(), 72.0, 72.0)
        g.paint = if (dark) {
            GradientPaint(0f, 0f, Color(0x1B, 0x2B, 0x1C), W.toFloat(), H.toFloat(), Color(0x0F, 0x1E, 0x22))
        } else {
            GradientPaint(0f, 0f, Color(0xE6, 0xF2, 0xE0), W.toFloat(), H.toFloat(), Color(0xCC, 0xE5, 0xDE))
        }
        g.fill(panel)
        // Faint contour rings, echoing the map.
        g.clip = panel
        g.color = if (dark) Color(255, 255, 255, 16) else Color(0x2E, 0x5D, 0x3A, 22)
        g.stroke = java.awt.BasicStroke(2f)
        contours(g, 260.0, 760.0, 9, 70.0, 1.3)
        contours(g, 1560.0, 120.0, 8, 64.0, 2.1)
        g.clip = null

        val framed = phones.map { Frames.phone(it, 296) }
        val fw = framed[0].width
        val fh = framed[0].height
        val gap = -12 // frames carry a transparent shadow margin; overlap the margins a little
        val watchFramed = Frames.watch(watch, 236)
        val ww = watchFramed.width
        val rowW = framed.size * fw + (framed.size - 1) * gap
        val overlap = (ww * 0.30).toInt() // the watch sits in front of the last phone's frame edge
        val x0 = (W - (rowW + ww - overlap)) / 2
        val lift = listOf(22, -14, -14, 22)
        framed.forEachIndexed { i, f ->
            g.drawImage(f, x0 + i * (fw + gap), (H - fh) / 2 + lift[i], null)
        }
        g.drawImage(watchFramed, x0 + rowW - overlap, H - ww - 34, null)
        g.dispose()
        return img
    }

    private fun contours(g: Graphics2D, cx: Double, cy: Double, n: Int, step: Double, phase: Double) {
        for (i in 1..n) {
            val p = Path2D.Double()
            val r = i * step
            for (s in 0..180) {
                val a = s * 2 * PI / 180
                val rr = r * (1 + 0.08 * sin(3 * a + phase + i * 0.4) + 0.05 * sin(5 * a - phase))
                val x = cx + cos(a) * rr * 1.25
                val y = cy + sin(a) * rr
                if (s == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            p.closePath()
            g.draw(p)
        }
    }
}

/** Soft drop shadows from a shape (own separable box blur ×3 ≈ Gaussian, deterministic). */
internal object Shadow {
    fun cast(target: BufferedImage, shape: Shape, blur: Double, dy: Double, alpha: Double) {
        val w = target.width
        val h = target.height
        val mask = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        mask.graphics2d().apply {
            color = Color.BLACK
            translate(0.0, dy)
            fill(shape)
            dispose()
        }
        val a = FloatArray(w * h) { ((mask.getRGB(it % w, it / w) ushr 24) / 255f) }
        val r = (blur / 2).roundToInt().coerceAtLeast(1)
        repeat(3) { Image.boxBlur(a, w, h, r) }
        for (i in a.indices) {
            val v = (a[i] * alpha * 255).roundToInt().coerceIn(0, 255)
            if (v == 0) continue
            val x = i % w
            val y = i / w
            target.setRGB(x, y, Image.over(v shl 24, target.getRGB(x, y)))
        }
    }
}

internal object Image {
    /** Area-averaging resize in premultiplied alpha (sharp, no ringing, deterministic). */
    fun resize(src: BufferedImage, w: Int, h: Int): BufferedImage {
        if (src.width == w && src.height == h) return src
        val sw = src.width
        val sh = src.height
        val px = IntArray(sw * sh).also { src.getRGB(0, 0, sw, sh, it, 0, sw) }
        // Premultiplied float planes.
        val planes = Array(4) { FloatArray(sw * sh) }
        for (i in px.indices) {
            val c = px[i]
            val a = (c ushr 24) / 255f
            planes[0][i] = a
            planes[1][i] = ((c shr 16) and 0xFF) / 255f * a
            planes[2][i] = ((c shr 8) and 0xFF) / 255f * a
            planes[3][i] = (c and 0xFF) / 255f * a
        }
        val horiz = planes.map { resample(it, sw, sh, w, horizontal = true) }
        val both = horiz.map { resample(it, w, sh, h, horizontal = false) }
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val o = IntArray(w * h)
        for (i in o.indices) {
            val a = both[0][i]
            if (a <= 0.0005f) continue
            fun ch(v: Float) = (v / a * 255f).roundToInt().coerceIn(0, 255)
            o[i] = ((a * 255f).roundToInt().coerceIn(0, 255) shl 24) or (ch(both[1][i]) shl 16) or (ch(both[2][i]) shl 8) or ch(both[3][i])
        }
        out.setRGB(0, 0, w, h, o, 0, w)
        return out
    }

    private fun resample(src: FloatArray, sw: Int, sh: Int, n: Int, horizontal: Boolean): FloatArray {
        val len = if (horizontal) sw else sh
        val lines = if (horizontal) sh else sw
        val dw = if (horizontal) n else sw
        val out = FloatArray(if (horizontal) n * sh else sw * n)
        val scale = len.toDouble() / n
        for (d in 0 until n) {
            val start = d * scale
            val end = start + scale
            var s = start.toInt()
            while (s < end && s < len) {
                val cover = (minOf(end, s + 1.0) - maxOf(start, s.toDouble())).toFloat() / scale.toFloat()
                if (cover > 0f) {
                    for (l in 0 until lines) {
                        val si = if (horizontal) l * sw + s else s * sw + l
                        val di = if (horizontal) l * dw + d else d * dw + l
                        out[di] += src[si] * cover
                    }
                }
                s++
            }
        }
        return out
    }

    /** [img] with everything outside [shape] made transparent (anti-aliased edge). */
    fun masked(img: BufferedImage, shape: Shape): BufferedImage {
        val out = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_ARGB)
        val g = out.graphics2d()
        g.color = Color.WHITE
        g.fill(shape)
        g.composite = AlphaComposite.SrcIn
        g.drawImage(img, 0, 0, null)
        g.dispose()
        return out
    }

    fun boxBlur(a: FloatArray, w: Int, h: Int, r: Int) {
        val tmp = FloatArray(a.size)
        val norm = 1f / (2 * r + 1)
        for (y in 0 until h) {
            var acc = 0f
            for (x in -r..r) acc += a[y * w + x.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[y * w + x] = acc * norm
                acc += a[y * w + (x + r + 1).coerceAtMost(w - 1)] - a[y * w + (x - r).coerceAtLeast(0)]
            }
        }
        for (x in 0 until w) {
            var acc = 0f
            for (y in -r..r) acc += tmp[y.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                a[y * w + x] = acc * norm
                acc += tmp[(y + r + 1).coerceAtMost(h - 1) * w + x] - tmp[(y - r).coerceAtLeast(0) * w + x]
            }
        }
    }

    /** Source-over of non-premultiplied ARGB [src] onto [dst]. */
    fun over(src: Int, dst: Int): Int {
        val sa = (src ushr 24) / 255.0
        val da = (dst ushr 24) / 255.0
        val oa = sa + da * (1 - sa)
        if (oa <= 0) return 0
        fun ch(shift: Int): Int {
            val s = ((src shr shift) and 0xFF) / 255.0
            val d = ((dst shr shift) and 0xFF) / 255.0
            return ((s * sa + d * da * (1 - sa)) / oa * 255).roundToInt().coerceIn(0, 255)
        }
        return ((oa * 255).roundToInt() shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
