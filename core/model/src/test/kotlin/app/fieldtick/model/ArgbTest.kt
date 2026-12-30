package app.fieldtick.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ArgbTest {
    @Test fun `drops alpha and pads with zeros`() {
        assertThat(Argb.hex(0xFF0A0B0C.toInt())).isEqualTo("#0A0B0C")
        assertThat(Argb.hex(0x80000000.toInt())).isEqualTo("#000000")
        assertThat(Argb.hex(0xFF2E7D5B.toInt())).isEqualTo("#2E7D5B")
        assertThat(Argb.hex(-1)).isEqualTo("#FFFFFF")
    }
}
