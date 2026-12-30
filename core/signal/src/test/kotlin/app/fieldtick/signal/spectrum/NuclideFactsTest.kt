package app.fieldtick.signal.spectrum

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Integrity of the bundled nuclide / decay-chain data (see docs/design/ISOTOPE_DATA.md). */
class NuclideFactsTest {
    private val z = mapOf(
        "H" to 1, "Li" to 3, "Be" to 4, "K" to 19, "Ca" to 20, "Ar" to 18, "Co" to 27, "Ni" to 28, "I" to 53, "Xe" to 54, "Cs" to 55,
        "Ba" to 56, "Tl" to 81, "Pb" to 82, "Bi" to 83, "Po" to 84, "Rn" to 86, "Ra" to 88, "Ac" to 89, "Th" to 90, "Pa" to 91,
        "U" to 92, "Np" to 93, "Am" to 95,
    )

    private fun zOf(id: String) = z.getValue(id.substringBefore('-'))
    private fun aOf(id: String) = id.substringAfter('-').takeWhile { it.isDigit() }.toInt()

    /** Nuclide reached from [from] by [mode] as (Z, A). */
    private fun daughter(from: String, mode: DecayMode): Pair<Int, Int> = when (mode) {
        DecayMode.ALPHA -> zOf(from) - 2 to aOf(from) - 4
        DecayMode.BETA_MINUS -> zOf(from) + 1 to aOf(from)
        DecayMode.ELECTRON_CAPTURE -> zOf(from) - 1 to aOf(from)
        DecayMode.ISOMERIC_TRANSITION -> zOf(from) to aOf(from)
    }

    @Test fun everyChainIsConnectedFromParentToStableEnd() {
        for (chain in NuclideCatalog.chains.values) {
            val ids = chain.steps.map { it.nuclide }
            assertThat(ids).containsNoDuplicates()
            for ((cur, next) in chain.steps.zipWithNext()) {
                val reachable = cur.modes.map { daughter(cur.nuclide, it) }
                assertThat(reachable).contains(zOf(next.nuclide) to aOf(next.nuclide))
            }
            if (!chain.truncated) {
                val last = chain.steps.last()
                val reachable = last.modes.map { daughter(last.nuclide, it) }
                // Every stable end must be reachable from the last member (K-40 has two: Ca-40 by beta, Ar-40 by capture).
                for (end in chain.stableEnd) assertThat(reachable).contains(zOf(end) to aOf(end))
            }
            assertThat(chain.stableEnd).isNotEmpty()
        }
    }

    @Test fun everyChainIdHasAChain() {
        assertThat(NuclideCatalog.chains.keys).containsExactlyElementsIn(ChainId.entries)
    }

    @Test fun halfLivesAndBranchesAreSane() {
        for (step in NuclideCatalog.chains.values.flatMap { it.steps }) {
            assertThat(step.halfLifeS).isGreaterThan(0.0)
            assertThat(step.halfLifeS.isFinite()).isTrue()
            assertThat(step.modes).isNotEmpty()
            step.branchPercent?.let { assertThat(it > 0.0 && it < 100.0).isTrue() }
        }
    }

    @Test fun everyFactsEntryIsPartOfItsChainWithSourcesAndLines() {
        for (f in NuclideCatalog.all) {
            val step = NuclideCatalog.step(f)
            assertThat(step.nuclide).isEqualTo(f.id)
            assertThat(f.sources).isNotEmpty()
            assertThat(f.massNumber).isGreaterThan(0)
            assertThat(f.symbol).isNotEmpty()
            val lines = NuclideCatalog.gammaLines(f)
            assertThat(lines).isNotEmpty()
            assertThat(lines.size).isAtMost(4)
            assertThat(lines.map { it.intensity }).isInOrder(Comparator.reverseOrder<Double>())
            for (l in lines) {
                assertThat(l.energyKeV).isGreaterThan(10.0)
                assertThat(l.energyKeV).isLessThan(3000.0)
                assertThat(l.intensity).isGreaterThan(0.0)
                assertThat(l.intensity).isAtMost(1.0)
            }
        }
        assertThat(NuclideCatalog.all.map { it.id }).containsNoDuplicates()
    }

    @Test fun everyNuclideTheIdentifierCanNameHasAnEntry() {
        for (id in NuclideCatalog.identifiedNuclides()) assertThat(NuclideCatalog.facts(id)).isNotNull()
        // And so does every line of the plot markers (IsotopeLibrary) and of the analysis (AnalysisLibrary).
        for (l in IsotopeLibrary.lines) assertThat(NuclideCatalog.facts(l.nuclide)).isNotNull()
        for (l in AnalysisLibrary.lines) assertThat(NuclideCatalog.facts(l.nuclide)).isNotNull()
    }

    @Test fun fieldSpectrumNuclidesAreCovered() {
        val required = listOf(
            "Pb-212", "Bi-212", "Tl-208", "Ac-228", "Pb-214", "Bi-214", "Ra-226", "Th-234", "Pa-234m", "U-235", "K-40", "Cs-137",
            "Cs-134", "Co-60", "Am-241", "I-131", "Be-7",
        )
        for (id in required) assertThat(NuclideCatalog.facts(id)).isNotNull()
    }

    @Test fun spotValuesMatchPublishedData() {
        fun top(id: String) = NuclideCatalog.gammaLines(NuclideCatalog.facts(id)!!).first()
        assertThat(top("Pb-214").energyKeV).isWithin(0.1).of(351.9)
        assertThat(top("Pb-214").intensity).isWithin(0.01).of(0.356)
        assertThat(top("Bi-214").energyKeV).isWithin(0.1).of(609.3)
        // Library lines are per decay of the chain parent; the sheet shows per decay of the nuclide (Tl-208 feeds at 35.9 %).
        assertThat(top("Tl-208").energyKeV).isWithin(0.1).of(2614.5)
        assertThat(top("Tl-208").intensity).isWithin(0.01).of(0.997)
        assertThat(top("Cs-137").intensity).isWithin(0.005).of(0.851)
        assertThat(top("Cs-134").energyKeV).isWithin(0.1).of(604.72)
        assertThat(top("U-235").energyKeV).isWithin(0.1).of(185.7)
        assertThat(top("U-235").intensity).isWithin(0.005).of(0.572)
        assertThat(top("Be-7").energyKeV).isWithin(0.1).of(477.62)
        assertThat(NuclideCatalog.gammaLines(NuclideCatalog.facts("Co-60")!!).map { it.energyKeV.toInt() }).containsExactly(1332, 1173)
        val yr = 31_557_600.0
        assertThat(NuclideCatalog.step(NuclideCatalog.facts("Cs-137")!!).halfLifeS / yr).isWithin(0.05).of(30.04)
        assertThat(NuclideCatalog.step(NuclideCatalog.facts("K-40")!!).halfLifeS / yr / 1e9).isWithin(0.01).of(1.248)
    }
}
