package app.fieldtick.signal.spectrum

import kotlin.math.abs
import kotlin.math.exp

/**
 * A radiation chain / source the analysis can report. Kept apart from [Series] (which drives plot markers and
 * colours) so adding anthropogenic sources here cannot break exhaustive `when`s elsewhere.
 *
 * Natural chains are "secular equilibrium" abstractions: the U-238 chain stands for its gamma-emitting
 * Ra-226 / Pb-214 / Bi-214 part (plus Th-234 and natural U-235 at their natural activity ratio), the Th-232
 * chain for Ac-228 / Pb-212 / Bi-212 / Tl-208.
 */
enum class Chain(val label: String, val natural: Boolean) {
    K40("K-40", true),
    U238("U-238 chain", true),
    TH232("Th-232 chain", true),
    CS137("Cs-137", false),
    CO60("Co-60", false),
    AM241("Am-241", false),
    I131("I-131", false),
}

/**
 * One gamma line of the analysis library.
 *
 * @property intensity photons per decay of the chain's parent (natural chains, secular equilibrium) or per
 *   decay of the nuclide (anthropogenic), branching already folded in.
 * @property key line used for chain scoring and shown in the line table (weak and low-energy lines only
 *   appear in the templates).
 */
data class AnalysisLine(
    val energyKeV: Double,
    val intensity: Double,
    val nuclide: String,
    val chain: Chain,
    val key: Boolean = true,
)

/**
 * Gamma-line library of the spectrum analysis.
 *
 * The natural-chain and Cs-137 / Am-241 lines are taken from [IsotopeLibrary] (the project's existing, tested
 * constants, originally from NNDC NuDat / the Decay Data Evaluation Project). Added here:
 *  - Co-60: 1173.228 keV (99.85 %), 1332.492 keV (99.9826 %) — NNDC NuDat 3 / LNHB Table de Radionucléides.
 *  - I-131: 80.185 keV (2.62 %), 284.305 keV (6.12 %), 364.489 keV (81.5 %), 636.989 keV (7.16 %),
 *    722.911 keV (1.77 %) — NNDC NuDat 3 / LNHB (rounded to the precision the detector can use).
 *  - U-235 lines enter the U-238 chain template at the natural activity ratio.
 * References: https://www.nndc.bnl.gov/nudat3/ and http://www.lnhb.fr/nuclear-data/nuclear-data-table/ .
 */
object AnalysisLibrary {
    private fun chainOf(s: Series): Chain = when (s) {
        Series.K40 -> Chain.K40
        Series.U238, Series.U235 -> Chain.U238
        Series.TH232 -> Chain.TH232
        Series.CS137 -> Chain.CS137
        Series.AM241 -> Chain.AM241
    }

    val lines: List<AnalysisLine> = buildList {
        for (l in IsotopeLibrary.lines) {
            val w = if (l.series == Series.U235) IsotopeClassifier.U235_ACTIVITY_RATIO else 1.0
            // Th-234 63/93 keV sit under the Pb K x-ray region and the electronic threshold: template only.
            val key = l.primary && l.series != Series.U235 && (l.energyKeV >= 150.0 || l.series == Series.AM241)
            add(AnalysisLine(l.energyKeV, l.intensity * w, l.nuclide, chainOf(l.series), key))
        }
        add(AnalysisLine(1173.2, 0.9985, "Co-60", Chain.CO60))
        add(AnalysisLine(1332.5, 0.9998, "Co-60", Chain.CO60))
        add(AnalysisLine(80.2, 0.0262, "I-131", Chain.I131, key = false))
        add(AnalysisLine(284.3, 0.0612, "I-131", Chain.I131))
        add(AnalysisLine(364.5, 0.815, "I-131", Chain.I131))
        add(AnalysisLine(637.0, 0.0716, "I-131", Chain.I131))
        add(AnalysisLine(722.9, 0.0177, "I-131", Chain.I131, key = false))
    }

    fun linesOf(chain: Chain): List<AnalysisLine> = lines.filter { it.chain == chain }

    fun keyLinesOf(chain: Chain): List<AnalysisLine> = lines.filter { it.chain == chain && it.key }

    /** Relative expected full-energy signal of a line: intensity × efficiency model. */
    fun weight(line: AnalysisLine, efficiencyExponent: Double = -1.3): Double =
        line.intensity * IsotopeClassifier.efficiency(line.energyKeV, efficiencyExponent)

    /** Library lines within [toleranceKeV] of [energyKeV], best (closeness × expected signal) first. */
    fun match(energyKeV: Double, toleranceKeV: Double, keyOnly: Boolean = false): List<AnalysisLine> {
        val s = (toleranceKeV / 1.1774).coerceAtLeast(1e-6)
        return lines
            .filter { (!keyOnly || it.key) && abs(it.energyKeV - energyKeV) <= toleranceKeV }
            .sortedByDescending { l ->
                val z = (l.energyKeV - energyKeV) / s
                exp(-0.5 * z * z) * weight(l) * (if (l.chain.natural) 1.0 else 0.05)
            }
    }
}
