package app.fieldtick.signal.spectrum

import app.fieldtick.signal.spectrum.RealisticSpectra.Mix
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class IsotopeAnalyzerTest {
    private val bg = RealisticSpectra.background()

    private fun analyze(sample: Mix, cps: Double, liveS: Double, seed: Int) =
        IsotopeAnalyzer.analyze(RealisticSpectra.withBackground(sample, cps, liveS, seed), bg)

    private val co60 = Mix(extra = listOf(1173.2 to 1.0, 1332.5 to 1.0), scatter = 0.2)
    private val i131 = Mix(extra = listOf(364.5 to 0.815, 637.0 to 0.0716, 284.3 to 0.0612, 722.9 to 0.0177), scatter = 0.3)

    @Test fun thoriumChainIsHighAndMain() {
        val r = IsotopeAnalyzer.analyze(RealisticSpectra.monazite(), bg)
        val th = r.evidence(Chain.TH232)
        assertThat(th).isNotNull()
        assertThat(th!!.confidence).isEqualTo(HintConfidence.HIGH)
        assertThat(r.mainChain()!!.chain).isEqualTo(Chain.TH232)
        assertThat(r.evidence(Chain.CO60)).isNull()
        assertThat(r.evidence(Chain.I131)).isNull()
        assertThat(r.summary()).startsWith("Likely: Th-232 chain (high)")
    }

    @Test fun uraniumChainIsHighAndNoFalseManMade() {
        val r = IsotopeAnalyzer.analyze(RealisticSpectra.uraninite(), bg)
        assertThat(r.mainChain()!!.chain).isEqualTo(Chain.U238)
        assertThat(r.evidence(Chain.U238)!!.confidence).isEqualTo(HintConfidence.HIGH)
        for (c in listOf(Chain.CO60, Chain.I131, Chain.CS137, Chain.AM241)) assertThat(r.evidence(c)).isNull()
    }

    @Test fun potassiumIsSingleLineAndNeverHigh() {
        val r = IsotopeAnalyzer.analyze(RealisticSpectra.kFeldspar(), bg)
        val k = r.evidence(Chain.K40)
        assertThat(k).isNotNull()
        assertThat(k!!.confidence).isNotEqualTo(HintConfidence.HIGH)
        assertThat(r.mainChain()!!.chain).isEqualTo(Chain.K40)
    }

    @Test fun caesiumSource() {
        val r = IsotopeAnalyzer.analyze(RealisticSpectra.cs137(), bg)
        assertThat(r.mainChain()!!.chain).isEqualTo(Chain.CS137)
        assertThat(r.evidence(Chain.CS137)!!.confidence).isIn(listOf(HintConfidence.MEDIUM, HintConfidence.LOW))
        assertThat(r.evidence(Chain.U238)).isNull()
        assertThat(r.peaks.any { kotlin.math.abs(it.energyKeV - 661.7) < 15 }).isTrue()
    }

    @Test fun cobaltSource() {
        val r = analyze(co60, 200.0, 300.0, 11)
        val c = r.evidence(Chain.CO60)
        assertThat(c).isNotNull()
        assertThat(c!!.confidence).isEqualTo(HintConfidence.HIGH)
        assertThat(c.lines.map { it.energyKeV }).containsExactly(1173.2, 1332.5)
        assertThat(c.lines.all { it.detected }).isTrue()
        assertThat(r.mainChain()!!.chain).isEqualTo(Chain.CO60)
    }

    @Test fun iodineSource() {
        val r = analyze(i131, 300.0, 300.0, 12)
        assertThat(r.mainChain()!!.chain).isEqualTo(Chain.I131)
        assertThat(r.evidence(Chain.U238)).isNull()
    }

    @Test fun mixtureListsBothAndOrdersByAbundance() {
        val thRich = analyze(Mix(th = 1.0, u = 0.15, scatter = 0.3), 500.0, 600.0, 13)
        val th = thRich.evidence(Chain.TH232)!!
        val u = thRich.evidence(Chain.U238)
        assertThat(thRich.mainChain()!!.chain).isEqualTo(Chain.TH232)
        if (u != null) {
            assertThat(th.confidence.ordinal).isAtLeast(u.confidence.ordinal)
            assertThat(th.share).isGreaterThan(u.share)
        }
        val both = analyze(Mix(th = 1.0, u = 1.0, scatter = 0.3), 800.0, 600.0, 14)
        assertThat(both.chains.map { it.chain }).containsAtLeast(Chain.TH232, Chain.U238)
        assertThat(both.summary()).contains("Th-232 chain")
        assertThat(both.summary()).contains("U-238 chain")
    }

    @Test fun backgroundOnlyGivesNothingStrongAndNoMainChainForFewCounts() {
        val short = IsotopeAnalyzer.analyze(RealisticSpectra.lowCount(), bg)
        assertThat(short.chains.none { it.confidence == HintConfidence.HIGH }).isTrue()
        val self = IsotopeAnalyzer.analyze(RealisticSpectra.background(3600.0, 21), bg)
        assertThat(self.chains.none { it.confidence >= HintConfidence.MEDIUM }).isTrue()
    }

    @Test fun backgroundSubtractionIsReported() {
        assertThat(IsotopeAnalyzer.analyze(RealisticSpectra.uraninite(), bg).backgroundSubtracted).isTrue()
        assertThat(IsotopeAnalyzer.analyze(RealisticSpectra.uraninite(), null).backgroundSubtracted).isFalse()
    }

    @Test fun detectionLimitBehaviour() {
        val strong = IsotopeAnalyzer.analyze(RealisticSpectra.cs137(), bg).evidence(Chain.CS137)!!.lines.single()
        assertThat(strong.detected).isTrue()
        assertThat(strong.net).isGreaterThan(strong.detectionLimit)
        val none = IsotopeAnalyzer.lineEvidence(Chain.CS137, RealisticSpectra.background(), EnergyResolution()).single()
        // Absent line: a limit, never "0".
        assertThat(none.detectionLimit).isGreaterThan(0.0)
        assertThat(none.net).isLessThan(none.detectionLimit)
        assertThat(none.detectionLimit).isGreaterThan(none.criticalLevel)
    }

    @Test fun currieHandValues() {
        assertThat(Currie.criticalLevel(10.0)).isWithin(1e-9).of(16.45)
        assertThat(Currie.detectionLimit(10.0)).isWithin(1e-9).of(1.645 * 1.645 + 32.9)
        // Equal times, background B = 100 counts: σ0 = √(2B) → 2.71 + 4.65·√B ≈ 49.2.
        val b = 100.0
        assertThat(Currie.detectionLimit(kotlin.math.sqrt(2 * b))).isWithin(0.1).of(2.71 + 4.65 * 10)
    }

    @Test fun snipBaselineFollowsContinuumNotPeak() {
        val cal = RealisticSpectra.calibration
        val n = RealisticSpectra.CHANNELS
        val cont = DoubleArray(n) { 2000.0 * kotlin.math.exp(-it / 300.0) + 50 }
        val ch = cal.channel(661.7)!!.toInt()
        val withPeak = DoubleArray(n) { cont[it] + 3000.0 * kotlin.math.exp(-0.5 * ((it - ch) / 7.0) * ((it - ch) / 7.0)) }
        val base = Snip.baseline(withPeak, Snip.halfWidths(n, cal, EnergyResolution()))
        assertThat(base[ch]).isLessThan(cont[ch] * 1.6)
        assertThat(base[ch]).isGreaterThan(cont[ch] * 0.5)
        assertThat(base[ch + 60]).isWithin(0.15 * cont[ch + 60]).of(cont[ch + 60])
    }

    @Test fun mainChainFromStoredRecords() {
        assertThat(MainChain.fromStored("THORIUM", "HIGH")).isEqualTo(MainChain(Chain.TH232, HintConfidence.HIGH))
        assertThat(MainChain.fromStored("URANIUM_THORIUM", "MEDIUM")!!.alsoPresent).containsExactly(Chain.TH232)
        assertThat(MainChain.fromStored("NONE", "INSUFFICIENT")).isNull()
        assertThat(MainChain.fromStored("URANIUM", "INSUFFICIENT")).isNull()
        assertThat(MainChain.fromStored(null, null)).isNull()
    }
}
