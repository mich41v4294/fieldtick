package app.fieldtick.model.board

import kotlin.math.roundToLong

/** The boards, in display order. */
enum class BoardKind {
    /**
     * The fair comparison: each member's best find as a multiple of THEIR OWN detector's background reading. A ratio
     * cancels the detector's sensitivity, which counts per second (cps) cannot do: cps is relative to the detector and
     * must never be compared between detectors.
     */
    FAIR,
    FINDS,

    /** Highest dose rate (µSv/h) of a single shared find. Informative, not a fair comparison between detectors. */
    HOTTEST,

    /** Ground the member was first to cover (m²). */
    GROUND,

    /** Longest walk of one outing (m). */
    WALK,
}

/** Why a member has no rank on a board. */
enum class Unranked {
    NONE, NO_DETECTOR, NO_FINDS, NO_READING, NO_TRACK,

    /** Exports only: the member's finds are not marked as shareable (or the member does not allow public sharing). */
    NOT_PUBLIC,
}

/**
 * One row. [value] meaning depends on the board: ratio (FAIR), count (FINDS), µSv/h (HOTTEST), m² (GROUND), m (WALK).
 * [findUuid] links to the find that earned the value (FAIR, HOTTEST); [memberKey] links to the member.
 */
data class BoardEntry(
    /** Competition rank (1, 1, 3), null when [unranked] is not NONE. */
    val rank: Int?,
    val memberKey: String,
    val name: String,
    val colourArgb: Int,
    val isMe: Boolean,
    val hasDetector: Boolean,
    val value: Double?,
    val findUuid: String?,
    val findName: String?,
    /** Peak dose rate (µSv/h) of the find behind [value], for the second line of the FAIR board. */
    val doseMicroSvH: Double?,
    val unranked: Unranked = Unranked.NONE,
    /** The find behind [value] is one of the viewer's own Private finds (on-screen only). */
    val privateToMe: Boolean = false,
)

data class Leaderboard(val kind: BoardKind, val entries: List<BoardEntry>) {
    val ranked: List<BoardEntry> get() = entries.filter { it.rank != null }
}

data class BoardSet(
    val boards: List<Leaderboard>,
    /** How many outings the numbers cover. */
    val outings: Int,
    /** True when the viewer's own Private finds are counted: such a set may be shown, never exported. */
    val includesPrivate: Boolean,
    /**
     * Finds kept out of the find boards (fair comparison, hottest find) by the public filter of an export: they still count
     * on the finds board, but their names, doses and positions are not in the set. 0 on screen.
     */
    val findsLeftOut: Int = 0,
) {
    fun board(kind: BoardKind): Leaderboard? = boards.firstOrNull { it.kind == kind }
    val isEmpty: Boolean get() = boards.all { b -> b.ranked.isEmpty() }
}

/** Ranking math, pure and shared by the outing view, the group view, the CSV and the image card. */
object Leaderboards {
    private class Acc(var name: String, var colour: Int, var nameAtMs: Long) {
        var isMe = false
        var hasDetector = false
        var finds = 0
        var publicFinds = 0
        var bestRatio: ArchivedFind? = null
        var bestRatioPrivate = false
        var hottest: ArchivedFind? = null
        var hottestPrivate = false
        var areaM2 = 0.0
        var longestWalkM = 0.0
        var hasTrack = false
    }

    /**
     * Boards over [archives] of ONE group whose start lies in `[fromMs, toMs]` (either bound open). With a single
     * archive this is the outing board. Friends' numbers come only from what they shared; [includeViewerPrivate]
     * adds the viewer's own Private finds to the viewer's row (on-screen only).
     */
    fun compute(
        archives: List<OutingArchive>,
        fromMs: Long? = null,
        toMs: Long? = null,
        includeViewerPrivate: Boolean = false,
        /**
         * For exports (CSV, image card): which finds may appear with their name and numbers. Finds it refuses still count on the
         * FINDS board (a count), but never decide the FAIR or HOTTEST value. Null = everything (the on-screen view).
         */
        publicFind: ((ArchivedFind, ArchivedMember) -> Boolean)? = null,
    ): BoardSet {
        val used = archives.filter { (fromMs == null || it.startMs >= fromMs) && (toMs == null || it.startMs <= toMs) }
            .sortedBy { it.startMs }
        val acc = LinkedHashMap<String, Acc>()
        var usedPrivate = false
        var leftOut = 0
        for (a in used) {
            val membersOfArchive = a.members.associateBy { it.key }
            for (m in a.members) {
                // Oldest to newest, so the newest name and colour win.
                val x = acc.getOrPut(m.key) { Acc(m.name, m.colourArgb, a.startMs) }
                x.name = m.name; x.colour = m.colourArgb; x.nameAtMs = a.startMs
                if (m.isMe) x.isMe = true
                if (m.hasDetector) x.hasDetector = true
            }
            fun add(f: ArchivedFind, private: Boolean) {
                val x = acc[f.memberKey] ?: return
                x.finds++
                if (f.ratioMilli != null || f.doseNSvH > 0) x.hasDetector = true
                val m = membersOfArchive[f.memberKey]
                if (publicFind != null && (m == null || !publicFind(f, m))) { leftOut++; return }
                x.publicFinds++
                if (f.ratioMilli != null) {
                    val b = x.bestRatio
                    if (b == null || f.ratioMilli > b.ratioMilli!! || (f.ratioMilli == b.ratioMilli && f.doseNSvH > b.doseNSvH)) { x.bestRatio = f; x.bestRatioPrivate = private }
                }
                val h = x.hottest
                if (h == null || f.doseNSvH > h.doseNSvH) { x.hottest = f; x.hottestPrivate = private }
            }
            for (f in a.finds) add(f, false)
            if (includeViewerPrivate) {
                val mine = a.members.filter { it.isMe }.map { it.key }.toSet()
                for (f in a.viewerPrivateFinds) if (f.memberKey in mine) { add(f, true); usedPrivate = true }
            }
            for (t in a.tracks) acc[t.memberKey]?.let {
                if (t.distanceM > 0) it.hasTrack = true
                if (t.distanceM > it.longestWalkM) it.longestWalkM = t.distanceM
            }
            for (c in a.coverage) acc[c.memberKey]?.let { it.areaM2 += c.areaM2 }
        }
        val boards = BoardKind.entries.map { kind -> Leaderboard(kind, rankBoard(kind, acc, acc.keys.toList())) }
        return BoardSet(boards, used.size, usedPrivate, leftOut)
    }

    private fun rankBoard(kind: BoardKind, acc: Map<String, Acc>, order: List<String>): List<BoardEntry> {
        class Row(val key: String, val x: Acc, val tie: Long?, val value: Double?, val find: ArchivedFind?, val priv: Boolean, val why: Unranked)
        val rows = order.map { key ->
            val x = acc.getValue(key)
            when (kind) {
                BoardKind.FAIR -> {
                    val f = x.bestRatio
                    when {
                        f != null -> Row(key, x, f.ratioMilli!!.toLong(), f.ratioMilli!! / 1000.0, f, x.bestRatioPrivate, Unranked.NONE)
                        x.finds > 0 && x.publicFinds == 0 -> Row(key, x, null, null, null, false, Unranked.NOT_PUBLIC)
                        x.finds > 0 -> Row(key, x, null, null, null, false, Unranked.NO_READING)
                        !x.hasDetector -> Row(key, x, null, null, null, false, Unranked.NO_DETECTOR)
                        else -> Row(key, x, null, null, null, false, Unranked.NO_FINDS)
                    }
                }
                BoardKind.FINDS ->
                    if (x.finds > 0) Row(key, x, x.finds.toLong(), x.finds.toDouble(), null, false, Unranked.NONE)
                    else Row(key, x, null, null, null, false, Unranked.NO_FINDS)
                BoardKind.HOTTEST -> {
                    val f = x.hottest
                    when {
                        f != null && f.doseNSvH > 0 -> Row(key, x, f.doseNSvH, f.doseNSvH / 1000.0, f, x.hottestPrivate, Unranked.NONE)
                        f != null -> Row(key, x, null, null, null, false, Unranked.NO_READING)
                        x.finds > 0 -> Row(key, x, null, null, null, false, Unranked.NOT_PUBLIC)
                        !x.hasDetector -> Row(key, x, null, null, null, false, Unranked.NO_DETECTOR)
                        else -> Row(key, x, null, null, null, false, Unranked.NO_FINDS)
                    }
                }
                BoardKind.GROUND ->
                    if (x.areaM2 >= 1.0) Row(key, x, x.areaM2.roundToLong(), x.areaM2, null, false, Unranked.NONE)
                    else Row(key, x, null, null, null, false, if (x.hasDetector) Unranked.NO_TRACK else Unranked.NO_DETECTOR)
                BoardKind.WALK ->
                    if (x.longestWalkM >= 1.0) Row(key, x, x.longestWalkM.roundToLong(), x.longestWalkM, null, false, Unranked.NONE)
                    else Row(key, x, null, null, null, false, Unranked.NO_TRACK)
            }
        }
        val ranked = rows.filter { it.tie != null }
            .sortedWith(
                compareByDescending<Row> { it.tie }
                    .thenByDescending { it.find?.doseNSvH ?: 0L }
                    .thenBy { it.x.name.lowercase() }
                    .thenBy { it.key },
            )
        val out = ArrayList<BoardEntry>(rows.size)
        var rank = 0
        var previous: Long? = null
        for ((i, r) in ranked.withIndex()) {
            if (r.tie != previous) { rank = i + 1; previous = r.tie }
            out += entry(r.x, r.key, rank, r.value, r.find, r.priv, Unranked.NONE)
        }
        val rest = rows.filter { it.tie == null }.sortedWith(compareBy({ it.x.name.lowercase() }, { it.key }))
        for (r in rest) out += entry(r.x, r.key, null, null, null, false, r.why)
        return out
    }

    private fun entry(x: Acc, key: String, rank: Int?, value: Double?, f: ArchivedFind?, priv: Boolean, why: Unranked) = BoardEntry(
        rank = rank, memberKey = key, name = x.name, colourArgb = x.colour, isMe = x.isMe, hasDetector = x.hasDetector,
        value = value, findUuid = f?.uuid, findName = f?.name, doseMicroSvH = f?.let { it.doseNSvH / 1000.0 }, unranked = why, privateToMe = priv,
    )
}
