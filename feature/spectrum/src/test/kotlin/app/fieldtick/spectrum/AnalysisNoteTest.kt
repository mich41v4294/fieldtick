package app.fieldtick.spectrum

import app.fieldtick.signal.spectrum.Chain
import app.fieldtick.signal.spectrum.KuthDefaults
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AnalysisNoteTest {
    private val bg = SpectrumSeries("bg", 1, SyntheticSpectra.background(), "bg")
    private val th = SpectrumSeries("s", 1, SyntheticSpectra.monazite(), "s")

    @Test fun analysisCarriesIdentificationAndKuth() {
        val r = SpectrumAnalysis.analyze(th, bg, subtractForPeaks = false, kuthSensitivity = KuthDefaults.roughGround())
        assertThat(r.identification!!.mainChain()!!.chain).isEqualTo(Chain.TH232)
        assertThat(r.kuth).isNotNull()
        assertThat(r.kuthAvailable).isTrue()
    }

    @Test fun noKuthWithoutBackground() {
        val r = SpectrumAnalysis.analyze(th, null, subtractForPeaks = false, kuthSensitivity = KuthDefaults.roughGround())
        assertThat(r.kuth).isNull()
    }

    @Test fun noteIsLabelledIndicativeAndRough() {
        val r = SpectrumAnalysis.analyze(th, bg, subtractForPeaks = false, kuthSensitivity = KuthDefaults.roughGround())
        val note = AnalysisNote.text(r)!!
        assertThat(note).contains("indicative")
        assertThat(note).contains("Th-232 chain")
        assertThat(note).contains("ROUGH")
        assertThat(AnalysisNote.text(null)).isNull()
    }
}
