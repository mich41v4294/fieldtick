package app.fieldtick.safecast.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SafecastUnitsTest {
    @Test fun `bGeigie 334`() = assertThat(SafecastUnits.reading(334.0, "cpm", null)!!.microSvH!!).isWithin(1e-12).of(1.0)

    @Test fun `per device factors`() {
        assertThat(SafecastUnits.reading(350.0, "cpm", 5)!!.microSvH!!).isWithin(1e-12).of(1.0)
        assertThat(SafecastUnits.reading(100.0, "cpm", 11)!!.microSvH!!).isWithin(1e-12).of(1.0)
        assertThat(SafecastUnits.reading(132.0, "cpm", 19)!!.microSvH!!).isWithin(1e-12).of(1.0)
        assertThat(SafecastUnits.reading(350.0, "CPM", 69)!!.microSvH!!).isWithin(1e-12).of(1.0)
    }

    @Test fun `provisional and unknown devices stay raw`() {
        assertThat(SafecastUnits.reading(100.0, "cpm", 21)!!.microSvH).isNull()
        assertThat(SafecastUnits.reading(100.0, "cpm", 12345)!!.microSvH).isNull()
        assertThat(SafecastUnits.reading(3.0, "cps", null)!!.microSvH).isNull()
    }

    @Test fun `sievert units pass through, others are not readings`() {
        assertThat(SafecastUnits.reading(0.2, "usv", 5)!!.microSvH).isEqualTo(0.2)
        assertThat(SafecastUnits.reading(0.2, "microsievert", null)!!.microSvH).isEqualTo(0.2)
        assertThat(SafecastUnits.reading(21.0, "celsius", null)).isNull()
        assertThat(SafecastUnits.reading(1.0, "status", null)).isNull()
        assertThat(SafecastUnits.reading(1.0, null, null)).isNull()
    }
}
