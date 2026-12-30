package app.fieldtick.ble

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.Channel
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.raysid.RaysidDriver
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class GattTransportInboundGuardTest {
    @Test fun aRunOfThrowingInboundHandlersBecomesALinkErrorInsteadOfCrashing() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val adapter = ctx.getSystemService(BluetoothManager::class.java).adapter
        val device = adapter.getRemoteDevice("02:00:5E:00:00:01")
        val logs = mutableListOf<String>()
        val t = GattTransport(ctx, device, RaysidDriver.PROFILE, log = { logs += it })
        val events = mutableListOf<TransportEvent>()
        t.setLinkListener { events += it }
        t.setInboundHandler { throw IllegalStateException("parser bug") }
        t.deliverInbound(InboundPacket(Channel.Stream, byteArrayOf(1)))
        t.deliverInbound(InboundPacket(Channel.Stream, byteArrayOf(2)))
        assertThat(events).isEmpty() // isolated failures are tolerated (shared policy)
        t.deliverInbound(InboundPacket(Channel.Stream, byteArrayOf(3)))
        t.deliverInbound(InboundPacket(Channel.Stream, byteArrayOf(4)))
        assertThat(events).hasSize(1) // reported once
        assertThat((events.single() as TransportEvent.Disconnected).reason).contains("parser bug")
        assertThat(logs.any { "parser bug" in it }).isTrue()
    }
}
