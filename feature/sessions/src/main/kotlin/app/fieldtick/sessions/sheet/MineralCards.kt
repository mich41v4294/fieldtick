package app.fieldtick.sessions.sheet

import android.content.res.Resources
import android.graphics.Bitmap
import app.fieldtick.export.CoordinateBlur
import app.fieldtick.geo.Coordinates
import app.fieldtick.model.DoseFormat
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.qr.FindLink
import app.fieldtick.qr.label.PaperSize
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.Catalogue
import app.fieldtick.sessions.model.CatalogueItem
import app.fieldtick.sessions.model.Lists
import app.fieldtick.sessions.model.PhotoRef
import app.fieldtick.sessions.ui.BrotherTexts
import app.fieldtick.signal.spectrum.HintConfidence
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

/** What a mineral sheet shows. Everything that identifies the place is opt-in or opt-out here, never implicit. */
data class MineralSheetOptions(
    val photo: Boolean = true,
    /** The walk / site name ("Halda Jáchymov"). */
    val place: Boolean = true,
    /** Coordinates, rounded with the user's sharing blur; own finds only, off by default. */
    val coordinates: Boolean = false,
    val note: Boolean = true,
    val qr: Boolean = true,
)

/** One mineral sheet job: the finished cards, the page format and what to do with the PDF. */
class MineralSheetRequest(
    val cards: List<MineralCard>,
    val format: app.fieldtick.qr.label.LabelFormat,
    val output: app.fieldtick.sessions.model.LabelOutputKind,
    /** Name of the print job in the system print dialog (already localised). */
    val jobName: String,
)

/** Turns catalogue items into [MineralCard]s: formatting, wording and the privacy rules of what may be printed. */
object MineralCards {
    /** Printed numbers: a rock's net rate with its uncertainty in one scaled unit: `1,84 ± 0,06 μSv/h`. */
    fun netText(netMicroSvH: Double, sigmaMicroSvH: Double, locale: Locale, unit: DoseRateUnit): String {
        if (!netMicroSvH.isFinite()) return DoseFormat.DASH
        // Rocks read well inside three digits of the chosen unit; only a very hot sample needs the unit to scale up.
        if (abs(unit.fromMicroSvH(netMicroSvH)) < 999.5) {
            return SessionFormat.withSigma(netMicroSvH, sigmaMicroSvH, locale, unit) + SessionFormat.NBSP + unit.label
        }
        val m = DoseFormat.doseRate(netMicroSvH, unit, locale)
        if (!sigmaMicroSvH.isFinite() || sigmaMicroSvH <= 0.0) return m.toString()
        val s = DoseFormat.doseRate(sigmaMicroSvH, unit, locale, scaleLike = netMicroSvH)
        return m.value + SessionFormat.NBSP + "±" + SessionFormat.NBSP + s.value + SessionFormat.NBSP + m.unit
    }

    /**
     * The place line of a card. The walk name when [MineralSheetOptions.place]; coordinates only when asked for AND the
     * find is the user's own ([CatalogueItem.coordinatesAllowed]: finds kept from a friend or imported from a trip never
     * print a position). Coordinates are snapped to the sharing blur grid, like the QR labels do.
     */
    fun placeText(item: CatalogueItem, options: MineralSheetOptions, blurMeters: Int): String {
        val parts = ArrayList<String>(2)
        if (options.place && item.site.isNotBlank()) parts += item.site.trim()
        if (options.coordinates && item.coordinatesAllowed) {
            var lat = item.find.lat ?: return parts.joinToString(" · ")
            var lon = item.find.lon ?: return parts.joinToString(" · ")
            if (!Coordinates.isUsable(lat, lon)) return parts.joinToString(" · ")
            var decimals = 5
            if (blurMeters > 0) {
                val b = CoordinateBlur.blur(lat, lon, blurMeters)
                lat = b.lat; lon = b.lon
                decimals = if (blurMeters >= 1000) 2 else 3
            }
            parts += SessionFormat.latLon(lat, lon, decimals)
        }
        return parts.joinToString(" · ")
    }

    private fun confidenceText(res: Resources, c: HintConfidence): String = res.getString(
        when (c) {
            HintConfidence.HIGH -> R.string.st_ms_conf_high
            HintConfidence.MEDIUM -> R.string.st_ms_conf_medium
            else -> R.string.st_ms_conf_low
        },
    )

    /**
     * "U-238 series · medium confidence · indicative"; [compact] (cards of a catalogue grid, where the footer already says
     * "indicative") gives "U-238 series · medium". Null when the rock has no spectrum hint.
     */
    fun chainLine(res: Resources, item: CatalogueItem, compact: Boolean = false): String? {
        val c = item.mainChain ?: return null
        val name = BrotherTexts.chainName(res, c)
        return if (compact) res.getString(R.string.st_ms_chain_short, name, confidenceText(res, c.confidence))
        else res.getString(R.string.st_ms_chain_fmt, name, confidenceText(res, c.confidence))
    }

    /** "Standard protocol · specimen · 94 s" or "Quick measurement · 22 s". */
    fun measurementLine(res: Resources, item: CatalogueItem): String {
        val r = item.rock
        return listOfNotNull(
            res.getString(if (r.compliant && r.protocolVersion != null) R.string.st_ms_protocol_standard else R.string.st_ms_protocol_quick),
            r.geometry?.takeIf { r.compliant }?.let {
                res.getString(if (it == Lists.GEOMETRY_OUTCROP) R.string.st_rock_geometry_outcrop else R.string.st_rock_geometry_specimen)
            },
            SessionFormat.duration((r.durationS * 1000).toLong()),
        ).joinToString(" · ")
    }

    fun title(res: Resources, item: CatalogueItem, locale: Locale, zone: ZoneId): String =
        item.title.ifBlank { res.getString(R.string.st_rock_unnamed, SessionFormat.shortDay(item.wallMs, locale, zone)) }

    /**
     * One card per item. [loadPhoto] must return a fresh bitmap (the painter recycles it) and is only called while the
     * card is drawn; [photoPx] is the longer side to decode (see [MineralSheetPdf.PHOTO_PX_CARD] / `PHOTO_PX_PAGE`).
     */
    fun build(
        items: List<CatalogueItem>,
        options: MineralSheetOptions,
        res: Resources,
        locale: Locale,
        zone: ZoneId,
        unit: DoseRateUnit,
        blurMeters: Int,
        photoPx: Int,
        loadPhoto: (PhotoRef, Int) -> Bitmap?,
    ): List<MineralCard> = items.map { item ->
        val r = item.rock
        val rows = ArrayList<Pair<String, String>>()
        if (r.backgroundKnown) {
            rows += res.getString(R.string.st_ms_row_score) to netText(r.netMicroSvH, r.netMicroSvHSigma, locale, unit)
            if (r.ratio != null) rows += res.getString(R.string.st_ms_row_ratio) to SessionFormat.ratio(r.ratio, locale)
            if (r.significance > 0) rows += res.getString(R.string.st_ms_row_signif) to SessionFormat.sigma(r.significance, locale)
        } else {
            rows += res.getString(R.string.st_ms_row_contact) to DoseFormat.doseRate(r.contactMicroSvH, unit, locale).toString()
        }
        chainLine(res, item, compact = photoPx <= MineralSheetPdf.PHOTO_PX_CARD)?.let { rows += res.getString(R.string.st_ms_row_chain) to it }
        val detector = listOf(r.deviceModel).filter { it.isNotBlank() }
        if (detector.isNotEmpty()) rows += res.getString(R.string.st_ms_row_detector) to detector.joinToString()
        rows += res.getString(R.string.st_ms_row_measurement) to measurementLine(res, item)
        item.find.observer?.takeIf { it.isNotBlank() }?.let { rows += res.getString(R.string.st_ms_row_by) to it }

        val place = placeText(item, options, blurMeters)
        val link = if (options.qr && item.linked) FindLink.forUuid(item.find.uuid) else null
        val photo = item.photo?.takeIf { options.photo }
        MineralCard(
            title = title(res, item, locale, zone),
            subtitle = listOf(SessionFormat.date(item.wallMs, locale, zone), place).filter { it.isNotBlank() }.joinToString(" · "),
            // PDFs use the micro sign U+00B5 like the text exports (the screen unit label carries U+03BC).
            rows = rows.map { (k, v) -> k to v.replace('\u03BC', '\u00B5') },
            note = if (options.note) item.find.note.trim().replace(Regex("\\s+"), " ") else "",
            photo = photo?.let { p -> { loadPhoto(p, photoPx) } },
            placeholderGlyph = if (options.photo) Catalogue.glyph(item.mainChain) else "",
            qrPayload = link?.toUri(),
            labelId = link?.labelId.orEmpty(),
            footer = res.getString(R.string.st_ms_footer),
        )
    }

    /** The default paper for a locale (Letter in North America, A4 elsewhere). */
    fun defaultPaper(locale: Locale): PaperSize = PaperSize.forCountry(locale.country)
}
