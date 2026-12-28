package app.fieldtick.brother

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Typographic roles; the renderer maps each to a typeface. */
enum class LineStyle { TITLE, DOSE, ID, BODY, SMALL }

/** One text line (or paragraph of up to [maxLines] lines) of a label, in priority order: the last ones are dropped first. */
data class LabelLine(val text: String, val style: LineStyle, val maxLines: Int = 1)

/** Text metrics in dots; the Android renderer implements it with `Paint`, tests with a fixed-width fake. */
interface TextMeter {
    fun width(text: String, style: LineStyle, sizeDots: Float): Float
    fun ascent(style: LineStyle, sizeDots: Float): Float = sizeDots * 0.8f
    fun descent(style: LineStyle, sizeDots: Float): Float = sizeDots * 0.2f

    /** Height of a capital letter above the baseline: what the QR code's top edge is aligned with. */
    fun capHeight(style: LineStyle, sizeDots: Float): Float = sizeDots * 0.72f
    fun lineHeight(style: LineStyle, sizeDots: Float): Float = ascent(style, sizeDots) + descent(style, sizeDots) + sizeDots * 0.1f
}

/** A QR encoding the caller can produce: [modules] per side without quiet zone (37 for the label link at ECC M, 33 at L). */
data class QrOption(val key: String, val modules: Int)

data class QrPlacement(
    val option: QrOption,
    /** Top-left of the code's modules (quiet zone excluded), in canvas dots. */
    val x: Int,
    val y: Int,
    val moduleDots: Int,
    /** Quiet zone the planner kept clear on every side, in modules (4 per ISO/IEC 18004; less only on tape too narrow for it). */
    val quietModules: Int = 0,
) {
    val sideDots: Int get() = option.modules * moduleDots

    /** The quiet zone in dots. */
    val quietDots: Int get() = quietModules * moduleDots
}

data class PlacedText(val text: String, val style: LineStyle, val x: Float, val baselineY: Float, val sizeDots: Float)

enum class LabelArrangement { SIDE_BY_SIDE, STACKED }

/**
 * Where everything goes. The canvas is [canvasWidth] x [canvasHeight] dots in the *designer's* orientation (text
 * upright); [landscape] says it must be rotated by 90 degrees to become the head image (width = printable pins, one
 * row per raster line).
 */
data class LabelPlan(
    /** Null for plain cells (PDF / PNG labels, sheets): then only [dpi] matters. */
    val media: BrotherMedia?,
    val family: RasterFamily?,
    val dpi: Int,
    val landscape: Boolean,
    val arrangement: LabelArrangement,
    val canvasWidth: Int,
    val canvasHeight: Int,
    val qr: QrPlacement?,
    val qrOmitted: Boolean,
    val texts: List<PlacedText>,
    /** Lines that did not fit on fixed-length stock and were left out. */
    val dropped: List<LabelLine>,
    val padDots: Int,
) {
    /** Dots along the feed direction. */
    val lengthDots: Int get() = if (landscape) canvasWidth else canvasHeight

    /** The head image for a canvas drawn from this plan. [rotate180] flips the whole label (printer mounted/feeding the other way). */
    fun toHeadImage(canvas: BitImage, rotate180: Boolean = false): BitImage {
        require(canvas.width == canvasWidth && canvas.height == canvasHeight) { "canvas ${canvas.width}x${canvas.height} != plan ${canvasWidth}x$canvasHeight" }
        val r = if (landscape) canvas.rotate90Clockwise() else canvas
        return if (rotate180) r.rotate180() else r
    }
}

/** Tunables of [LabelPlanner]; the defaults are what the app uses. */
data class PlanOptions(
    /** Smallest module of a printed QR code in mm (smaller is unreliable for phone cameras). */
    val minQrModuleMm: Double = 0.4,
    /**
     * Quiet zone kept clear of ink on every side of the QR code (edge of the label and text), in modules: 4 as ISO/IEC
     * 18004 demands. Only stock too narrow for it falls back to 2, then 1 (the unprinted tape margin comes on top).
     */
    val quietModules: Int = 4,
    /** Wished QR side (modules + quiet zone) on wide labels, where the QR is deliberately small, and on narrow ones. */
    val wideQrMm: Double = 20.0,
    val narrowQrMaxMm: Double = 20.0,
    val maxAutoLengthMm: Double = 150.0,
    val padMm: Double = 0.8,
    /** Across-width in mm from which a label is laid out portrait (QR left, text right) instead of rotated. */
    val portraitFromMm: Double = 45.0,
    /** On fixed-length stock a label at least this much longer than wide is rotated (text along the long side). */
    val rotateAspect: Double = 1.6,
)

/**
 * Pure label layout in printer dots (no Android types). Rules, from the brief: on wide stock the QR is small and on
 * the left with the details to its right; on narrow tape the QR is as tall as the tape allows (up to 20 mm) with a few
 * short lines next to it, text running along the tape; every QR module is an integer number of dots and at least
 * [PlanOptions.minQrModuleMm] (else the QR is omitted and the ID is printed as text); text shrinks to a minimum size,
 * then lines are dropped from the end, then ellipsised; nothing is placed outside the printable area.
 */
object LabelPlanner {
    // Hierarchy: name (semibold) and dose rate (bold, with unit) lead; the ID is a bold tabular line of its own; the rest is
    // smaller regular text. Sizes in mm for t = 0 (minimum) .. 1; the planner may go up to MAX_T on roomy labels.
    private val sizeMm = mapOf(
        LineStyle.TITLE to (3.2 to 4.4),
        LineStyle.DOSE to (3.2 to 4.4),
        LineStyle.ID to (2.4 to 3.0),
        LineStyle.BODY to (2.3 to 2.9),
        LineStyle.SMALL to (2.2 to 2.5),
    )
    private const val MAX_T = 1.5f

    fun minModuleDots(family: RasterFamily, o: PlanOptions = PlanOptions()): Int = minModuleDots(family.dpi, o)
    fun minModuleDots(dpi: Int, o: PlanOptions = PlanOptions()): Int = ceil(o.minQrModuleMm * dpi / 25.4).toInt().coerceAtLeast(2)

    /** How a label's canvas relates to the paper: PT tape always runs along the tape, QL decides by width, cells are upright. */
    enum class Orientation { LANDSCAPE, AUTO_ROLL, UPRIGHT }

    /** The printable area a label is laid out in. [fixedLength] null = continuous (length follows the content). */
    class AreaSpec(
        val dpi: Int,
        val across: Int,
        val fixedLength: Int?,
        val minLengthDots: Int,
        val maxLengthDots: Int,
        val orientation: Orientation,
        val media: BrotherMedia? = null,
        val family: RasterFamily? = null,
    )

    private fun mmDots(dpi: Int, mm: Double): Int = Math.round(mm * dpi / 25.4).toInt()

    /** Layout for a printer + stock. */
    fun plan(
        model: BrotherModel,
        media: BrotherMedia,
        lines: List<LabelLine>,
        qrOptions: List<QrOption>,
        meter: TextMeter,
        idFallback: LabelLine? = null,
        o: PlanOptions = PlanOptions(),
    ): LabelPlan {
        val fam = model.family
        val geo = media.geometryFor(model)
        val spec = AreaSpec(
            fam.dpi, geo.printPins, if (media.isFixedLength) geo.printLengthDots else null, fam.minLengthDots, fam.maxLengthDots,
            if (fam.isPt) Orientation.LANDSCAPE else Orientation.AUTO_ROLL, media, fam,
        )
        return planArea(spec, lines, qrOptions, meter, idFallback, o)
    }

    /** Layout for a plain upright cell of [widthDots] x [heightDots] (PDF / PNG labels, label sheets, tiles) at [dpi]. */
    fun planCell(
        widthDots: Int, heightDots: Int, dpi: Int,
        lines: List<LabelLine>, qrOptions: List<QrOption>, meter: TextMeter, idFallback: LabelLine? = null, o: PlanOptions = PlanOptions(),
    ): LabelPlan = planArea(AreaSpec(dpi, widthDots, heightDots, 1, Int.MAX_VALUE / 4, Orientation.UPRIGHT), lines, qrOptions, meter, idFallback, o)

    fun planArea(
        spec: AreaSpec,
        lines: List<LabelLine>,
        qrOptions: List<QrOption>,
        meter: TextMeter,
        idFallback: LabelLine? = null,
        o: PlanOptions = PlanOptions(),
    ): LabelPlan {
        val dpi = spec.dpi
        val across = spec.across
        val fixedLength = spec.fixedLength
        val pad = max(2, min(mmDots(dpi, o.padMm), across / 12))
        val acrossMm = across * 25.4 / dpi

        val landscape: Boolean
        val arrangement: LabelArrangement
        when {
            spec.orientation == Orientation.LANDSCAPE -> { landscape = true; arrangement = LabelArrangement.SIDE_BY_SIDE }
            spec.orientation == Orientation.UPRIGHT -> { landscape = false; arrangement = if (acrossMm >= o.portraitFromMm) LabelArrangement.SIDE_BY_SIDE else LabelArrangement.STACKED }
            fixedLength == null -> { landscape = acrossMm < o.portraitFromMm; arrangement = LabelArrangement.SIDE_BY_SIDE }
            acrossMm >= o.portraitFromMm -> { landscape = false; arrangement = LabelArrangement.SIDE_BY_SIDE }
            fixedLength.toDouble() / across >= o.rotateAspect -> { landscape = true; arrangement = LabelArrangement.SIDE_BY_SIDE }
            else -> { landscape = false; arrangement = LabelArrangement.STACKED }
        }

        // Canvas box in designer orientation: [boxW] wide (maybe open-ended), [boxH] tall (maybe open-ended).
        val boxW: Int? = if (landscape) fixedLength else across
        val boxH: Int? = if (landscape) across else fixedLength
        val maxLen = mmDots(dpi, o.maxAutoLengthMm).coerceAtMost(spec.maxLengthDots)

        val minModule = minModuleDots(dpi, o)

        // ---- QR ----
        // The QR box (modules + quiet zone) may come within 2 dots of the printable edge: beyond it is 1.5 mm of unprinted
        // white tape, which is extra quiet zone.
        val edge = 2
        val availH = (boxH ?: Int.MAX_VALUE / 4) - 2 * edge
        val availW = (boxW ?: Int.MAX_VALUE / 4) - 2 * edge
        val targetDots = mmDots(dpi, if (landscape) o.narrowQrMaxMm else o.wideQrMm)
        // The QR box must leave room for text next to / below it, except when nothing else is to be printed.
        val minTextDots = mmDots(dpi, 10.0)
        val qrLimit = when (arrangement) {
            LabelArrangement.SIDE_BY_SIDE -> min(availH, if (boxW == null) Int.MAX_VALUE else (availW - minTextDots).coerceAtLeast(0))
            LabelArrangement.STACKED -> min(availW, if (boxH == null) Int.MAX_VALUE else (availH - mmDots(dpi, 6.0)).coerceAtLeast(0))
        }
        // Preference: ECC M with the full quiet zone, ECC L with it, then the same with a smaller quiet zone (2, then 1 module).
        val quietSteps = listOf(o.quietModules, 2, 1).filter { it <= o.quietModules }.distinct()
        var qrChoice: Triple<QrOption, Int, Int>? = null // option, module dots, quiet modules
        search@ for (q in quietSteps) for (opt in qrOptions) {
            val box = opt.modules + 2 * q
            val md = min(targetDots / box, qrLimit / box)
            if (md >= minModule) { qrChoice = Triple(opt, md, q); break@search }
        }
        // A tiny die-cut label (round 12/24 mm, 17 mm wide) can still take the bare code when nothing else fits.
        if (qrChoice == null && boxW != null && boxH != null) {
            search@ for (q in quietSteps) for (opt in qrOptions) {
                val box = opt.modules + 2 * q
                val md = min(availH, availW) / box
                if (md >= minModule) { qrChoice = Triple(opt, md, q); break@search }
            }
        }
        val qrOmitted = qrChoice == null
        val qrBox = qrChoice?.let { (opt, md, qm) -> (opt.modules + 2 * qm) * md } ?: 0
        val qrSide = qrChoice?.let { (opt, md, _) -> opt.modules * md } ?: 0
        // Quiet zone in dots on every side of the modules: the code's left / top inset and its gap to the text.
        val qEdge = qrChoice?.let { (_, md, qm) -> qm * md } ?: 0
        val qrOnly = qrChoice != null && boxW != null && boxH != null && run {
            val room = if (arrangement == LabelArrangement.SIDE_BY_SIDE) availW - qrBox - pad else availH - qrBox - pad
            room < mmDots(dpi, 6.0)
        }

        // ---- text ----
        var content = lines
        if (qrOmitted && idFallback != null && content.none { it.style == LineStyle.ID }) content = listOf(idFallback) + content
        content = content.filter { it.text.isNotBlank() }
        // Without a QR code the ID is the only way back to the find: it must be the last line to be dropped, so put it first.
        if (qrOmitted) content = content.filter { it.style == LineStyle.ID } + content.filter { it.style != LineStyle.ID }

        // Gutter between QR code and text: one quiet zone (at least the margin).
        // Room above the first line for accents (caron, acute): the QR + text group starts this far below the margin.
        val lead = if (lines.isEmpty() && idFallback == null) 0 else mmDots(dpi, 1.2)
        val gap = qrChoice?.let { (_, md, qm) -> max(qm * md, pad) } ?: pad
        val textX: Int
        val textTop: Int
        val textW: Int?   // null = open-ended (landscape continuous)
        val textH: Int?   // null = open-ended (portrait continuous)
        if (qrOnly || content.isEmpty()) {
            textX = 0; textTop = 0; textW = 0; textH = 0
        } else if (arrangement == LabelArrangement.SIDE_BY_SIDE) {
            textX = if (qrOmitted) pad else qEdge + qrSide + gap
            textTop = pad
            textW = if (boxW == null) maxLen - textX - pad else boxW - textX - pad
            textH = if (boxH == null) null else boxH - 2 * pad - lead
        } else {
            textX = pad
            textTop = max(pad, qEdge) + qrSide + gap
            textW = (boxW ?: across) - 2 * pad
            textH = if (boxH == null) null else boxH - textTop - pad - lead
        }

        val fit = if (textW == 0 || content.isEmpty()) TextFit(emptyList(), 0f, 0f, emptyList(), 0f)
        else fitText(content, textW!!, textH?.toFloat(), meter, dpi, landscape && boxW == null, softH = if (textH == null) qrSide.toFloat() else null)

        // ---- canvas size ----
        val canvasW: Int
        val canvasH: Int
        if (landscape) {
            canvasH = across
            val natural = if (qrOnly || content.isEmpty()) max(pad, qEdge) + qrSide + max(pad, qEdge) else textX + ceil(fit.maxLineWidth.toDouble()).toInt() + pad
            canvasW = fixedLength ?: natural.coerceIn(spec.minLengthDots, maxLen)
        } else {
            canvasW = across
            val natural = when (arrangement) {
                LabelArrangement.SIDE_BY_SIDE -> max(pad + lead, qEdge) + max(qrSide, ceil(fit.totalHeight.toDouble()).toInt()) + max(pad, qEdge)
                LabelArrangement.STACKED -> max(pad + lead, qEdge) + qrSide + gap + ceil(fit.totalHeight.toDouble()).toInt() + pad
            }
            canvasH = fixedLength ?: natural.coerceIn(spec.minLengthDots, spec.maxLengthDots)
        }

        // ---- positions ----
        // One rule everywhere: the QR code's top edge is aligned with the cap height of the first text line; the group
        // (QR + text, whichever is taller) is top-aligned on an open-ended roll and centred in a fixed-size area.
        val first = fit.lines.firstOrNull()
        val capShift = first?.let { meter.ascent(it.style, it.size) - meter.capHeight(it.style, it.size) } ?: 0f
        // Visual height of the text block from the first cap top to the last line's bottom.
        val textVisual = if (first == null) 0f else fit.totalHeight - capShift
        val sideBySide = arrangement == LabelArrangement.SIDE_BY_SIDE && !qrOnly && qrChoice != null && first != null
        // Room above the first line for accents (caron, acute): the group starts a little below the margin.
        val groupH = if (sideBySide) max(qrSide.toFloat(), textVisual) else if (qrChoice != null && first != null) qrSide + gap + fit.totalHeight else max(qrSide.toFloat(), textVisual)
        // The QR code keeps its quiet zone from the top edge, so the group never starts closer than that.
        val topMin = max((pad + lead).toFloat(), qEdge.toFloat())
        val wishedTop = if (fixedLength != null || landscape) max(topMin, (canvasH - groupH) / 2f) else topMin
        // Never let the group run past the bottom edge on tight stock (a 3 dot QR module grid nearly fills 18 mm tape).
        val groupTop = max(2f, min(wishedTop, canvasH - groupH - 2f))
        val qrPlacement: QrPlacement? = qrChoice?.let { (opt, md, qm) ->
            when {
                qrOnly -> QrPlacement(opt, (canvasW - qrSide) / 2, (canvasH - qrSide) / 2, md, qm)
                else -> QrPlacement(opt, qEdge, groupTop.roundToInt(), md, qm)
            }
        }

        val placed = ArrayList<PlacedText>()
        if (fit.lines.isNotEmpty() && first != null) {
            // First line: cap top on the QR top (side by side), or directly under the QR (stacked); without a QR, at the group top.
            val capTop = when {
                qrPlacement != null && arrangement == LabelArrangement.SIDE_BY_SIDE && !qrOnly -> qrPlacement.y.toFloat()
                // Under the code the text starts a full quiet zone below it, accents included (the ascent line, not the cap line).
                qrPlacement != null && arrangement == LabelArrangement.STACKED -> (qrPlacement.y + qrSide + gap) + capShift
                else -> groupTop
            }
            var y = capTop - capShift
            for (l in fit.lines) {
                placed += PlacedText(l.text, l.style, textX.toFloat(), y + meter.ascent(l.style, l.size), l.size)
                y += meter.lineHeight(l.style, l.size)
            }
        }
        return LabelPlan(spec.media, spec.family, dpi, landscape, arrangement, canvasW, canvasH, qrPlacement, qrOmitted, placed, fit.dropped, pad)
    }

    private class FitLine(val text: String, val style: LineStyle, val size: Float)
    private class TextFit(val lines: List<FitLine>, val totalHeight: Float, val maxLineWidth: Float, val dropped: List<LabelLine>, val t: Float)

    /**
     * Largest uniform size step at which [content] fits [w] x [h] (h null = unbounded), then dropped lines, then ellipsis.
     * [singleLine] forces one line per entry (landscape continuous: the label grows to the text).
     */
    private fun fitText(content: List<LabelLine>, w: Int, h: Float?, meter: TextMeter, dpi: Int, singleLine: Boolean, softH: Float? = null): TextFit {
        fun sizeOf(style: LineStyle, t: Float): Float {
            val (mn, mx) = sizeMm.getValue(style)
            return mmDots(dpi, mn + (mx - mn) * t.toDouble()).toFloat()
        }

        fun layout(items: List<LabelLine>, t: Float): TextFit {
            val out = ArrayList<FitLine>()
            var total = 0f
            var maxW = 0f
            for (item in items) {
                val size = sizeOf(item.style, t)
                val wrapped = wrap(item.text, item.style, size, w.toFloat(), if (singleLine) 1 else item.maxLines, meter)
                for (line in wrapped) {
                    out += FitLine(line, item.style, size)
                    total += meter.lineHeight(item.style, size)
                    maxW = max(maxW, meter.width(line, item.style, size))
                }
            }
            return TextFit(out, total, maxW, emptyList(), t)
        }

        if (h == null) {
            // Open-ended: the biggest type for which the text block is no taller than the QR code (balanced), else normal size.
            if (softH != null && softH > 0f) {
                var tt = MAX_T
                while (tt > 1f) {
                    val f = layout(content, tt)
                    if (f.totalHeight <= softH) return f
                    tt -= 0.1f
                }
            }
            return layout(content, 1f)
        }
        var t = MAX_T
        while (t >= -0.001f) {
            val f = layout(content, max(t, 0f))
            if (f.totalHeight <= h) return f
            t -= 0.1f
        }
        // Even the minimum size does not fit: drop lines from the end.
        var keep = content.size - 1
        while (keep >= 1) {
            val f = layout(content.take(keep), 0f)
            if (f.totalHeight <= h) return TextFit(f.lines, f.totalHeight, f.maxLineWidth, content.drop(keep), 0f)
            keep--
        }
        // One line only: single-line ellipsis at minimum size, or nothing when even that is taller than the box.
        val first = content.first().copy(maxLines = 1)
        val f = layout(listOf(first), 0f)
        if (f.totalHeight <= h) return TextFit(f.lines, f.totalHeight, f.maxLineWidth, content.drop(1), 0f)
        // Emergency (3.5 mm tape): below the legibility floor, but the first line (the ID when there is no QR) is still better than nothing.
        var size = sizeOf(first.style, 0f)
        while (size > 8f && meter.lineHeight(first.style, size) > h) size -= 1f
        if (meter.lineHeight(first.style, size) > h) return TextFit(emptyList(), 0f, 0f, content, 0f)
        val text = ellipsize(first.text.trim(), first.style, size, w.toFloat(), meter)
        return TextFit(listOf(FitLine(text, first.style, size)), meter.lineHeight(first.style, size), meter.width(text, first.style, size), content.drop(1), 0f)
    }

    /** Greedy word wrap to at most [maxLines] lines of [maxW] dots; the last line is ellipsised when text remains. */
    fun wrap(text: String, style: LineStyle, size: Float, maxW: Float, maxLines: Int, meter: TextMeter): List<String> {
        val queue = ArrayDeque(text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() })
        val lines = ArrayList<String>()
        while (queue.isNotEmpty()) {
            if (lines.size >= maxLines - 1) {
                lines += ellipsize(queue.joinToString(" "), style, size, maxW, meter)
                break
            }
            var cur = ""
            while (queue.isNotEmpty()) {
                val cand = if (cur.isEmpty()) queue.first() else cur + " " + queue.first()
                if (meter.width(cand, style, size) <= maxW) { cur = cand; queue.removeFirst() } else break
            }
            if (cur.isEmpty()) {
                // The next word alone is wider than the column: split it.
                val word = queue.removeFirst()
                val cut = cutToFit(word, style, size, maxW, meter)
                lines += cut
                val rest = word.drop(cut.length)
                if (rest.isNotEmpty()) queue.addFirst(rest)
            } else {
                lines += cur
            }
        }
        return lines
    }

    private fun cutToFit(s: String, style: LineStyle, size: Float, maxW: Float, meter: TextMeter): String {
        var end = s.length
        while (end > 1 && meter.width(s.substring(0, end), style, size) > maxW) end--
        return s.substring(0, end)
    }

    fun ellipsize(s: String, style: LineStyle, size: Float, maxW: Float, meter: TextMeter): String {
        if (meter.width(s, style, size) <= maxW) return s
        var end = s.length
        while (end > 0 && meter.width(s.substring(0, end).trimEnd() + "…", style, size) > maxW) end--
        return if (end <= 0) "…" else s.substring(0, end).trimEnd() + "…"
    }

    /** Everything the planner placed lies within the printable canvas (used by tests and as a runtime assertion). */
    fun inBounds(plan: LabelPlan, meter: TextMeter): Boolean {
        plan.qr?.let {
            if (it.x < 0 || it.y < 0 || it.x + it.sideDots > plan.canvasWidth || it.y + it.sideDots > plan.canvasHeight) return false
        }
        for (t in plan.texts) {
            val w = meter.width(t.text, t.style, t.sizeDots)
            if (t.x < 0f || t.x + w > plan.canvasWidth + 0.5f) return false
            if (t.baselineY - meter.ascent(t.style, t.sizeDots) < -0.5f || t.baselineY + meter.descent(t.style, t.sizeDots) > plan.canvasHeight + 0.5f) return false
        }
        return true
    }
}
