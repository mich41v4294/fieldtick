package app.fieldtick.lang

import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import kotlin.math.exp
import org.junit.Test

class ErfTest {
    /** The two implementations this object replaced, kept here as the reference of the characterisation. */
    private fun oldNumericalRecipesErfc(x: Double): Double {
        val z = abs(x)
        val t = 1.0 / (1.0 + 0.5 * z)
        val ans = t * exp(
            -z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418 +
                t * (-0.18628806 + t * (0.27886807 + t * (-1.13520398 + t * (1.48851587 +
                t * (-0.82215223 + t * 0.17087277)))))))),
        )
        return if (x >= 0) ans else 2.0 - ans
    }

    private fun oldAbramowitzStegunErf(x: Double): Double {
        val t = 1 / (1 + 0.3275911 * abs(x))
        val y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-x * x)
        return if (x >= 0) y else -y
    }

    private val grid = (-60..60).map { it / 10.0 }

    @Test fun erfcIsIdenticalToTheFormerStatisticsImplementation() {
        for (x in grid) assertThat(Erf.erfc(x)).isWithin(1e-12).of(oldNumericalRecipesErfc(x))
    }

    @Test fun erfStaysWithinTheStatedBoundOfTheFormerPeakFinderApproximation() {
        for (x in grid) assertThat(Erf.erf(x)).isWithin(3e-7).of(oldAbramowitzStegunErf(x))
    }

    @Test fun knownValues() {
        assertThat(Erf.erfc(0.0)).isWithin(1e-7).of(1.0)
        assertThat(Erf.erfc(1.0)).isWithin(1e-7).of(0.157299207)
        assertThat(Erf.erfc(-1.0)).isWithin(1e-7).of(1.842700793)
        assertThat(Erf.erfc(3.0)).isWithin(1e-9).of(2.209049700e-5)
        assertThat(Erf.erf(0.5)).isWithin(1e-7).of(0.5204998778)
        assertThat(Erf.erf(-0.5)).isWithin(1e-12).of(-Erf.erf(0.5))
    }
}
