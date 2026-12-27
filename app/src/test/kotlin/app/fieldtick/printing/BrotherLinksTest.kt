package app.fieldtick.printing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.ble.RfcommDeviceAdapter
import app.fieldtick.ble.RfcommSocketAdapter
import app.fieldtick.brother.BrotherException
import app.fieldtick.brother.BrotherFailure
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.LinkKind
import app.fieldtick.brother.PermissionKind
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class BrotherLinksTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val wifi = BrotherPrinter("a", "QL", BrotherModel.QL_820NWB, LinkKind.WIFI_TCP, host = "192.0.2.50")
    private val bt = BrotherPrinter("b", "PT", BrotherModel.PT_P910BT, LinkKind.BLUETOOTH_SPP, btAddress = "02:00:5E:00:00:01")

    private class FakeSocket(val out: ByteArrayOutputStream = ByteArrayOutputStream(), val failSecure: Boolean = false) : RfcommSocketAdapter {
        override val inputStream = ByteArrayInputStream(ByteArray(0))
        override val outputStream = out
        var connected = false
        var closes = 0
        override fun connect() { if (failSecure) throw IOException("secure failed"); connected = true }
        override fun close() { closes++ }
    }

    private class FakeDevice(val socket: FakeSocket, override val bonded: Boolean = true, val insecure: FakeSocket = FakeSocket()) : RfcommDeviceAdapter {
        override val address = "02:00:5E:00:00:01"
        override val name: String? = "PT-P910BT0000"
        var secureCalls = 0
        var insecureCalls = 0
        override fun createSecureSocket(uuid: UUID): RfcommSocketAdapter { secureCalls++; return socket }
        override fun createInsecureSocket(uuid: UUID): RfcommSocketAdapter { insecureCalls++; return insecure }
    }

    private fun links(
        net: Boolean = true, bluetooth: Boolean = true, btOn: Boolean = true, device: RfcommDeviceAdapter? = null,
        connect: (String, Int, Int) -> app.fieldtick.brother.PrinterLink = { _, _, _ -> ScriptedLink() },
    ) = BrotherLinks(ctx, localNetworkGranted = { net }, bluetoothConnectGranted = { bluetooth }, tcpConnect = connect, rfcomm = { device }, bluetoothEnabled = { btOn }, cancelDiscovery = {})

    private fun failure(block: () -> Unit) = assertThrows(BrotherException::class.java, block).failure

    @Test fun nothingIsContactedWithoutThePermission() {
        var contacted = false
        val l = links(net = false, connect = { _, _, _ -> contacted = true; ScriptedLink() })
        assertThat(failure { l.open(wifi) }).isEqualTo(BrotherFailure.PermissionDenied(PermissionKind.LOCAL_NETWORK))
        assertThat(contacted).isFalse()
        val b = links(bluetooth = false, device = FakeDevice(FakeSocket()))
        assertThat(failure { b.open(bt) }).isEqualTo(BrotherFailure.PermissionDenied(PermissionKind.BLUETOOTH))
    }

    @Test fun missingPermissionsPerLinkKind() {
        assertThat(links(net = true).missingPermissions(wifi)).isEmpty()
        assertThat(links(bluetooth = false).missingPermissions(bt)).containsExactly(android.Manifest.permission.BLUETOOTH_CONNECT)
        assertThat(links(bluetooth = false).missingPermissions(wifi)).isEmpty()
    }

    @Test fun tcpRetriesOnceThenReportsUnreachable() {
        var calls = 0
        val l = links(connect = { _, _, _ -> calls++; throw IOException("No route to host") })
        val f = failure { l.open(wifi) } as BrotherFailure.Unreachable
        assertThat(f.detail).contains("No route")
        assertThat(calls).isEqualTo(BrotherLinks.CONNECT_ATTEMPTS)
        val t = links(connect = { _, _, _ -> throw SocketTimeoutException("timed out") })
        assertThat((failure { t.open(wifi) } as BrotherFailure.Unreachable).detail).isEqualTo("timeout")
    }

    @Test fun osRefusalIsAPermissionProblemNotAnUnreachablePrinter() {
        assertThat(failure { links(connect = { _, _, _ -> throw SecurityException("ACCESS_LOCAL_NETWORK denied") }).open(wifi) })
            .isEqualTo(BrotherFailure.PermissionDenied(PermissionKind.LOCAL_NETWORK))
        assertThat(failure { links(connect = { _, _, _ -> throw java.net.SocketException("connect failed: EPERM (Operation not permitted)") }).open(wifi) })
            .isEqualTo(BrotherFailure.PermissionDenied(PermissionKind.LOCAL_NETWORK))
    }

    @Test fun tcpOpensAnAddressWithTheConfiguredPort() {
        var seen: Triple<String, Int, Int>? = null
        links(connect = { h, p, t -> seen = Triple(h, p, t); ScriptedLink() }).open(wifi.copy(port = 9101))
        assertThat(seen).isEqualTo(Triple("192.0.2.50", 9101, BrotherLinks.CONNECT_TIMEOUT_MS))
    }

    @Test fun bluetoothChecksRadioPairingAndFallsBackToTheInsecureRecord() {
        assertThat(failure { links(btOn = false, device = FakeDevice(FakeSocket())).open(bt) }).isEqualTo(BrotherFailure.BluetoothOff)
        assertThat(failure { links(device = null).open(bt) }).isEqualTo(BrotherFailure.NotPaired)
        assertThat(failure { links(device = FakeDevice(FakeSocket(), bonded = false)).open(bt) }).isEqualTo(BrotherFailure.NotPaired)
        val dev = FakeDevice(FakeSocket(failSecure = true))
        val link = links(device = dev).open(bt)
        link.write(byteArrayOf(1, 2, 3))
        assertThat(dev.secureCalls).isEqualTo(1)
        assertThat(dev.insecureCalls).isEqualTo(1)
        assertThat(dev.insecure.out.toByteArray().toList()).containsExactly(1.toByte(), 2.toByte(), 3.toByte()).inOrder()
        val bad = FakeDevice(FakeSocket(failSecure = true), insecure = FakeSocket(failSecure = true))
        assertThat(failure { links(device = bad).open(bt) }).isInstanceOf(BrotherFailure.Unreachable::class.java)
    }

    @Test fun socketsWhoseConnectFailedAreClosed() {
        // A failed RFCOMM connect leaves the socket (and its channel) open unless it is closed: every retry and fallback
        // of a printer out of range would leak one.
        val secure = FakeSocket(failSecure = true)
        val insecure = FakeSocket(failSecure = true)
        assertThat(failure { links(device = FakeDevice(secure, insecure = insecure)).open(bt) }).isInstanceOf(BrotherFailure.Unreachable::class.java)
        assertThat(secure.closes).isEqualTo(BrotherLinks.CONNECT_ATTEMPTS)
        assertThat(insecure.closes).isEqualTo(BrotherLinks.CONNECT_ATTEMPTS)

        // The socket that did connect stays open for the job.
        val fallback = FakeSocket()
        val dev = FakeDevice(FakeSocket(failSecure = true), insecure = fallback)
        links(device = dev).open(bt)
        assertThat(dev.socket.closes).isEqualTo(1)
        assertThat(fallback.closes).isEqualTo(0)
    }
}
