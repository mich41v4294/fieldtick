package app.fieldtick.ui.diagnostics

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MaskedMacRedactionTest {
    private val r = DebugRedactor("per-install-salt")

    @Test fun androidsMaskedBluetoothAddressesLoseTheirVisibleBytes() {
        val line = "BluetoothGatt: onConnectionState() - status=147 connected=false device=XX:XX:XX:XX:9A:3C"
        val out = r.text(line)
        assertThat(out).doesNotContain("9A:3C")
        assertThat(out).contains("status=147")
    }
}
