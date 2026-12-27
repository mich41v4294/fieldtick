package app.fieldtick.model.coverage

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DriveCoverageParamsTest {
    @Test fun theCorridorIsFullUpTo80KmhAndShrinksUntilNothingAt130() {
        val p = CoverageParams.DRIVE
        assertThat(p.footprintRadiusM).isEqualTo(10.0)
        assertThat(p.speedFactor(80 / 3.6)).isEqualTo(1.0)
        assertThat(p.speedFactor(105 / 3.6)).isWithin(0.1).of(0.7)
        assertThat(p.speedFactor(129 / 3.6)).isWithin(0.05).of(0.4)
        assertThat(p.speedFactor(130 / 3.6)).isEqualTo(0.0)
    }

    @Test fun theWalkingDefaultsAreUnchanged() {
        val w = CoverageParams()
        assertThat(w.footprintRadiusM).isEqualTo(3.0)
        assertThat(w.speedFactor(14.0)).isEqualTo(0.0) // a car covers nothing in a walking session
    }
}
