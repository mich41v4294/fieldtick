package app.fieldtick.signal.spectrum

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class KuthEstimatorTest {
    // Hand-worked example. S_K = 2, S_U = 1, S_Th = 0.5 cps per unit; α = 0.4, β = 0.2, γ = 0.5, a = 0:
    //   M = [[2, γ·S_U = 0.5, β·S_Th = 0.1],
    //        [0, 1,           α·S_Th = 0.2],
    //        [0, 0,           0.5        ]]
    // For c = (1.5 %K, 3 ppm eU, 8 ppm eTh): n = M·c = (3 + 1.5 + 0.8, 3 + 1.6, 4) = (5.3, 4.6, 4.0).
    private val m = KuthSensitivity.fromStripping(2.0, 1.0, 0.5, alpha = 0.4, beta = 0.2, gamma = 0.5)

    @Test fun strippingRatiosAreRecovered() {
        assertThat(m.alpha).isWithin(1e-12).of(0.4)
        assertThat(m.beta).isWithin(1e-12).of(0.2)
        assertThat(m.gamma).isWithin(1e-12).of(0.5)
    }

    @Test fun solveMatchesHandComputation() {
        // var(n) = (0.04, 0.01, 0.01).
        val r = m.solve(KuthWindows.Rates(doubleArrayOf(5.3, 4.6, 4.0), doubleArrayOf(0.04, 0.01, 0.01)))!!
        assertThat(r.kPercent).isWithin(1e-9).of(1.5)
        assertThat(r.uPpm).isWithin(1e-9).of(3.0)
        assertThat(r.thPpm).isWithin(1e-9).of(8.0)
        // c_Th = 2·n_Th → σ² = 4·0.01 = 0.04.            c_U = n_U − 0.4·n_Th → σ² = 0.01 + 0.16·0.01 = 0.0116.
        // c_K = (n_K − 0.5·n_U)/2 → σ² = (0.04 + 0.25·0.01)/4 = 0.010625.  cov(U,Th) = −0.4·2·0.01 = −0.008.
        assertThat(r.thSigma * r.thSigma).isWithin(1e-12).of(0.04)
        assertThat(r.uSigma * r.uSigma).isWithin(1e-12).of(0.0116)
        assertThat(r.kSigma * r.kSigma).isWithin(1e-12).of(0.010625)
        assertThat(r.covariance[1][2]).isWithin(1e-12).of(-0.008)
        // σ²(U/Th) = (U/Th)²·(0.0116/9 + 0.04/64 − 2·(−0.008)/24)
        val ratio = 3.0 / 8.0
        val rel = 0.0116 / 9 + 0.04 / 64 + 2 * 0.008 / 24
        assertThat(r.uToTh!!).isWithin(1e-12).of(ratio)
        assertThat(r.uToThSigma!!).isWithin(1e-9).of(ratio * Math.sqrt(rel))
    }

    @Test fun referencePadsRecoverTheMatrix() {
        // Pads: K 4 %K → (8, 0, 0); U 10 ppm → (5, 10, 0); Th 20 ppm → (2, 4, 10).
        val v = doubleArrayOf(0.01, 0.01, 0.01)
        val refs = listOf(
            KuthReference(doubleArrayOf(8.0, 0.0, 0.0), v, 4.0, 0.0, 0.0),
            KuthReference(doubleArrayOf(5.0, 10.0, 0.0), v, 0.0, 10.0, 0.0),
            KuthReference(doubleArrayOf(2.0, 4.0, 10.0), v, 0.0, 0.0, 20.0),
        )
        val fit = KuthSensitivity.fromReferences(refs)!!
        for (i in 0 until 3) for (j in 0 until 3) assertThat(fit.m[i][j]).isWithin(1e-9).of(m.m[i][j])
        assertThat(fit.kind).isEqualTo(KuthCalibrationKind.USER_REFERENCE)
        assertThat(fit.references).isEqualTo(3)
    }

    @Test fun referencesNeedThreeIndependentSamples() {
        val v = doubleArrayOf(0.01, 0.01, 0.01)
        val k = KuthReference(doubleArrayOf(8.0, 0.0, 0.0), v, 4.0, 0.0, 0.0)
        assertThat(KuthSensitivity.fromReferences(listOf(k, k))).isNull()
        assertThat(KuthSensitivity.fromReferences(listOf(k, k, k))).isNull() // collinear
    }

    @Test fun referenceEncodingRoundTrips() {
        val r = KuthReference(doubleArrayOf(1.5, 0.25, 0.125), doubleArrayOf(0.01, 0.02, 0.03), 2.0, 3.5, 7.0, "Th pad | A")
        val back = KuthReference.decodeAll(KuthReference.encodeAll(listOf(r, r)))
        assertThat(back).hasSize(2)
        assertThat(back[0].rates.toList()).isEqualTo(r.rates.toList())
        assertThat(back[0].thPpm).isEqualTo(7.0)
        assertThat(KuthReference.decode("garbage")).isNull()
    }

    @Test fun windowRatesAreBackgroundSubtractedAndLiveTimeScaled() {
        val cal = RealisticSpectra.calibration
        fun spec(live: Double, perChannel: Double): SpectrumData {
            val counts = DoubleArray(RealisticSpectra.CHANNELS)
            for (w in listOf(KuthWindows.K, KuthWindows.U, KuthWindows.TH)) {
                for (c in SpectrumData(counts, counts, live, cal).channelRange(w.start, w.endInclusive)!!) counts[c] = perChannel
            }
            return SpectrumData(counts, counts.copyOf(), live, cal)
        }
        val s = spec(100.0, 10.0)
        val b = spec(400.0, 10.0)
        val rates = KuthWindows.rates(s, b)!!
        val nK = SpectrumData(DoubleArray(RealisticSpectra.CHANNELS), DoubleArray(RealisticSpectra.CHANNELS), 1.0, cal)
            .channelRange(KuthWindows.K.start, KuthWindows.K.endInclusive)!!.count()
        // Same counts per channel, 4× the background time: sample 10·n/100, background 10·n/400 → net 0.075·n.
        assertThat(rates.cps[0]).isWithin(1e-9).of(0.075 * nK)
        // var = 10n/100² + 10n/400².
        assertThat(rates.variance[0]).isWithin(1e-12).of(10.0 * nK / 10000 + 10.0 * nK / 160000)
        assertThat(KuthWindows.rates(s, null)).isNull()
    }

    @Test fun roughDefaultIsLabelledAndOnlyForKnownModels() {
        assertThat(KuthDefaults.forModel("RC-110")!!.kind).isEqualTo(KuthCalibrationKind.ROUGH_DEFAULT)
        assertThat(KuthDefaults.forModel("Some other detector")).isNull()
        assertThat(KuthDefaults.roughGround().solve(KuthWindows.Rates(doubleArrayOf(0.1, 0.02, 0.01), doubleArrayOf(1e-4, 1e-4, 1e-4)))).isNotNull()
    }
}
