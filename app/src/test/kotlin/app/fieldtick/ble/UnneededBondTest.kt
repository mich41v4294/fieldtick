package app.fieldtick.ble

import android.bluetooth.BluetoothDevice
import app.fieldtick.detector.Bonding
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class UnneededBondTest {
    @Test fun aBondIsOnlyAProblemForDetectorsThatUseNoPairing() {
        assertThat(GattTransport.isUnneededBond(Bonding.NONE, BluetoothDevice.BOND_BONDED)).isTrue()
        assertThat(GattTransport.isUnneededBond(Bonding.NONE, BluetoothDevice.BOND_NONE)).isFalse()
        assertThat(GattTransport.isUnneededBond(Bonding.NONE, BluetoothDevice.BOND_BONDING)).isFalse()
        Bonding.entries.filter { it != Bonding.NONE }.forEach { b ->
            assertThat(GattTransport.isUnneededBond(b, BluetoothDevice.BOND_BONDED)).isFalse()
        }
    }

    @Test fun status147IsExplainedInTheLog() {
        assertThat(GattTransport.gattStatusText(147)).contains("30 s")
    }
}
