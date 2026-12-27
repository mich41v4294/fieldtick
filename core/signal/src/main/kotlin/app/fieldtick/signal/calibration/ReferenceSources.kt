package app.fieldtick.signal.calibration

/** One gamma line used as a calibration anchor. */
data class ReferenceLine(
    val energyKeV: Double,
    /** Emitting nuclide, e.g. "Tl-208". */
    val nuclide: String,
    /**
     * Weak line (few photons per decay, or rarely strong in the materials users hold): searched for, but only
     * pre-selected when it is found with good significance.
     */
    val weak: Boolean = false,
)

/**
 * Sub-chains whose activities can differ from each other in real materials (and so may not be assumed in secular
 * equilibrium): radon loss separates Ra-226 progeny from the uranium head; chemically separated thorium (welding
 * rods, gas mantles) lacks Ra-228/Ac-228 for decades while Th-228 progeny are present; soil Th/U/K ratios vary.
 */
enum class EmissionGroup { K40, U_HEAD, RA226, TH_RA228, TH_TH228, CS137, AM241 }

/**
 * A gamma (or K x-ray) emission of a source, photons per decay of the chain head, used to predict how much
 * unresolved neighbours pull a single-peak fit of a [ReferenceLine] ([PeakAssigner]).
 */
data class Emission(val energyKeV: Double, val photonsPerDecay: Double, val group: EmissionGroup)

/**
 * Sources a user can plausibly hold, with the lines worth fitting and all emissions with ≥ ~1 % photons per decay
 * (neighbours that can bias a fit). Energies and emission probabilities: LNHB/DDEP recommended data
 * (Nucleide-Lara, lnhb.fr/nuclides/<nuclide>.lara.txt; Tl-208 × 0.3594 Bi-212 branch, U-235 × 0.046 natural
 * activity ratio). Reference energies are rounded to 0.1 keV (≤ 0.05 keV, far below the fit's systematic floor).
 */
enum class ReferenceSource(
    val id: String,
    val lines: List<ReferenceLine>,
    /** Minimum useful measuring time with a 1 in³ CsI(Tl) detector at typical activity, minutes. */
    val suggestedMinutes: Int,
    /** The line that shows first and tells the user the measurement is long enough. */
    val anchorKeV: Double,
    /** Everything the source emits that can overlap the [lines] at scintillator resolution. */
    val emissions: List<Emission>,
    /**
     * Plausible activity ratios of the [EmissionGroup]s in real materials (scale per group, missing = 1), besides
     * secular equilibrium; a line's predicted neighbour pull is the worst over these.
     */
    val disequilibria: List<Map<EmissionGroup, Double>> = emptyList(),
) {
    /** Potassium salt (salt substitute, fertiliser). Single line: no calibration alone, an anchor in a combination. */
    K40("k40", listOf(ReferenceLine(1460.8, "K-40")), 30, 1460.8, Emissions.K),

    /**
     * Thoriated welding rod / lantern mantle / monazite sand. Ac-228 911.2 keV is offered but, at scintillator
     * resolution, merges with Ac-228 964.8 + 969.0 keV (21 % vs 26 % photons per decay, 58 keV away): a single-peak
     * fit lands ~20 keV high, so it is not pre-selected there ([PeakNote.CROWDED]).
     */
    TH232(
        "th232",
        listOf(
            ReferenceLine(238.6, "Pb-212"), ReferenceLine(583.2, "Tl-208"),
            ReferenceLine(911.2, "Ac-228"), ReferenceLine(2614.5, "Tl-208"),
        ),
        20,
        238.6,
        Emissions.TH,
        // Chemically separated thorium (rods, mantles) starts without Ra-228/Ac-228 while Th-228 follows thorium.
        // Bateman ingrowth (Ra-228 T½ 5.75 a, Th-228 1.912 a; LNHB): Ac-228 / Th-228 progeny runs from 0 up to a
        // maximum of 1.21 about 8 years after separation, then back to 1.
        listOf(mapOf(EmissionGroup.TH_RA228 to 0.2), mapOf(EmissionGroup.TH_RA228 to 1.21)),
    ),

    /**
     * Uranium ore / radium (Ra-226 with its radon progeny Pb-214 and Bi-214). Not uranium glass or other refined
     * uranium: without Ra-226 ingrowth (Th-230, 75 000 years) Pb-214/Bi-214 lines are absent there. 186.2 keV is
     * Ra-226 186.2 plus U-235 185.7 keV in natural uranium; Pb-214 295.2/351.9 keV overlap each other.
     */
    RA226(
        "ra226",
        listOf(
            ReferenceLine(186.2, "Ra-226", weak = true), ReferenceLine(295.2, "Pb-214"), ReferenceLine(351.9, "Pb-214"),
            ReferenceLine(609.3, "Bi-214"), ReferenceLine(1120.3, "Bi-214"), ReferenceLine(1764.5, "Bi-214"),
        ),
        20,
        609.3,
        Emissions.U,
        // Radon loss (Pb-214/Bi-214 below the uranium head) or leached uranium (radium progeny above it).
        listOf(mapOf(EmissionGroup.RA226 to 0.3), mapOf(EmissionGroup.U_HEAD to 0.3)),
    ),

    /** Cs-137 check source (the 661.7 keV gamma is emitted by its daughter Ba-137m). */
    CS137("cs137", listOf(ReferenceLine(661.7, "Cs-137")), 5, 661.7, Emissions.CS),

    /** Am-241 (smoke detector foil; reachable only if the detector registers < 100 keV). */
    AM241("am241", listOf(ReferenceLine(59.5, "Am-241")), 10, 59.5, Emissions.AM),

    /**
     * Natural background: K-40, Bi-214 and Tl-208 lines show after long measurements. Bi-214 609.3 keV sits
     * 26 keV from Tl-208 583.2 keV (both always present in soil), so it is not pre-selected at scintillator
     * resolution.
     */
    BACKGROUND(
        "background",
        listOf(
            ReferenceLine(609.3, "Bi-214", weak = true), ReferenceLine(1460.8, "K-40"),
            ReferenceLine(1764.5, "Bi-214", weak = true), ReferenceLine(2614.5, "Tl-208", weak = true),
        ),
        720,
        1460.8,
        Emissions.BACKGROUND,
        // Soil Th/U/K ratios vary about threefold around the world averages (UNSCEAR 2000, Annex B).
        listOf(
            mapOf(EmissionGroup.U_HEAD to 3.0, EmissionGroup.RA226 to 3.0),
            mapOf(EmissionGroup.TH_RA228 to 3.0, EmissionGroup.TH_TH228 to 3.0),
            mapOf(EmissionGroup.K40 to 3.0),
        ),
    );

    /** Lines of several sources, one per energy (a line in two sources is kept once, keeping the non-weak variant). */
    companion object {
        fun combinedLines(sources: Collection<ReferenceSource>): List<ReferenceLine> =
            sources.flatMap { it.lines }.groupBy { it.energyKeV }.map { (_, g) -> g.firstOrNull { !it.weak } ?: g.first() }
                .sortedBy { it.energyKeV }

        fun byId(id: String): ReferenceSource? = entries.firstOrNull { it.id == id }
    }
}

/** Emission lists (photons per 100 decays of the chain head → per decay), LNHB/DDEP. */
internal object Emissions {
    private const val TL = 0.3594 // Bi-212 → Tl-208 branch
    private const val U235 = 0.046 // U-235 / U-238 activity ratio in natural uranium

    private fun e(keV: Double, per100: Double, g: EmissionGroup) = Emission(keV, per100 / 100.0, g)

    val K = listOf(e(1460.822, 10.66, EmissionGroup.K40))

    val TH: List<Emission> = with(EmissionGroup.TH_RA228) {
        listOf(
            // Ac-228
            e(129.07, 2.42, this), e(209.25, 3.89, this), e(270.24, 3.46, this), e(328.00, 2.95, this), e(338.32, 11.27, this),
            e(409.46, 1.92, this), e(463.00, 4.40, this), e(794.95, 4.25, this), e(835.71, 1.61, this), e(840.38, 0.91, this),
            e(904.19, 0.77, this), e(911.20, 25.8, this), e(964.77, 4.99, this), e(968.97, 15.8, this), e(1495.9, 0.86, this),
            e(1588.2, 3.22, this), e(1630.6, 1.51, this),
        )
    } + with(EmissionGroup.TH_TH228) {
        listOf(
            // Pb-212 (+ Bi K x-rays), Ra-224, Bi-212, Tl-208
            e(74.82, 9.94, this), e(77.11, 16.63, this), e(87.35, 5.69, this), e(238.632, 43.26, this), e(300.089, 3.24, this),
            e(240.986, 4.12, this), e(727.33, 6.67, this), e(785.37, 1.10, this), e(1620.5, 1.47, this),
            e(2614.511, 99.755 * TL, this), e(583.187, 85.0 * TL, this), e(510.77, 22.5 * TL, this), e(860.53, 12.4 * TL, this),
            e(277.37, 6.6 * TL, this), e(763.45, 1.8 * TL, this),
        )
    }

    val U: List<Emission> = with(EmissionGroup.U_HEAD) {
        listOf(
            // Th-234, Pa-234m, U-235 (+ Th-231)
            e(63.29, 3.75, this), e(92.38, 2.18, this), e(92.80, 2.15, this), e(1001.03, 0.847, this),
            e(185.720, 57.0 * U235, this), e(143.77, 10.94 * U235, this), e(163.36, 5.08 * U235, this), e(205.32, 5.02 * U235, this),
        )
    } + with(EmissionGroup.RA226) {
        listOf(
            e(186.211, 3.555, this),
            // Pb-214 (+ Bi K x-rays)
            e(74.82, 6.26, this), e(77.11, 10.47, this), e(87.35, 3.59, this), e(241.997, 7.268, this), e(258.87, 0.53, this),
            e(295.224, 18.414, this), e(351.932, 35.60, this), e(785.96, 1.064, this),
            // Bi-214
            e(609.312, 45.49, this), e(665.453, 1.530, this), e(768.356, 4.892, this), e(806.174, 1.262, this), e(934.061, 3.10, this),
            e(1120.287, 14.91, this), e(1155.19, 1.635, this), e(1238.111, 5.831, this), e(1280.96, 1.435, this),
            e(1377.669, 3.968, this), e(1401.50, 1.330, this), e(1407.98, 2.389, this), e(1509.228, 2.128, this),
            e(1661.28, 1.048, this), e(1729.595, 2.844, this), e(1764.494, 15.31, this), e(1847.420, 2.025, this),
            e(2118.55, 1.158, this), e(2204.21, 4.913, this), e(2447.86, 1.548, this),
        )
    }

    val CS = listOf(e(661.657, 85.1, EmissionGroup.CS137), e(32.19, 3.66, EmissionGroup.CS137), e(31.82, 1.99, EmissionGroup.CS137), e(36.45, 1.35, EmissionGroup.CS137))

    val AM = listOf(e(59.5409, 35.92, EmissionGroup.AM241), e(26.3446, 2.31, EmissionGroup.AM241))

    /**
     * Soil at the UNSCEAR 2000 (Annex B) population-weighted world averages, Bq/kg: K-40 420, U-238 (Ra-226) 33,
     * Th-232 45 — photons per kg-second, scaled by 1/100 (only ratios matter).
     */
    val BACKGROUND: List<Emission> =
        K.map { it.copy(photonsPerDecay = it.photonsPerDecay * 4.2) } +
            U.map { it.copy(photonsPerDecay = it.photonsPerDecay * 0.33) } +
            TH.map { it.copy(photonsPerDecay = it.photonsPerDecay * 0.45) }
}
