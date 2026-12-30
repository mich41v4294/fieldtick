package app.fieldtick.signal.spectrum

/** How a nuclide decays (the main mode first in [ChainStep.modes]). */
enum class DecayMode { ALPHA, BETA_MINUS, ELECTRON_CAPTURE, ISOMERIC_TRANSITION }

/** A decay chain or stand-alone source the nuclide info sheet can show. */
enum class ChainId { U238, TH232, U235, K40, CS137, CS134, CO60, AM241, I131, BE7 }

/** Typical places a nuclide turns up; the UI has one plain-words sentence per entry. */
enum class SourceKind {
    RADON_PROGENY, THORON_PROGENY, URANIUM_ORE, THORIUM_MINERALS, THORIATED_PRODUCTS, LEGACY_RADIUM, POTASSIUM,
    FALLOUT, REACTOR_RELEASE, INDUSTRIAL_SOURCE, SMOKE_DETECTOR, CHECK_SOURCE, NUCLEAR_MEDICINE, COSMIC_RAYS,
}

/** Why a line of this nuclide says something about its parent (secular equilibrium); the UI has one note per entry. */
enum class EquilibriumNote { RADIUM_PROGENY, THORIUM_PROGENY, URANIUM_EARLY, URANIUM_235_OVERLAP, CESIUM_BARIUM, SHORT_LIVED }

/**
 * One decaying member of a chain.
 *
 * @property halfLifeS half-life in seconds (Julian year 31 557 600 s).
 * @property branchPercent share of the previous member's decays that lead here (null = all of them).
 */
data class ChainStep(
    val nuclide: String,
    val halfLifeS: Double,
    val modes: List<DecayMode>,
    val branchPercent: Double? = null,
)

/**
 * A decay chain from its parent to the stable end ([stableEnd], several entries when the last decay branches).
 * Minor side branches (below about 1 %, or that rejoin the main line) are left out; [truncated] marks a chain that
 * continues with further long-lived members.
 */
data class DecayChain(val id: ChainId, val steps: List<ChainStep>, val stableEnd: List<String>, val truncated: Boolean = false)

/** A gamma line shown on the info sheet: photons per decay of the nuclide itself. */
data class FactLine(val energyKeV: Double, val intensity: Double)

/**
 * Facts about one nuclide the spectrum can name.
 *
 * Half-life and decay modes come from the nuclide's [ChainStep] (one source); gamma lines come from [AnalysisLibrary]
 * (the identifier's own table, so the sheet and the peak labels can never disagree) plus [extraLines] for nuclides
 * the identifier does not report.
 *
 * @property parentFeed fraction of the chain parent's decays that pass through this nuclide: the library stores photons
 *   per parent decay, so lines are divided by it (Tl-208: 35.9 %).
 */
data class NuclideFacts(
    val id: String,
    val chain: ChainId,
    val sources: List<SourceKind>,
    val equilibrium: EquilibriumNote? = null,
    val extraLines: List<FactLine> = emptyList(),
    val parentFeed: Double = 1.0,
) {
    /** Chemical symbol: "Pb" for "Pb-214". */
    val symbol: String get() = id.substringBefore('-')

    /** Mass number: 214 for "Pb-214" and "Pa-234m". */
    val massNumber: Int get() = id.substringAfter('-').takeWhile { it.isDigit() }.toInt()
}

/** Offline decay-chain and nuclide facts for the spectrum info sheet. Sources and licences: docs/design/ISOTOPE_DATA.md. */
object NuclideCatalog {
    private const val YEAR = 31_557_600.0
    private const val DAY = 86_400.0
    private const val HOUR = 3_600.0
    private const val MIN = 60.0

    private val A = DecayMode.ALPHA
    private val B = DecayMode.BETA_MINUS
    private val EC = DecayMode.ELECTRON_CAPTURE
    private val IT = DecayMode.ISOMERIC_TRANSITION

    val chains: Map<ChainId, DecayChain> = listOf(
        DecayChain(
            ChainId.U238,
            listOf(
                ChainStep("U-238", 4.468e9 * YEAR, listOf(A)),
                ChainStep("Th-234", 24.10 * DAY, listOf(B)),
                ChainStep("Pa-234m", 1.159 * MIN, listOf(B, IT)),
                ChainStep("U-234", 2.455e5 * YEAR, listOf(A)),
                ChainStep("Th-230", 7.54e4 * YEAR, listOf(A)),
                ChainStep("Ra-226", 1600.0 * YEAR, listOf(A)),
                ChainStep("Rn-222", 3.8235 * DAY, listOf(A)),
                ChainStep("Po-218", 3.098 * MIN, listOf(A)),
                ChainStep("Pb-214", 26.916 * MIN, listOf(B)),
                ChainStep("Bi-214", 19.8 * MIN, listOf(B)),
                ChainStep("Po-214", 164.3e-6, listOf(A)),
                ChainStep("Pb-210", 22.2 * YEAR, listOf(B)),
                ChainStep("Bi-210", 5.012 * DAY, listOf(B)),
                ChainStep("Po-210", 138.376 * DAY, listOf(A)),
            ),
            listOf("Pb-206"),
        ),
        DecayChain(
            ChainId.TH232,
            listOf(
                ChainStep("Th-232", 1.405e10 * YEAR, listOf(A)),
                ChainStep("Ra-228", 5.75 * YEAR, listOf(B)),
                ChainStep("Ac-228", 6.15 * HOUR, listOf(B)),
                ChainStep("Th-228", 1.9116 * YEAR, listOf(A)),
                ChainStep("Ra-224", 3.6319 * DAY, listOf(A)),
                ChainStep("Rn-220", 55.6, listOf(A)),
                ChainStep("Po-216", 0.145, listOf(A)),
                ChainStep("Pb-212", 10.64 * HOUR, listOf(B)),
                ChainStep("Bi-212", 60.55 * MIN, listOf(B, A)),
                ChainStep("Tl-208", 3.058 * MIN, listOf(B), branchPercent = 35.9),
            ),
            listOf("Pb-208"),
        ),
        DecayChain(
            ChainId.U235,
            listOf(
                ChainStep("U-235", 7.04e8 * YEAR, listOf(A)),
                ChainStep("Th-231", 25.52 * HOUR, listOf(B)),
                ChainStep("Pa-231", 3.276e4 * YEAR, listOf(A)),
                ChainStep("Ac-227", 21.772 * YEAR, listOf(B, A)),
                ChainStep("Th-227", 18.68 * DAY, listOf(A)),
                ChainStep("Ra-223", 11.43 * DAY, listOf(A)),
                ChainStep("Rn-219", 3.96, listOf(A)),
                ChainStep("Po-215", 1.781e-3, listOf(A)),
                ChainStep("Pb-211", 36.1 * MIN, listOf(B)),
                ChainStep("Bi-211", 2.14 * MIN, listOf(A)),
                ChainStep("Tl-207", 4.77 * MIN, listOf(B)),
            ),
            listOf("Pb-207"),
        ),
        DecayChain(ChainId.K40, listOf(ChainStep("K-40", 1.248e9 * YEAR, listOf(B, EC))), listOf("Ca-40", "Ar-40")),
        DecayChain(
            ChainId.CS137,
            listOf(ChainStep("Cs-137", 30.04 * YEAR, listOf(B)), ChainStep("Ba-137m", 2.552 * MIN, listOf(IT), branchPercent = 94.4)),
            listOf("Ba-137"),
        ),
        DecayChain(ChainId.CS134, listOf(ChainStep("Cs-134", 2.0644 * YEAR, listOf(B))), listOf("Ba-134")),
        DecayChain(ChainId.CO60, listOf(ChainStep("Co-60", 5.2713 * YEAR, listOf(B))), listOf("Ni-60")),
        DecayChain(
            ChainId.AM241,
            listOf(ChainStep("Am-241", 432.6 * YEAR, listOf(A)), ChainStep("Np-237", 2.144e6 * YEAR, listOf(A))),
            listOf("Bi-209"),
            truncated = true,
        ),
        DecayChain(ChainId.I131, listOf(ChainStep("I-131", 8.0252 * DAY, listOf(B))), listOf("Xe-131")),
        DecayChain(ChainId.BE7, listOf(ChainStep("Be-7", 53.22 * DAY, listOf(EC))), listOf("Li-7")),
    ).associateBy { it.id }

    private val U238_ORE = listOf(SourceKind.URANIUM_ORE)

    val all: List<NuclideFacts> = listOf(
        NuclideFacts("Pb-214", ChainId.U238, listOf(SourceKind.RADON_PROGENY, SourceKind.URANIUM_ORE), EquilibriumNote.RADIUM_PROGENY),
        NuclideFacts("Bi-214", ChainId.U238, listOf(SourceKind.RADON_PROGENY, SourceKind.URANIUM_ORE), EquilibriumNote.RADIUM_PROGENY),
        NuclideFacts("Ra-226", ChainId.U238, listOf(SourceKind.URANIUM_ORE, SourceKind.LEGACY_RADIUM), EquilibriumNote.RADIUM_PROGENY),
        NuclideFacts("Th-234", ChainId.U238, U238_ORE, EquilibriumNote.URANIUM_EARLY),
        NuclideFacts(
            "Pa-234m", ChainId.U238, U238_ORE, EquilibriumNote.URANIUM_EARLY,
            extraLines = listOf(FactLine(1001.03, 0.00847), FactLine(766.36, 0.00323)),
        ),
        NuclideFacts("U-235", ChainId.U235, U238_ORE, EquilibriumNote.URANIUM_235_OVERLAP),
        NuclideFacts("Pb-212", ChainId.TH232, listOf(SourceKind.THORON_PROGENY, SourceKind.THORIUM_MINERALS), EquilibriumNote.THORIUM_PROGENY),
        NuclideFacts("Bi-212", ChainId.TH232, listOf(SourceKind.THORON_PROGENY, SourceKind.THORIUM_MINERALS), EquilibriumNote.THORIUM_PROGENY),
        NuclideFacts(
            "Tl-208", ChainId.TH232, listOf(SourceKind.THORIUM_MINERALS, SourceKind.THORIATED_PRODUCTS), EquilibriumNote.THORIUM_PROGENY,
            parentFeed = 0.359,
        ),
        NuclideFacts("Ac-228", ChainId.TH232, listOf(SourceKind.THORIUM_MINERALS, SourceKind.THORIATED_PRODUCTS), EquilibriumNote.THORIUM_PROGENY),
        NuclideFacts("K-40", ChainId.K40, listOf(SourceKind.POTASSIUM)),
        NuclideFacts("Cs-137", ChainId.CS137, listOf(SourceKind.FALLOUT, SourceKind.REACTOR_RELEASE, SourceKind.CHECK_SOURCE), EquilibriumNote.CESIUM_BARIUM),
        NuclideFacts(
            "Cs-134", ChainId.CS134, listOf(SourceKind.REACTOR_RELEASE),
            extraLines = listOf(
                FactLine(604.72, 0.9763), FactLine(795.86, 0.8547), FactLine(569.33, 0.1537),
                FactLine(801.95, 0.0869), FactLine(563.25, 0.0834), FactLine(1365.19, 0.0302),
            ),
        ),
        NuclideFacts("Co-60", ChainId.CO60, listOf(SourceKind.INDUSTRIAL_SOURCE)),
        NuclideFacts("Am-241", ChainId.AM241, listOf(SourceKind.SMOKE_DETECTOR, SourceKind.CHECK_SOURCE)),
        NuclideFacts("I-131", ChainId.I131, listOf(SourceKind.NUCLEAR_MEDICINE, SourceKind.REACTOR_RELEASE), EquilibriumNote.SHORT_LIVED),
        NuclideFacts("Be-7", ChainId.BE7, listOf(SourceKind.COSMIC_RAYS), extraLines = listOf(FactLine(477.62, 0.1044))),
    )

    private val byId: Map<String, NuclideFacts> = all.associateBy { it.id }

    /** Facts for a nuclide id as the identifier names it ("Pb-214"); null when unknown. */
    fun facts(nuclide: String): NuclideFacts? = byId[nuclide]

    /** The chain step describing how [facts] decays (half-life, modes). */
    fun step(facts: NuclideFacts): ChainStep =
        checkNotNull(chains.getValue(facts.chain).steps.firstOrNull { it.nuclide == facts.id }) { "${facts.id} missing from chain ${facts.chain}" }

    /** Strongest gamma lines (photons per decay of the nuclide), at most [max], strongest first. */
    fun gammaLines(facts: NuclideFacts, max: Int = 4): List<FactLine> {
        val fromLibrary = AnalysisLibrary.lines.filter { it.nuclide == facts.id }
            .map { FactLine(it.energyKeV, (it.intensity / facts.parentFeed).coerceAtMost(1.0)) }
        // The identifier folds natural U-235 lines in at the natural activity ratio; the sheet shows per-decay values.
        val lines = if (facts.id == "U-235") IsotopeLibrary.lines.filter { it.nuclide == "U-235" }.map { FactLine(it.energyKeV, it.intensity) } else fromLibrary
        return (lines + facts.extraLines).sortedByDescending { it.intensity }.take(max)
    }

    /** Every nuclide id the identifier can name (for the data tests). */
    fun identifiedNuclides(): Set<String> = (IsotopeLibrary.lines.map { it.nuclide } + AnalysisLibrary.lines.map { it.nuclide }).toSet()
}
