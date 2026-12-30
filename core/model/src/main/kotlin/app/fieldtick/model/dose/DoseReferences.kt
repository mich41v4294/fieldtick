package app.fieldtick.model.dose

import kotlin.math.abs
import kotlin.math.log10

/** Everyday and medical reference doses a measured dose is compared with. Sources: docs/design/DOSE_COMPARISONS.md. */
enum class DoseRefId(val microSv: Double, val family: DoseRefFamily) {
    BANANA(0.1, DoseRefFamily.FOOD), // Banana equivalent dose, K-40 in one banana (ICRP ingestion coefficient; informal unit).
    FLIGHT_HOUR(4.0, DoseRefFamily.FLIGHT), // Derived from SKYbrary "Cosmic Radiation" (about 60 µSv return transatlantic) and CDC "Air Travel".
    DENTAL_XRAY(5.0, DoseRefFamily.MEDICAL), // RadiologyInfo.org (ACR/RSNA), 0.005 mSv.
    NATURAL_DAY(2400.0 / 365.0, DoseRefFamily.BACKGROUND), // UNSCEAR 2008 Annex B, 2.4 mSv/year divided by 365.
    TRANSATLANTIC_FLIGHT(30.0, DoseRefFamily.FLIGHT), // Half of the SKYbrary return-flight figure (60 µSv); consistent with CDC "Air Travel".
    CHEST_XRAY(100.0, DoseRefFamily.MEDICAL), // RadiologyInfo.org, 0.1 mSv.
    MAMMOGRAM(280.0, DoseRefFamily.MEDICAL), // RadiologyInfo.org, screening digital mammography 0.28 mSv.
    HEAD_CT(1_600.0, DoseRefFamily.MEDICAL), // RadiologyInfo.org, CT of the brain 1.6 mSv.
    NATURAL_YEAR(2_400.0, DoseRefFamily.BACKGROUND), // UNSCEAR 2008 Annex B, world-average natural background 2.4 mSv/year.
    CHEST_CT(6_100.0, DoseRefFamily.MEDICAL), // RadiologyInfo.org, 6.1 mSv.
    ABDOMEN_CT(7_700.0, DoseRefFamily.MEDICAL), // RadiologyInfo.org, abdomen and pelvis CT 7.7 mSv.
    OCCUPATIONAL_LIMIT(20_000.0, DoseRefFamily.LIMIT), // ICRP Publication 103 (2007), 20 mSv/year averaged over five years.
}

/** Reference points of one kind; a comparison list shows at most one of each, so it stays varied. */
enum class DoseRefFamily { FOOD, FLIGHT, BACKGROUND, MEDICAL, LIMIT }

/**
 * [microSv] expressed in units of [ref]. [ratio] below 1 means "less than one [ref]" (only produced for the banana, the
 * smallest reference).
 */
data class DoseComparison(val ref: DoseRefId, val ratio: Double) {
    val lessThanOne: Boolean get() = ratio < 1.0
}

object DoseReferences {
    /** All reference points, smallest dose first. */
    val all: List<DoseRefId> = DoseRefId.entries.sortedBy { it.microSv }

    private val MIN = DoseRefId.BANANA.microSv
    private val MAX = DoseRefId.OCCUPATIONAL_LIMIT.microSv

    /** A comparison reads naturally from "about 1x" to a few hundred; beyond that another reference fits better. */
    private const val MAX_RATIO = 1000.0

    /** The multiple a comparison is ideally about (log scale): "3 x" reads better than "900 x" or "1.1 x". */
    private val TARGET = log10(3.0)

    /** [microSv] in units of [ref]; null when the dose is not a positive finite number. */
    fun ratio(microSv: Double, ref: DoseRefId): Double? =
        if (microSv.isFinite() && microSv > 0.0) microSv / ref.microSv else null

    /**
     * Up to [max] comparisons for [microSv], smallest reference first. Each [DoseRefFamily] contributes its reference whose
     * ratio is closest (on a log scale) to about 3x, among those with a ratio from 1 to 1000; the occupational limit also
     * qualifies at any larger ratio, so a huge dose still gets an answer. A dose below one banana yields just that
     * banana ([DoseComparison.lessThanOne]). Zero, negative, NaN and infinite doses yield none.
     */
    fun compare(microSv: Double, max: Int = 3): List<DoseComparison> {
        if (!microSv.isFinite() || microSv <= 0.0 || max <= 0) return emptyList()
        val candidates = all.mapNotNull { ref ->
            val r = microSv / ref.microSv
            val fits = r >= 1.0 && (r < MAX_RATIO || ref == DoseRefId.OCCUPATIONAL_LIMIT)
            if (fits) DoseComparison(ref, r) else null
        }
        if (candidates.isEmpty()) return listOf(DoseComparison(DoseRefId.BANANA, microSv / MIN))
        return candidates
            .groupBy { it.ref.family }
            .map { (_, list) -> list.minBy { score(it.ratio) } }
            .sortedBy { score(it.ratio) }
            .take(max)
            .sortedBy { it.ref.microSv }
    }

    private fun score(ratio: Double): Double = abs(log10(ratio) - TARGET)

    /**
     * Position of [microSv] on the log scale of the reference ladder, 0 (at the banana) to 1 (at the occupational
     * limit); values outside are clamped. NaN, zero and negative give 0.
     */
    fun logFraction(microSv: Double): Float {
        if (!microSv.isFinite() || microSv <= 0.0) return 0f
        val f = (log10(microSv) - log10(MIN)) / (log10(MAX) - log10(MIN))
        return f.coerceIn(0.0, 1.0).toFloat()
    }
}
