package app.fieldtick.signal.spectrum

/** Decay series / source a gamma line belongs to. */
enum class Series(val label: String) {
    K40("K-40"),
    U238("U-238 series"),
    TH232("Th-232 series"),
    U235("U-235"),
    CS137("Cs-137"),
    AM241("Am-241"),
}

/**
 * One gamma line.
 *
 * @property intensity photons per decay of the *series parent* in secular equilibrium (branching already
 *   folded in, e.g. Tl-208 583 keV = 85 % × 35.9 %), used to weight lines within a series.
 * @property primary shown as a marker in the UI and used for peak identification.
 */
data class GammaLine(
    val energyKeV: Double,
    val intensity: Double,
    val nuclide: String,
    val series: Series,
    val primary: Boolean = true,
)

/** Reference gamma lines for prospecting (natural K/U/Th series plus common check/fallout sources). */
object IsotopeLibrary {
    val lines: List<GammaLine> = listOf(
        // K-40
        GammaLine(1460.8, 0.1066, "K-40", Series.K40),
        // U-238 series (Ra-226 → Pb-214 → Bi-214 and Th-234)
        GammaLine(63.3, 0.037, "Th-234", Series.U238),
        GammaLine(92.6, 0.043, "Th-234", Series.U238),
        GammaLine(186.2, 0.036, "Ra-226", Series.U238),
        GammaLine(242.0, 0.073, "Pb-214", Series.U238, primary = false),
        GammaLine(295.2, 0.184, "Pb-214", Series.U238),
        GammaLine(351.9, 0.356, "Pb-214", Series.U238),
        GammaLine(609.3, 0.455, "Bi-214", Series.U238),
        GammaLine(768.4, 0.049, "Bi-214", Series.U238, primary = false),
        GammaLine(934.1, 0.031, "Bi-214", Series.U238, primary = false),
        GammaLine(1120.3, 0.149, "Bi-214", Series.U238),
        GammaLine(1238.1, 0.058, "Bi-214", Series.U238, primary = false),
        GammaLine(1377.7, 0.040, "Bi-214", Series.U238, primary = false),
        GammaLine(1408.0, 0.024, "Bi-214", Series.U238, primary = false),
        GammaLine(1729.6, 0.029, "Bi-214", Series.U238, primary = false),
        GammaLine(1764.5, 0.153, "Bi-214", Series.U238),
        GammaLine(1847.4, 0.021, "Bi-214", Series.U238, primary = false),
        GammaLine(2204.1, 0.049, "Bi-214", Series.U238, primary = false),
        // U-235 (186 keV overlaps Ra-226)
        GammaLine(185.7, 0.572, "U-235", Series.U235),
        // Th-232 series
        GammaLine(238.6, 0.436, "Pb-212", Series.TH232),
        GammaLine(338.3, 0.113, "Ac-228", Series.TH232),
        GammaLine(583.2, 0.304, "Tl-208", Series.TH232),
        GammaLine(727.3, 0.067, "Bi-212", Series.TH232, primary = false),
        GammaLine(794.9, 0.043, "Ac-228", Series.TH232, primary = false),
        GammaLine(860.6, 0.045, "Tl-208", Series.TH232, primary = false),
        GammaLine(911.2, 0.258, "Ac-228", Series.TH232),
        GammaLine(964.8, 0.050, "Ac-228", Series.TH232, primary = false),
        GammaLine(969.0, 0.158, "Ac-228", Series.TH232),
        GammaLine(1588.2, 0.032, "Ac-228", Series.TH232, primary = false),
        GammaLine(2614.5, 0.358, "Tl-208", Series.TH232),
        // Man-made / check sources
        GammaLine(661.7, 0.851, "Cs-137", Series.CS137),
        GammaLine(59.5, 0.359, "Am-241", Series.AM241),
    )

    /** Lines suitable as UI markers. */
    val primaryLines: List<GammaLine> get() = lines.filter { it.primary }

    fun linesOf(series: Series): List<GammaLine> = lines.filter { it.series == series }

    /**
     * Library lines within [toleranceKeV] of [energyKeV], nearest first; primary lines win ties within
     * half the tolerance.
     */
    fun match(energyKeV: Double, toleranceKeV: Double): List<GammaLine> = lines
        .filter { kotlin.math.abs(it.energyKeV - energyKeV) <= toleranceKeV }
        .sortedWith(compareBy({ kotlin.math.abs(it.energyKeV - energyKeV) > toleranceKeV / 2 || !it.primary }, { kotlin.math.abs(it.energyKeV - energyKeV) }))
}
