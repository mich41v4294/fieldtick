package app.fieldtick.ble

import android.bluetooth.BluetoothDevice
import app.fieldtick.detector.Bonding
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class UnneededBondTest {
    @Test fun aBondIsOnlyAProblemForDetectorsThatUseNoPairing() {
        assertThat(GattTransport.isUnneededBond(Bonding.NONE, BluetoothDevice.BOND_BONDED)).isTrue()
        assertThat(GattTransport.isUnneededBond(Bonding.NONE, BluetoothDevice.BOND_NONE)).isFalse()
        // A stale key makes the stack flip BONDED <-> BONDING on every connection: BONDING right after a reconnect is
        // the same problem (owner log: a detector reconnecting every 30 s with "key missing" each time).
        assertThat(GattTransport.isUnneededBond(Bonding.NONE, BluetoothDevice.BOND_BONDING)).isTrue()
        Bonding.entries.filter { it != Bonding.NONE }.forEach { b ->
            assertThat(GattTransport.isUnneededBond(b, BluetoothDevice.BOND_BONDED)).isFalse()
        }
    }

    @Test fun status147IsExplainedInTheLog() {
        assertThat(GattTransport.gattStatusText(147)).contains("30 s")
    }
}
