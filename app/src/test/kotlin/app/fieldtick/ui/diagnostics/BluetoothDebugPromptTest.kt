package app.fieldtick.ui.diagnostics

import app.fieldtick.engine.LinkInfo
import app.fieldtick.model.TransportKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BluetoothDebugPromptTest {
    private val ble = LinkInfo(transport = TransportKind.BLE)

    @Test fun theExportOffersTheGuideOnlyForABluetoothLeLinkThatDropped() {
        assertThat(BluetoothDebugPrompt.offerBeforeExport(ble)).isFalse()
        assertThat(BluetoothDebugPrompt.offerBeforeExport(ble.copy(reconnects = 1))).isTrue()
        assertThat(BluetoothDebugPrompt.offerBeforeExport(ble.copy(unneededPairing = true))).isTrue()
        assertThat(BluetoothDebugPrompt.offerBeforeExport(LinkInfo(transport = TransportKind.USB, reconnects = 5))).isFalse()
    }

    @Test fun theLiveHintNeedsRepeatedDropsAndGivesWayToThePairingCard() {
        val dropping = ble.copy(reconnects = BluetoothDebugPrompt.LIVE_RECONNECTS)
        assertThat(BluetoothDebugPrompt.hintOnLive(running = true, link = dropping, dismissed = false)).isTrue()
        assertThat(BluetoothDebugPrompt.hintOnLive(running = true, link = dropping.copy(reconnects = 2), dismissed = false)).isFalse()
        assertThat(BluetoothDebugPrompt.hintOnLive(running = false, link = dropping, dismissed = false)).isFalse()
        assertThat(BluetoothDebugPrompt.hintOnLive(running = true, link = dropping, dismissed = true)).isFalse()
        assertThat(BluetoothDebugPrompt.hintOnLive(running = true, link = dropping.copy(unneededPairing = true), dismissed = false)).isFalse()
    }

    @Test fun theAppLogReadsOnlyThisProcessAndTheBluetoothTags() {
        val cmd = BluetoothAppLog.command(pid = 1234)
        assertThat(cmd).containsAtLeast("logcat", "-d", "--pid=1234", "BluetoothGatt:V", "*:S").inOrder()
    }
}
