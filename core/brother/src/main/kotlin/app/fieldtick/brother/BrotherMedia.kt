package app.fieldtick.brother

enum class MediaKind {
    /** QL DK continuous roll (length is whatever is printed). */
    CONTINUOUS,

    /** QL DK pre-cut label; the length is fixed. */
    DIE_CUT,

    /** QL DK round die-cut label (width = length = diameter). */
    DIE_CUT_ROUND,

    /** PT TZe laminated / non-laminated / fabric... tape. */
    TZE_TAPE,

    /** PT HSe heat-shrink tube (2:1). */
    HSE_TUBE,
    ;

    val isFixedLength: Boolean get() = this == DIE_CUT || this == DIE_CUT_ROUND
}

/**
 * Print-head pins used for a medium: [leftPins] / [rightPins] are the margins as Brother's tables give them (the
 * reference counts the head from the *right* margin side, see [RasterEncoder]); [printPins] is the printable width in
 * dots; [printLengthDots] is the printable length of a die-cut label (0 for continuous media).
 */
data class MediaGeometry(val leftPins: Int, val printPins: Int, val rightPins: Int, val printLengthDots: Int = 0)

/**
 * A loaded roll / tape / label stock.
 *
 * [widthMm] / [lengthMm] are what the printer reports in its status reply and what the print-information command
 * wants (length 0 = continuous). [id] is stable and is what gets stored in settings.
 */
class BrotherMedia internal constructor(
    val id: String,
    val kind: MediaKind,
    val widthMm: Int,
    val lengthMm: Int,
    val displayName: String,
    private val geometries: Map<RasterFamily, MediaGeometry>,
    /** Models that cannot take this stock although their family can (QL-1115NWB and 103 mm media). */
    private val excluded: Set<BrotherModel> = emptySet(),
    /** TZe tape type bytes the printer may report (laminated 01, non-laminated 03, ...); empty for QL stock. */
    internal val ptStatusTypes: Set<Int> = emptySet(),
) {
    fun geometry(family: RasterFamily): MediaGeometry? = geometries[family]

    fun isSupportedBy(model: BrotherModel): Boolean = model !in excluded && geometries.containsKey(model.family)

    /** Geometry for [model] (throws when [isSupportedBy] is false). */
    fun geometryFor(model: BrotherModel): MediaGeometry =
        requireNotNull(geometry(model.family)) { "$displayName is not available for ${model.displayName}" }.also {
            require(model !in excluded) { "$displayName is not supported by ${model.displayName}" }
        }

    /** Printable width in mm for [family] (e.g. 58.9 for the 62 mm roll on a 300 dpi head). */
    fun printWidthMm(family: RasterFamily): Double = family.dotsToMm(geometries.getValue(family).printPins)

    val isContinuous: Boolean get() = !kind.isFixedLength
    val isFixedLength: Boolean get() = kind.isFixedLength

    /** Value of `n2` of the print-information command (QL: 0Ah/0Bh; PT: 00h, HSe 2:1: 11h). */
    val printInfoType: Int
        get() = when (kind) {
            MediaKind.CONTINUOUS -> 0x0A
            MediaKind.DIE_CUT, MediaKind.DIE_CUT_ROUND -> 0x0B
            MediaKind.TZE_TAPE -> 0x00
            MediaKind.HSE_TUBE -> 0x11
        }

    override fun toString() = "BrotherMedia($id)"
    override fun equals(other: Any?) = other is BrotherMedia && other.id == id
    override fun hashCode() = id.hashCode()
}

/**
 * The media tables. Pin counts and printable lengths are transcribed from the "2.3.5 Raster line" and "2.3.2 Page
 * size" tables of the references named in docs/printing/BROTHER.md.
 */
object BrotherMedias {
    private val q7 = RasterFamily.QL_720
    private val q12 = RasterFamily.QL_1296
    private val p5 = RasterFamily.PT_560
    private val p1 = RasterFamily.PT_128

    private fun g(l: Int, p: Int, r: Int, len: Int = 0) = MediaGeometry(l, p, r, len)

    private fun continuous(w: Int, g720: MediaGeometry?, g1296: MediaGeometry?, excluded: Set<BrotherModel> = emptySet()): BrotherMedia =
        BrotherMedia(
            id = "ql-c$w", kind = MediaKind.CONTINUOUS, widthMm = w, lengthMm = 0, displayName = "$w mm continuous",
            geometries = buildMap { g720?.let { put(q7, it) }; g1296?.let { put(q12, it) } }, excluded = excluded,
        )

    private fun dieCut(w: Int, l: Int, g720: MediaGeometry?, g1296: MediaGeometry?, excluded: Set<BrotherModel> = emptySet()): BrotherMedia =
        BrotherMedia(
            id = "ql-d${w}x$l", kind = MediaKind.DIE_CUT, widthMm = w, lengthMm = l, displayName = "$w × $l mm label",
            geometries = buildMap { g720?.let { put(q7, it) }; g1296?.let { put(q12, it) } }, excluded = excluded,
        )

    private fun round(d: Int, g720: MediaGeometry, g1296: MediaGeometry): BrotherMedia =
        BrotherMedia(
            id = "ql-r$d", kind = MediaKind.DIE_CUT_ROUND, widthMm = d, lengthMm = d, displayName = "$d mm round label",
            geometries = mapOf(q7 to g720, q12 to g1296),
        )

    private val no1115 = setOf(BrotherModel.QL_1115NWB)

    private fun tze(w: Int, label: String, g560: MediaGeometry?, g128: MediaGeometry?): BrotherMedia =
        BrotherMedia(
            id = "pt-tze$label", kind = MediaKind.TZE_TAPE, widthMm = w, lengthMm = 0, displayName = "$label mm tape",
            geometries = buildMap { g560?.let { put(p5, it) }; g128?.let { put(p1, it) } },
            ptStatusTypes = setOf(0x01, 0x03, 0x04, 0x14, 0x15),
        )

    private fun hse(widthStatus: Int, label: String, g: MediaGeometry): BrotherMedia =
        BrotherMedia(
            id = "pt-hse$label", kind = MediaKind.HSE_TUBE, widthMm = widthStatus, lengthMm = 0, displayName = "HS $label mm tube",
            geometries = mapOf(p5 to g), ptStatusTypes = setOf(0x11),
        )

    /** QL continuous DK rolls. 102 / 103 mm exist only on the 1296-pin models. */
    val QL_CONTINUOUS: List<BrotherMedia> = listOf(
        continuous(12, g(585, 106, 29), g(1116, 106, 74)),
        continuous(29, g(408, 306, 6), g(940, 306, 50)),
        continuous(38, g(295, 413, 12), g(827, 413, 56)),
        continuous(50, g(154, 554, 12), g(686, 554, 56)),
        continuous(54, g(130, 590, 0), g(662, 590, 44)),
        // The QL-1100 reference prints 544/696/44 here (sums to 1284, not 1296): the right margin is 56 like its neighbours.
        continuous(62, g(12, 696, 12), g(544, 696, 56)),
        continuous(102, null, g(76, 1164, 56)),
        continuous(103, null, g(58, 1200, 38), excluded = no1115),
    )

    /** QL die-cut DK labels (width x length in mm). */
    val QL_DIE_CUT: List<BrotherMedia> = listOf(
        dieCut(17, 54, g(555, 165, 0, 566), g(1087, 165, 44, 566)),
        dieCut(17, 87, g(555, 165, 0, 956), g(1087, 165, 44, 956)),
        dieCut(23, 23, g(442, 236, 42, 202), g(975, 236, 85, 202)),
        dieCut(29, 42, g(408, 306, 6, 425), g(940, 306, 50, 425)),
        dieCut(29, 90, g(408, 306, 6, 991), g(940, 306, 50, 991)),
        dieCut(38, 90, g(295, 413, 12, 991), g(827, 413, 56, 991)),
        dieCut(39, 48, g(289, 425, 6, 495), g(821, 425, 50, 495)),
        dieCut(52, 29, g(142, 578, 0, 271), g(674, 578, 44, 271)),
        dieCut(54, 29, g(59, 602, 59, 271), null),
        dieCut(60, 86, g(24, 672, 24, 954), g(556, 672, 68, 954)),
        // Reference: 554/696/56 (sums to 1306); same stock width as the continuous roll, so 544/696/56.
        dieCut(62, 29, g(12, 696, 12, 271), g(544, 696, 56, 271)),
        dieCut(62, 100, g(12, 696, 12, 1109), g(544, 696, 56, 1109)),
        dieCut(102, 51, null, g(76, 1164, 56, 526)),
        dieCut(102, 152, null, g(76, 1164, 56, 1660)),
        dieCut(103, 164, null, g(58, 1200, 38, 1822), excluded = no1115),
        round(12, g(513, 94, 113, 94), g(1046, 94, 156, 94)),
        round(24, g(442, 236, 42, 236), g(975, 236, 85, 236)),
        round(58, g(51, 618, 51, 618), g(584, 618, 94, 618)),
    )

    /** PT TZe tapes (laminated and the other TZe families share the geometry). 3.5 mm reports width 4. */
    val PT_TZE: List<BrotherMedia> = listOf(
        tze(4, "3.5", g(248, 48, 264), g(52, 24, 52)),
        tze(6, "6", g(240, 64, 256), g(48, 32, 48)),
        tze(9, "9", g(219, 106, 235), g(39, 50, 39)),
        tze(12, "12", g(197, 150, 213), g(29, 70, 29)),
        tze(18, "18", g(155, 234, 171), g(8, 112, 8)),
        tze(24, "24", g(112, 320, 128), g(0, 128, 0)),
        tze(36, "36", g(45, 454, 61), null),
    )

    /** HSe heat-shrink tube, 2:1 (P900 family only). Status width in mm is the nominal tape class (6, 9, 12, 18, 24). */
    val PT_HSE: List<BrotherMedia> = listOf(
        hse(6, "5.8", g(244, 56, 260)),
        hse(9, "8.8", g(224, 96, 240)),
        hse(12, "11.7", g(206, 132, 222)),
        hse(18, "17.7", g(166, 212, 182)),
        hse(24, "23.6", g(144, 256, 160)),
    )

    val ALL: List<BrotherMedia> = QL_CONTINUOUS + QL_DIE_CUT + PT_TZE + PT_HSE

    fun byId(id: String?): BrotherMedia? = ALL.firstOrNull { it.id == id }

    /** Everything [model] can print on. */
    fun forModel(model: BrotherModel): List<BrotherMedia> = ALL.filter { it.isSupportedBy(model) }
}
