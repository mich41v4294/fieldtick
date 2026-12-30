package app.fieldtick.ble

import android.app.Application
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.raysid.RaysidDriver
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

/**
 * Regression for a real-phone link stall: reconnecting right after `close()` re-attached to the half-dead link the
 * stack still held ("connected" at once, then service discovery timing out twice and a status-22 drop, ~50 s per
 * stall). The session now disconnects and waits for the stack to report the link down before it connects again
 * ([GattTransport.closeAndAwaitDisconnect]). Virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class GattDisconnectWaitTest {
    private class Rig {
        val logs = mutableListOf<String>()
        val transport: GattTransport
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val device: BluetoothDevice = ctx.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice("02:00:5E:00:00:02")
        init {
            transport = GattTransport(ctx, device, RaysidDriver.PROFILE, log = { logs += it })
        }

        /** An up link: a (shadow) client object in `gatt` and a connect time, as after a successful connect. */
        fun markConnected(): BluetoothGatt {
            val g = Shadow.newInstanceOf(BluetoothGatt::class.java)
            field("gatt").set(transport, g)
            field("connectedAtMs").set(transport, 1L)
            return g
        }

        fun gattIsOpen() = field("gatt").get(transport) != null

        /** What the stack reports when the link is really down. */
        fun stackReportsDown(status: Int = 8) {
            val cb = field("callback").get(transport) as android.bluetooth.BluetoothGattCallback
            cb.onConnectionStateChange(Shadow.newInstanceOf(BluetoothGatt::class.java), status, BluetoothProfile.STATE_DISCONNECTED)
        }

        /** The system's broadcast that the radio (ACL) link to [d] is gone. */
        fun aclDown(d: BluetoothDevice = device) {
            ctx.sendBroadcast(Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, d))
            shadowOf(Looper.getMainLooper()).idle()
        }

        private fun field(name: String) = GattTransport::class.java.getDeclaredField(name).apply { isAccessible = true }
    }

    @Test fun theClientIsReleasedOnlyAfterTheStackReportsTheLinkDown() = runTest {
        val rig = Rig().also { it.markConnected() }
        val closing = async { rig.transport.closeAndAwaitDisconnect(3_000) }
        runCurrent(); advanceTimeBy(1_000); runCurrent()
        // Still waiting: the half-dead link is not abandoned (and so not re-attached to) before the stack lets go.
        assertThat(closing.isCompleted).isFalse()
        assertThat(rig.gattIsOpen()).isTrue()
        assertThat(rig.transport.disconnected.isCompleted).isFalse()

        rig.stackReportsDown()
        runCurrent()
        assertThat(closing.isCompleted).isTrue()
        assertThat(rig.gattIsOpen()).isFalse()
        assertThat(rig.logs.any { "client down" in it }).isTrue()
    }

    @Test fun aStackThatNeverConfirmsIsWaitedForOnlyBrieflyThenClosedAnyway() = runTest {
        val rig = Rig().also { it.markConnected() }
        val closing = async { rig.transport.closeAndAwaitDisconnect(3_000, aclTimeoutMs = 1_000) }
        runCurrent(); advanceTimeBy(2_999); runCurrent()
        assertThat(closing.isCompleted).isFalse()
        advanceTimeBy(2); runCurrent()
        assertThat(rig.gattIsOpen()).isFalse()
        assertThat(rig.logs.any { "no disconnect confirmation" in it }).isTrue()
        // Then the (short) radio-link wait runs out too.
        advanceTimeBy(1_001); runCurrent()
        assertThat(closing.isCompleted).isTrue()
    }

    @Suppress("DEPRECATION")
    private fun Rig.aclReceivers() = shadowOf(ctx as Application).registeredReceivers
        .count { it.intentFilter.hasAction(BluetoothDevice.ACTION_ACL_DISCONNECTED) }

    @Test fun theAclReceiverIsUnregisteredAfterSuccessAndAfterTimeout() = runTest {
        val ok = Rig().also { it.markConnected() }
        val closing = async { ok.transport.closeAndAwaitDisconnect(3_000, aclTimeoutMs = 8_000) }
        runCurrent(); ok.stackReportsDown(status = 0); runCurrent()
        assertThat(ok.aclReceivers()).isEqualTo(1)
        ok.aclDown(); runCurrent()
        assertThat(closing.isCompleted).isTrue()
        assertThat(ok.aclReceivers()).isEqualTo(0)

        val slow = Rig().also { it.markConnected() }
        val closing2 = async { slow.transport.closeAndAwaitDisconnect(3_000, aclTimeoutMs = 1_000) }
        runCurrent(); slow.stackReportsDown(status = 0); runCurrent()
        advanceTimeBy(1_001); runCurrent()
        assertThat(closing2.isCompleted).isTrue()
        assertThat(slow.aclReceivers()).isEqualTo(0)
    }

    /** A stop / restart / switch cancels the session job: the radio-link wait must not hold it up. */
    @Test fun theRadioLinkWaitEndsAtOnceWhenTheSessionIsStopped() = runTest {
        val rig = Rig().also { it.markConnected() }
        val closing = async { rig.transport.closeAndAwaitDisconnect(3_000, aclTimeoutMs = 8_000) }
        runCurrent(); rig.stackReportsDown(status = 0); runCurrent()
        advanceTimeBy(500); runCurrent()
        assertThat(closing.isCompleted).isFalse()
        closing.cancel(); runCurrent()
        assertThat(closing.isCompleted).isTrue() // no 8 s wait
        assertThat(rig.gattIsOpen()).isFalse()
        assertThat(rig.aclReceivers()).isEqualTo(0)
    }

    @Test fun aCancelDuringTheGattWaitStillReleasesTheClient() = runTest {
        val rig = Rig().also { it.markConnected() }
        val closing = async { rig.transport.closeAndAwaitDisconnect(3_000, aclTimeoutMs = 8_000) }
        runCurrent()
        closing.cancel(); runCurrent(); advanceTimeBy(3_001); runCurrent()
        assertThat(closing.isCompleted).isTrue()
        assertThat(rig.gattIsOpen()).isFalse()
        assertThat(rig.aclReceivers()).isEqualTo(0)
    }

    /** The owner's dropouts: the client reports "down" in ~20 ms, the radio link only seconds later. */
    @Test fun afterOurOwnDisconnectTheRadioLinkIsAwaitedBeforeTheNextConnect() = runTest {
        val rig = Rig().also { it.markConnected() }
        val closing = async { rig.transport.closeAndAwaitDisconnect(3_000, aclTimeoutMs = 8_000) }
        runCurrent()
        rig.stackReportsDown(status = 0) // what the stack says to our own disconnect()
        runCurrent(); advanceTimeBy(4_000); runCurrent()
        assertThat(rig.gattIsOpen()).isFalse() // the client is released, but a new connect would re-attach to the old link
        assertThat(closing.isCompleted).isFalse()

        rig.aclDown(); runCurrent()
        assertThat(closing.isCompleted).isTrue()
        assertThat(rig.logs.any { "radio link down" in it }).isTrue()
    }

    /** A session the user stops or switches ends a healthy link: the ~4 s radio wait would only delay the next start. */
    @Test fun aHealthyLinkTheUserEndedDoesNotWaitForTheRadioLink() = runTest {
        val rig = Rig().also { it.markConnected() }
        val closing = async { rig.transport.closeAndAwaitDisconnect(3_000, aclTimeoutMs = 8_000, awaitRadioLink = false) }
        runCurrent()
        rig.stackReportsDown(status = 0)
        runCurrent()
        assertThat(closing.isCompleted).isTrue()
        assertThat(rig.gattIsOpen()).isFalse()
        assertThat(rig.logs.none { "radio link" in it }).isTrue()
    }

    @Test fun anotherDevicesLinkDoesNotEndTheWait() = runTest {
        val rig = Rig().also { it.markConnected() }
        val closing = async { rig.transport.closeAndAwaitDisconnect(3_000, aclTimeoutMs = 8_000) }
        runCurrent(); rig.stackReportsDown(status = 0); runCurrent()
        rig.aclDown(rig.ctx.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice("02:00:5E:00:00:09")); runCurrent()
        assertThat(closing.isCompleted).isFalse()
        advanceTimeBy(8_001); runCurrent()
        assertThat(closing.isCompleted).isTrue()
        assertThat(rig.logs.any { "radio link still up" in it }).isTrue()
    }

    @Test fun aLossTheRadioReportedNeedsNoRadioWait() = runTest {
        val rig = Rig().also { it.markConnected() }
        val closing = async { rig.transport.closeAndAwaitDisconnect(3_000, aclTimeoutMs = 8_000) }
        runCurrent()
        rig.stackReportsDown(status = 8) // supervision timeout: the link is gone
        runCurrent()
        assertThat(closing.isCompleted).isTrue()
        assertThat(rig.logs.none { "radio link down" in it || "radio link still up" in it }).isTrue()
    }

    @Test fun otherBluetoothLinkChangesAreLoggedWithoutAddresses() = runTest {
        val rig = Rig()
        rig.transport.startLinkWatch()
        val other = rig.ctx.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice("02:00:5E:00:00:09")
        rig.ctx.sendBroadcast(
            Intent(BluetoothDevice.ACTION_ACL_CONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, other)
                .putExtra("android.bluetooth.device.extra.TRANSPORT", 1),
        )
        rig.aclDown()
        assertThat(rig.logs).contains("Bluetooth: another device #1 connected (classic link, unbonded, type unknown, class unknown)")
        assertThat(rig.logs).contains("Bluetooth: the detector disconnected (? link)")
        assertThat(rig.logs.none { "02:00:5E" in it }).isTrue()
        rig.transport.close()
        rig.logs.clear()
        rig.aclDown()
        assertThat(rig.logs).isEmpty()
    }

    @Test fun aLinkThatNeverCameUpDoesNotWait() = runTest {
        val rig = Rig() // no gatt, never connected
        val closing = async { rig.transport.closeAndAwaitDisconnect(3_000) }
        runCurrent()
        assertThat(closing.isCompleted).isTrue()
    }
}
