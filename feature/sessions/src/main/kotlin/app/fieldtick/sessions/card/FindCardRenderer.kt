package app.fieldtick.sessions.card

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.Size
import app.fieldtick.export.FindCard
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette
import kotlin.math.max
import kotlin.math.roundToInt

/** Output sizes for the share card (Instagram/Signal friendly). */
enum class FindCardFormat(val width: Int, val height: Int) {
    /** 4:5, the default — fills a phone feed. */
    PORTRAIT(1080, 1350),
    SQUARE(1080, 1080),

    /** 9:16 for stories / status. */
    STORY(1080, 1920);

    val size: Size get() = Size(width, height)
}

/**
 * Presentation options and the extra lines that are not part of [FindCard].
 *
 * @property levelLabel localised name of [FindCard.level] for the top pill ("Elevated"); null hides the pill.
 * @property rockLine rock-measurement result, e.g. "Rock 1.84 ± 0.06 µSv/h net · settled".
 * @property observerLine e.g. "Measured by Alex"; null hides it.
 * @property accentArgb overrides the level colour.
 * @property typeface base typeface (bold is derived); null = system sans.
 * @property showWordmark the small FieldTick wordmark top-right.
 * @property pattern draw the radiation pattern on the no-photo background.
 */
data class FindCardStyle(
    val levelLabel: String? = null,
    val rockLine: String? = null,
    val observerLine: String? = null,
    val accentArgb: Int? = null,
    val typeface: Typeface? = null,
    val showWordmark: Boolean = true,
    val pattern: Boolean = true,
)

/** Fixed level colour (the same semantic colours as the app) as ARGB. */
/** Find cards are drawn on a light paper background. */
fun levelArgb(level: AlarmLevel): Int = LevelPalette.color(level, LevelPalette.Variant.LIGHT)

/**
 * Renders a shareable "find card": [photo] full-bleed (centre-cropped) or, without a photo, a
 * level-tinted gradient with a radiation pattern; a bottom scrim with the title, the big value and
 * unit, a ×background chip in the level colour, an optional rock result, and device/date/place
 * lines; a level pill and the FieldTick wordmark on top. Pure `android.graphics`; safe to call
 * off the main thread. Coordinates are drawn exactly as given in [FindCard.place] (blur happens in
 * `FindCard.build`).
 *
 * All dimensions scale with the width, so a 540 px preview looks identical to the 1080 px share.
 */
fun renderFindCard(
    photo: Bitmap?,
    card: FindCard,
    style: FindCardStyle = FindCardStyle(),
    sizePx: Size = FindCardFormat.PORTRAIT.size,
): Bitmap {
    val w = sizePx.width
    val h = sizePx.height
    require(w > 0 && h > 0) { "Card size must be positive: $sizePx" }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    // The on-screen unit labels carry an invisible word joiner (no line break inside "μSv/h"); a shared image must not.
    val canvas = object : Canvas(out) {
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) = super.drawText(text.replace("\u2060", ""), x, y, paint)
    }
    FindCardPainter(canvas, w, h, card, style).draw(photo)
    return out
}

private class FindCardPainter(
    private val c: Canvas,
    private val w: Int,
    private val h: Int,
    private val card: FindCard,
    private val style: FindCardStyle,
) {
    private val u = w / 1080f
    private val pad = 72 * u
    private val accent = style.accentArgb ?: levelArgb(card.level)
    private val regular: Typeface = style.typeface ?: Typeface.SANS_SERIF
    private val bold: Typeface = Typeface.create(regular, Typeface.BOLD)
    private val medium: Typeface = Typeface.create(regular, 500, false)

    fun draw(photo: Bitmap?) {
        if (photo != null && !photo.isRecycled && photo.width > 0 && photo.height > 0) drawPhoto(photo) else drawPatternBackground()
        drawScrims(photo != null)
        drawTopBar()
        drawBottom()
    }

    // ---- background ------------------------------------------------------------------------

    private fun drawPhoto(photo: Bitmap) {
        val target = w.toFloat() / h
        val src = photo.width.toFloat() / photo.height
        val r = if (src > target) {
            val cw = (photo.height * target).roundToInt()
            val x = (photo.width - cw) / 2
            Rect(x, 0, x + cw, photo.height)
        } else {
            val ch = (photo.width / target).roundToInt()
            // Bias slightly upwards: rocks are usually centred, the scrim covers the bottom anyway.
            val y = ((photo.height - ch) * 0.4f).roundToInt()
            Rect(0, y, photo.width, y + ch)
        }
        c.drawBitmap(photo, r, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
    }

    private fun drawPatternBackground() {
        val top = blend(accent, Color.BLACK, 0.35f)
        val bottom = Color.rgb(10, 13, 18)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(top, blend(accent, Color.BLACK, 0.72f), bottom), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        })
        val cx = w * 0.70f
        val cy = h * 0.30f
        val big = w * 0.62f
        // Glow.
        c.drawCircle(cx, cy, big * 1.25f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(cx, cy, big * 1.25f, intArrayOf(withAlpha(blend(accent, Color.WHITE, 0.15f), 150), withAlpha(accent, 0)), null, Shader.TileMode.CLAMP)
        })
        if (!style.pattern) return
        // Concentric "count rate" rings.
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            strokeWidth = 3 * u
            color = withAlpha(Color.WHITE, 26)
        }
        var r = big * 0.55f
        while (r < w * 1.6f) {
            c.drawCircle(cx, cy, r, ring)
            r += 70 * u
        }
        drawTrefoil(cx, cy, big * 0.42f, withAlpha(Color.WHITE, 34))
    }

    /** The ionising-radiation trefoil: a centre disc and three 60° blades. */
    private fun drawTrefoil(cx: Float, cy: Float, radius: Float, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val gap = radius * 0.39f
        c.drawCircle(cx, cy, radius * 0.2f, p)
        val outer = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        val innerR = RectF(cx - gap, cy - gap, cx + gap, cy + gap)
        for (i in 0 until 3) {
            val start = -180f + i * 120f
            val path = Path().apply {
                arcTo(outer, start, 60f)
                arcTo(innerR, start + 60f, -60f)
                close()
            }
            c.drawPath(path, p)
        }
    }

    private fun drawScrims(hasPhoto: Boolean) {
        val topH = 260 * u
        c.drawRect(0f, 0f, w.toFloat(), topH, Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, topH, withAlpha(Color.BLACK, if (hasPhoto) 120 else 40), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        })
        val start = h * if (hasPhoto) 0.36f else 0.42f
        c.drawRect(0f, start, w.toFloat(), h.toFloat(), Paint().apply {
            shader = LinearGradient(
                0f, start, 0f, h.toFloat(),
                intArrayOf(Color.TRANSPARENT, withAlpha(Color.BLACK, 150), withAlpha(Color.BLACK, 226)),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
            )
        })
    }

    // ---- top ------------------------------------------------------------------------------

    private fun drawTopBar() {
        val top = pad * 0.8f
        style.levelLabel?.takeIf { it.isNotBlank() }?.let { label ->
            val tp = text(30 * u, bold, Color.WHITE).apply { letterSpacing = 0.04f }
            val txt = label.uppercase()
            val dot = 14 * u
            val ph = 64 * u
            val pw = 28 * u + dot + 16 * u + tp.measureText(txt) + 30 * u
            val rect = RectF(pad, top, pad + pw, top + ph)
            c.drawRoundRect(rect, ph / 2, ph / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent })
            c.drawCircle(rect.left + 28 * u + dot / 2, rect.centerY(), dot / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
            c.drawText(txt, rect.left + 28 * u + dot + 16 * u, baselineCentered(tp, rect.centerY()), tp)
        }
        if (style.showWordmark) {
            val tp = text(34 * u, bold, withAlpha(Color.WHITE, 235)).apply { letterSpacing = 0.01f }
            val word = card.footer.ifBlank { "FieldTick" }
            val tw = tp.measureText(word)
            val cy = top + 32 * u
            val x = w - pad - tw
            c.drawText(word, x, baselineCentered(tp, cy), tp)
            drawTrefoil(x - 30 * u, cy, 19 * u, accentOnDark())
        }
    }

    // ---- bottom ---------------------------------------------------------------------------

    private fun drawBottom() {
        val maxW = w - 2 * pad
        // Level stripe.
        val stripe = 14 * u
        c.drawRect(0f, h - stripe, w.toFloat(), h.toFloat(), Paint().apply { color = accent })

        var y = h - stripe - pad * 0.85f // baseline cursor moving up

        // Meta lines (bottom-up: place, date, device (+ transport badge), observer).
        val meta = text(32 * u, regular, withAlpha(Color.WHITE, 205))
        val badgeLabel = card.transport?.trim()?.takeIf { it.isNotEmpty() }
        val deviceText = card.device?.takeIf { it.isNotBlank() }
        val metaLines = listOfNotNull(
            style.observerLine?.takeIf { it.isNotBlank() }?.let { it to false },
            if (deviceText != null || badgeLabel != null) (deviceText.orEmpty() to (badgeLabel != null)) else null,
            card.date.takeIf { it.isNotBlank() }?.let { it to false },
            card.place?.takeIf { it.isNotBlank() }?.let { it to false },
        )
        val lineH = 46 * u
        for ((line, hasBadge) in metaLines.asReversed()) {
            if (hasBadge && badgeLabel != null) {
                val badgeTp = text(24 * u, bold, Color.WHITE).apply { letterSpacing = 0.05f }
                val bw = badgeTp.measureText(badgeLabel) + 28 * u
                val bh = 36 * u
                val gap = if (line.isNotEmpty()) 16 * u else 0f
                val maxDeviceW = (maxW - bw - gap).coerceAtLeast(0f)
                val dx = pad
                val textW = if (line.isNotEmpty() && maxDeviceW > 0f) {
                    val drawn = ellipsize(line, meta, maxDeviceW)
                    c.drawText(drawn, dx, y, meta)
                    meta.measureText(drawn)
                } else 0f
                val bx = dx + textW + if (textW > 0f) 16 * u else 0f
                val cy = y - meta.textSize * 0.34f
                val badgeRect = RectF(bx, cy - bh / 2, bx + bw, cy + bh / 2)
                c.drawRoundRect(badgeRect, bh / 2, bh / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(Color.WHITE, 46) })
                c.drawRoundRect(
                    badgeRect, bh / 2, bh / 2,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        this.style = Paint.Style.STROKE
                        strokeWidth = 1.5f * u
                        color = withAlpha(Color.WHITE, 120)
                    },
                )
                c.drawText(badgeLabel, bx + 14 * u, baselineCentered(badgeTp, badgeRect.centerY()), badgeTp)
            } else {
                c.drawText(ellipsize(line, meta, maxW), pad, y, meta)
            }
            y -= lineH
        }
        y += lineH - meta.textSize - 24 * u
        // Divider.
        c.drawRect(pad, y, pad + maxW, y + 2 * u, Paint().apply { color = withAlpha(Color.WHITE, 70) })
        y -= 34 * u

        // Rock line.
        style.rockLine?.takeIf { it.isNotBlank() }?.let { line ->
            val tp = text(34 * u, medium, withAlpha(Color.WHITE, 240))
            c.drawText(ellipsize(line, tp, maxW), pad, y, tp)
            y -= 34 * u + 30 * u
        }

        // Ratio chip + secondary value.
        val chipTp = text(38 * u, bold, Color.WHITE).apply { fontFeatureSettings = "tnum" }
        val secTp = text(38 * u, medium, withAlpha(Color.WHITE, 225)).apply { fontFeatureSettings = "tnum" }
        val chipH = 72 * u
        val hasChipRow = card.ratio != null || card.secondary != null
        if (hasChipRow) {
            val rowTop = y - chipH + 12 * u
            var x = pad
            card.ratio?.let { ratio ->
                val label = ellipsize(ratio, chipTp, maxW - 48 * u)
                val cw = chipTp.measureText(label) + 48 * u
                val r = RectF(x, rowTop, x + cw, rowTop + chipH)
                c.drawRoundRect(r, chipH / 2, chipH / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent })
                c.drawText(label, x + 24 * u, baselineCentered(chipTp, r.centerY()), chipTp)
                x += cw + 24 * u
            }
            card.secondary?.let { sec ->
                val avail = pad + maxW - x
                if (avail > 80 * u) c.drawText(ellipsize(sec, secTp, avail), x, baselineCentered(secTp, rowTop + chipH / 2), secTp)
            }
            y = rowTop - 30 * u
        }

        // Big value + unit (shrinks to fit).
        val unitTp = text(68 * u, medium, withAlpha(Color.WHITE, 235))
        val gap = 22 * u
        val unitW = unitTp.measureText(card.unit)
        val valueTp = text(230 * u, bold, Color.WHITE).apply {
            fontFeatureSettings = "tnum"
            letterSpacing = -0.02f
            setShadowLayer(18 * u, 0f, 4 * u, withAlpha(Color.BLACK, 90))
        }
        // The unit is short and always shown in full; the number shrinks instead.
        val availForValue = (maxW - unitW - gap) * 0.97f
        val vw = valueTp.measureText(card.value)
        if (vw > availForValue && vw > 0) valueTp.textSize = max(60 * u, valueTp.textSize * availForValue / vw)
        val valueBaseline = y - valueTp.descent() * 0.2f
        c.drawText(card.value, pad, valueBaseline, valueTp)
        val valueW = valueTp.measureText(card.value)
        c.drawText(card.unit, pad + valueW + gap, valueBaseline, unitTp)
        y = valueBaseline - valueTp.textSize * 0.80f - 26 * u

        // Title (max 2 lines, bottom-aligned above the value).
        val titleTp = text(58 * u, bold, Color.WHITE).apply { setShadowLayer(10 * u, 0f, 2 * u, withAlpha(Color.BLACK, 90)) }
        val layout = StaticLayout.Builder.obtain(card.title, 0, card.title.length, titleTp, maxW.roundToInt())
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.05f)
            .setIncludePad(false)
            .build()
        c.save()
        c.translate(pad, y - layout.height)
        layout.draw(c)
        c.restore()
        // Accent bar to the left of the title block.
        val barTop = y - layout.height
        c.drawRoundRect(
            RectF(pad - 30 * u, barTop + 6 * u, pad - 22 * u, y - 4 * u), 4 * u, 4 * u,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentOnDark() },
        )
    }

    // ---- helpers -------------------------------------------------------------------------

    private fun text(size: Float, tf: Typeface, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size
        typeface = tf
        this.color = color
    }

    private fun baselineCentered(p: Paint, cy: Float): Float = cy - (p.ascent() + p.descent()) / 2

    private fun ellipsize(s: String, p: TextPaint, width: Float): String =
        if (p.measureText(s) <= width) s else TextUtils.ellipsize(s, p, width, TextUtils.TruncateAt.END).toString()

    /** Accent lightened enough to read on the dark scrim. */
    private fun accentOnDark(): Int = blend(accent, Color.WHITE, 0.30f)

    private fun withAlpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    private fun blend(a: Int, b: Int, t: Float): Int {
        val s = 1 - t
        return Color.argb(
            (Color.alpha(a) * s + Color.alpha(b) * t).roundToInt(),
            (Color.red(a) * s + Color.red(b) * t).roundToInt(),
            (Color.green(a) * s + Color.green(b) * t).roundToInt(),
            (Color.blue(a) * s + Color.blue(b) * t).roundToInt(),
        )
    }
}
