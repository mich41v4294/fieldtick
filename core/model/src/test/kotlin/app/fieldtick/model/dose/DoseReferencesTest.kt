package app.fieldtick.model.dose

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DoseReferencesTest {
    private fun ids(microSv: Double) = DoseReferences.compare(microSv).map { it.ref }

    @Test fun noComparisonForZeroNegativeAndNonFinite() {
        for (v in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertThat(DoseReferences.compare(v)).isEmpty()
            assertThat(DoseReferences.ratio(v, DoseRefId.BANANA)).isNull()
        }
        assertThat(DoseReferences.compare(5.0, max = 0)).isEmpty()
    }

    @Test fun tinyDoseIsLessThanABanana() {
        val c = DoseReferences.compare(0.001).single()
        assertThat(c.ref).isEqualTo(DoseRefId.BANANA)
        assertThat(c.lessThanOne).isTrue()
        assertThat(c.ratio).isWithin(1e-9).of(0.01)
    }

    @Test fun halfABananaStillLessThanOne() {
        assertThat(DoseReferences.compare(0.099).single().lessThanOne).isTrue()
        assertThat(DoseReferences.compare(0.1).single().lessThanOne).isFalse()
    }

    @Test fun fewBananas() {
        assertThat(ids(0.5)).contains(DoseRefId.BANANA)
    }

    @Test fun smallDoseUsesFlightHoursDentalAndBackground() {
        val c = DoseReferences.compare(12.0)
        assertThat(c.map { it.ref }).containsExactly(DoseRefId.FLIGHT_HOUR, DoseRefId.DENTAL_XRAY, DoseRefId.NATURAL_DAY).inOrder()
        assertThat(c.first { it.ref == DoseRefId.FLIGHT_HOUR }.ratio).isWithin(1e-9).of(3.0)
    }

    @Test fun mediumDoseUsesXrayAndBackground() {
        val r = ids(300.0)
        assertThat(r).contains(DoseRefId.CHEST_XRAY)
        assertThat(r).contains(DoseRefId.NATURAL_DAY)
        assertThat(r.size).isAtMost(3)
    }

    @Test fun largeDoseUsesCtAndYearOfBackground() {
        val r = ids(15_000.0)
        assertThat(r).contains(DoseRefId.CHEST_CT)
        assertThat(r).contains(DoseRefId.NATURAL_YEAR)
        assertThat(ids(40_000.0)).contains(DoseRefId.OCCUPATIONAL_LIMIT)
    }

    @Test fun hugeDoseFallsBackToTheAnnualLimit() {
        val c = DoseReferences.compare(5e9).single()
        assertThat(c.ref).isEqualTo(DoseRefId.OCCUPATIONAL_LIMIT)
        assertThat(c.ratio).isWithin(1.0).of(250_000.0)
    }

    @Test fun oneFamilyContributesOnlyOnce() {
        for (d in listOf(0.5, 7.0, 90.0, 400.0, 3_000.0, 9_000.0, 40_000.0)) {
            val fam = DoseReferences.compare(d).map { it.ref.family }
            assertThat(fam).containsNoDuplicates()
        }
    }

    @Test fun resultIsSortedAndRatiosAreConsistent() {
        for (d in listOf(0.3, 2.0, 60.0, 800.0, 5_000.0, 30_000.0)) {
            val c = DoseReferences.compare(d)
            assertThat(c).isNotEmpty()
            assertThat(c.map { it.ref.microSv }).isInOrder()
            for (x in c) assertThat(x.ratio).isWithin(1e-9).of(d / x.ref.microSv)
        }
    }

    @Test fun tableIsSortedAndPlausible() {
        assertThat(DoseReferences.all.map { it.microSv }).isInOrder()
        assertThat(DoseReferences.all).hasSize(DoseRefId.entries.size)
        assertThat(DoseRefId.NATURAL_DAY.microSv).isWithin(0.01).of(6.58)
        assertThat(DoseRefId.CHEST_XRAY.microSv).isEqualTo(100.0)
    }

    @Test fun logFractionIsMonotonicAndClamped() {
        assertThat(DoseReferences.logFraction(Double.NaN)).isEqualTo(0f)
        assertThat(DoseReferences.logFraction(0.0)).isEqualTo(0f)
        assertThat(DoseReferences.logFraction(0.01)).isEqualTo(0f)
        assertThat(DoseReferences.logFraction(0.1)).isEqualTo(0f)
        assertThat(DoseReferences.logFraction(20_000.0)).isEqualTo(1f)
        assertThat(DoseReferences.logFraction(1e9)).isEqualTo(1f)
        assertThat(DoseReferences.logFraction(10.0)).isLessThan(DoseReferences.logFraction(100.0))
    }
}
