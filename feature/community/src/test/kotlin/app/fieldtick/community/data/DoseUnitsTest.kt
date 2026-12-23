package app.fieldtick.community.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DoseUnitsTest {
    @Test
    fun `micro sievert spellings are canonicalised`() {
        for (u in listOf("µSv/h", "μSv/h", "uSv/h", "USV/H", " µSv/h ", "µSv / h", "microSv/h", "µSv", "uSv", "µSv/hod", "µSv/hr")) {
            assertThat(DoseUnits.canonical(u)).isEqualTo("µSv/h")
            assertThat(DoseUnits.factor(u)).isEqualTo(1.0)
        }
    }

    @Test
    fun `greek mu and micro sign are the same unit`() {
        assertThat(DoseUnits.reading(0.5, "\u03bcSv/h")).isEqualTo(DoseUnits.reading(0.5, "\u00b5Sv/h"))
    }

    @Test
    fun `blank unit defaults to micro sievert per hour`() {
        assertThat(DoseUnits.canonical(null)).isEqualTo("µSv/h")
        assertThat(DoseUnits.canonical("  ")).isEqualTo("µSv/h")
        assertThat(DoseUnits.factor(null)).isEqualTo(1.0)
        assertThat(DoseUnits.reading(0.2, "")).isEqualTo(Reading(0.2, "µSv/h", 0.2))
    }

    @Test
    fun `SI prefixes and legacy units convert`() {
        fun micro(v: Double, u: String) = DoseUnits.reading(v, u).microSvH!!
        assertThat(micro(850.0, "nSv/h")).isWithin(1e-12).of(0.85)
        assertThat(micro(1.0, "mSv/h")).isWithin(1e-9).of(1000.0)
        assertThat(micro(1e-6, "Sv/h")).isWithin(1e-12).of(1.0)
        assertThat(micro(0.2, "µGy/h")).isWithin(1e-12).of(0.2)
        assertThat(micro(100.0, "nGy/h")).isWithin(1e-12).of(0.1)
        assertThat(micro(15.0, "µR/h")).isWithin(1e-12).of(0.15)
        assertThat(micro(0.015, "mR/h")).isWithin(1e-12).of(0.15)
        assertThat(micro(15.0, "µrem/h")).isWithin(1e-12).of(0.15)
        assertThat(micro(1.0, "mrem/h")).isWithin(1e-12).of(10.0)
    }

    @Test
    fun `count rates are not converted`() {
        for (u in listOf("cps", "CPS", "c/s", "cpm", "CPM")) {
            val r = DoseUnits.reading(42.0, u)
            assertThat(r.microSvH).isNull()
            assertThat(r.value).isEqualTo(42.0)
        }
        assertThat(DoseUnits.canonical("CPS")).isEqualTo("cps")
        assertThat(DoseUnits.canonical("c/min")).isEqualTo("cpm")
    }

    @Test
    fun `unknown units are kept verbatim and not converted`() {
        val r = DoseUnits.reading(3.0, " Bq/kg ")
        assertThat(r.unit).isEqualTo("Bq/kg")
        assertThat(r.microSvH).isNull()
    }

    @Test
    fun `overflow to infinity yields null equivalent`() {
        assertThat(DoseUnits.reading(Double.MAX_VALUE, "Sv/h").microSvH).isNull()
    }
}
