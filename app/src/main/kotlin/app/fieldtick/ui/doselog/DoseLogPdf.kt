package app.fieldtick.ui.doselog

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.fieldtick.R
import app.fieldtick.data.doselog.DoseComparison
import app.fieldtick.data.doselog.DoseReport
import app.fieldtick.data.doselog.DoseSource
import app.fieldtick.model.DoseLogConfig
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale

/** A plain A4 summary of the dose log (platform [PdfDocument], no dependencies): totals, months, the largest sessions. */
object DoseLogPdf {
    private const val W = 595
    private const val H = 842
    private const val MARGIN = 48f

    fun render(context: Context, report: DoseReport, config: DoseLogConfig, generatedAtMs: Long): ByteArray {
        val res = context.resources
        val locale = res.configuration.locales[0] ?: Locale.getDefault()
        val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = 0xFF202020.toInt() }
        val small = TextPaint(body).apply { textSize = 9f; color = 0xFF505050.toInt() }
        val head = TextPaint(body).apply { textSize = 13f; typeface = Typeface.DEFAULT_BOLD }
        val title = TextPaint(body).apply { textSize = 22f; typeface = Typeface.DEFAULT_BOLD }
        val doc = PdfDocument()
        var page = 0
        var current: PdfDocument.Page? = null
        var y = MARGIN

        fun newPage() {
            current?.let { doc.finishPage(it) }
            page++
            current = doc.startPage(PdfDocument.PageInfo.Builder(W, H, page).create())
            y = MARGIN
        }

        fun text(raw: String, paint: TextPaint, gapAfter: Float = 6f, indent: Float = 0f) {
            val s = raw.replace("\u2060", "").replace('\u03BC', '\u00B5') // exported PDF: no invisible word joiners, micro sign U+00B5 like the other exports
            val width = (W - 2 * MARGIN - indent).toInt()
            val layout = StaticLayout.Builder.obtain(s, 0, s.length, paint, width).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
            if (y + layout.height > H - MARGIN) newPage()
            val c = current!!.canvas
            c.save(); c.translate(MARGIN + indent, y); layout.draw(c); c.restore()
            y += layout.height + gapAfter
        }

        fun row(leftRaw: String, rightRaw: String) {
            val left = leftRaw.replace('\u03BC', '\u00B5')
            val right = rightRaw.replace('\u03BC', '\u00B5')
            if (y + 16 > H - MARGIN) newPage()
            val c = current!!.canvas
            c.drawText(left, MARGIN, y + 11, body)
            c.drawText(right, W - MARGIN - body.measureText(right), y + 11, body)
            y += 16
        }

        fun dose(v: Double) = DoseLogFormat.doseText(v, locale)
        val dateFmt = DateFormat.getDateInstance(DateFormat.MEDIUM, locale)

        newPage()
        text(res.getString(R.string.ft_dl_pdf_title), title, 4f)
        text(res.getString(R.string.ft_dl_pdf_created, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(generatedAtMs))), small, 12f)
        text(res.getString(R.string.ft_dl_disclaimer_title) + ". " + res.getString(R.string.ft_dl_disclaimer_body), body, 14f)

        text(res.getString(R.string.ft_dl_pdf_totals), head, 6f)
        val since = report.startDate?.let { res.getString(R.string.ft_dl_total_since, dateFmt.format(Date.from(it.atStartOfDay(report.zone).toInstant()))) } ?: res.getString(R.string.ft_dl_total_all)
        row(since, dose(report.sinceStart))
        row(res.getString(R.string.ft_dl_today), dose(report.today))
        row(res.getString(R.string.ft_dl_month), dose(report.thisMonth))
        row(res.getString(R.string.ft_dl_year), dose(report.thisYear))
        y += 6
        val days = DoseComparison.backgroundDays(report.sinceStart, config.backgroundMicroSvH)?.let { DoseLogFormat.wholeDays(it) }
        val ref = DoseLogFormat.editable(config.backgroundMicroSvH, locale) + DoseLogFormat.NBSP + res.getString(R.string.ft_dl_unit_usvh)
        text(
            (if (days != null) res.getQuantityString(R.plurals.ft_dl_cmp_days, days, days) else res.getString(R.string.ft_dl_cmp_less)) + ". " +
                res.getString(R.string.ft_dl_cmp_ref, ref, dose(DoseComparison.microSvPerDay(config.backgroundMicroSvH))),
            body, 4f,
        )
        text(res.getString(R.string.ft_dl_cmp_scope) + " " + res.getString(R.string.ft_dl_cmp_source), small, 14f)

        text(res.getString(R.string.ft_dl_pdf_months), head, 6f)
        val months = report.byMonth.entries.sortedByDescending { it.key }.take(12)
        if (months.isEmpty()) text(res.getString(R.string.ft_dl_empty_title), body)
        for ((m, v) in months) row(m.month.getDisplayName(TextStyle.FULL_STANDALONE, locale) + " " + m.year, dose(v))
        y += 10

        text(res.getString(R.string.ft_dl_top_header), head, 6f)
        for (s in report.sessions.take(10)) {
            val x = s.session
            val source = res.getString(if (x.source == DoseSource.DEVICE) R.string.ft_dl_source_device else R.string.ft_dl_source_integrated)
            row((x.name.ifBlank { null }?.let { "$it, " } ?: "") + dateFmt.format(Date(x.startWallMs)) + " · " + source, dose(s.microSv))
        }
        y += 10
        text(res.getString(R.string.ft_dl_sources, report.deviceCounterSessions, report.integratedSessions), small, 2f)
        if (report.excludedImported > 0) text(res.getString(R.string.ft_dl_excluded, report.excludedImported), small, 2f)

        current?.let { doc.finishPage(it) }
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }
}
