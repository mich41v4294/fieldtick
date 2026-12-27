package app.fieldtick.ui.group

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.fieldtick.groupui.R
import app.fieldtick.groupui.vm.Exportable
import app.fieldtick.groupui.ui.leaderboardKindTitle
import app.fieldtick.groupui.ui.leaderboardNote
import app.fieldtick.groupui.ui.leaderboardUnrankedText
import app.fieldtick.groupui.ui.leaderboardValueText
import app.fieldtick.model.board.BoardEntry
import app.fieldtick.model.board.BoardKind
import app.fieldtick.model.board.LeaderboardCsv
import java.io.File

/** Writes the shareable files of a leaderboard: a CSV of every board and a PNG card of the board on screen. Never includes private finds. */
object LeaderboardShare {
    fun safeName(raw: String): String = raw.replace(Regex("[^\\p{L}\\p{N}._-]+"), "_").trim('_').take(40).ifEmpty { "leaderboard" }

    fun title(context: Context, e: Exportable): String =
        listOfNotNull(e.groupName.ifBlank { null }, e.outingName?.ifBlank { null }).joinToString(" · ").ifEmpty { context.getString(R.string.ft_grp_lb_title) }

    /** "3 finds are left out of the find boards (not marked as shareable)…", null when nothing was left out. */
    fun leftOutNote(context: Context, e: Exportable): String? =
        e.set.findsLeftOut.takeIf { it > 0 }?.let { context.resources.getQuantityString(R.plurals.ft_grp_lb_left_out, it, it) }

    fun writeCsv(context: Context, e: Exportable, target: File): File {
        target.writeText(LeaderboardCsv.render(e.set, title(context, e), leftOutNote(context, e)), Charsets.UTF_8)
        return target
    }

    /** A 1080 px wide card of the selected board (top [MAX_ROWS] rows). */
    fun renderCard(context: Context, e: Exportable): Bitmap {
        val board = e.set.board(e.kind)?.entries.orEmpty()
        val ranked = board.filter { it.rank != null }.take(MAX_ROWS)
        val unranked = board.filter { it.rank == null }.take((MAX_ROWS - ranked.size).coerceAtLeast(0))
        val rows = ranked + unranked
        val w = 1080
        val pad = 64f
        val ink = Color.rgb(0xE6, 0xE1, 0xE5)
        val dim = Color.rgb(0xB0, 0xAB, 0xB0)
        val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 52f; typeface = Typeface.DEFAULT_BOLD }
        val sub = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x9F, 0xD3, 0xA5); textSize = 40f; typeface = Typeface.DEFAULT_BOLD }
        val row = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 40f }
        val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = dim; textSize = 30f }
        val width = (w - 2 * pad).toInt()
        fun layout(text: String, p: TextPaint) = StaticLayout.Builder.obtain(text, 0, text.length, p, width).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        val head = layout(title(context, e), title)
        val boardTitle = layout(context.getString(leaderboardKindTitle(e.kind)), sub)
        val noteText = listOfNotNull(context.getString(leaderboardNote(e.kind)), leftOutNote(context, e)).joinToString("\n")
        val note = layout(noteText, small)
        val footer = layout(context.getString(R.string.ft_grp_lb_card_footer), small)
        val rowH = 72f
        val h = (pad + head.height + 16 + boardTitle.height + 24 + rows.size * rowH + 24 + note.height + 24 + footer.height + pad).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(0x1C, 0x1B, 0x1F))
        var y = pad
        fun draw(l: StaticLayout) { c.save(); c.translate(pad, y); l.draw(c); c.restore(); y += l.height }
        draw(head); y += 16; draw(boardTitle); y += 24
        for (r in rows) {
            val base = y + rowH * 0.68f
            c.drawText(r.rank?.toString() ?: "–", pad, base, row)
            val value = entryValue(context, e.kind, r).replace("\u2060", "")
            val valueW = row.measureText(value)
            val nameMax = w - 2 * pad - 70f - valueW - 24f
            val name = android.text.TextUtils.ellipsize(r.name, row, nameMax.coerceAtLeast(120f), android.text.TextUtils.TruncateAt.END).toString()
            c.drawText(name, pad + 70f, base, row)
            c.drawText(value, w - pad - valueW, base, row)
            y += rowH
        }
        y += 24; draw(note); y += 24; draw(footer)
        return bmp
    }

    private fun entryValue(context: Context, kind: BoardKind, r: BoardEntry): String =
        r.value?.let { leaderboardValueText(context, kind, it) } ?: context.getString(leaderboardUnrankedText(r.unranked))

    const val MAX_ROWS = 8
}
