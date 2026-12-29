package app.fieldtick.ble

import android.app.Application
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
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
        init {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val device = ctx.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice("02:00:5E:00:00:02")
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
        assertThat(rig.logs.any { "link down" in it }).isTrue()
    }

    @Test fun aStackThatNeverConfirmsIsWaitedForOnlyBrieflyThenClosedAnyway() = runTest {
        val rig = Rig().also { it.markConnected() }
        val closing = async { rig.transport.closeAndAwaitDisconnect(3_000) }
        runCurrent(); advanceTimeBy(2_999); runCurrent()
        assertThat(closing.isCompleted).isFalse()
        advanceTimeBy(2); runCurrent()
        assertThat(closing.isCompleted).isTrue()
        assertThat(rig.gattIsOpen()).isFalse()
        assertThat(rig.logs.any { "no disconnect confirmation" in it }).isTrue()
    }

    @Test fun aLinkThatNeverCameUpDoesNotWait() = runTest {
        val rig = Rig() // no gatt, never connected
        val closing = async { rig.transport.closeAndAwaitDisconnect(3_000) }
        runCurrent()
        assertThat(closing.isCompleted).isTrue()
    }
}
