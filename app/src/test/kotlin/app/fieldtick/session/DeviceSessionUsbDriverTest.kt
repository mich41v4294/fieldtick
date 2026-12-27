package app.fieldtick.session

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.radiacode.RadiacodeDriver
import app.fieldtick.detector.radiacode.RadiacodeUsbBulkProfile
import app.fieldtick.detector.scinticore.ScintiCoreCommon
import app.fieldtick.detector.scinticore.ScintiCoreDriver
import app.fieldtick.detector.scinticore.ScintiCoreProtocol
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import app.fieldtick.engine.SurveyClock
import app.fieldtick.model.TransportKind
import app.fieldtick.protocol.sim.Scenarios
import app.fieldtick.protocol.sim.SimulatedRadiacode
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/**
 * End-to-end [DeviceSession] tests for `Target.Usb`: the real drivers (RadiaCode vendor bulk,
 * ScintiCore DPU UART serial) against loopback transports with simulated detectors at the far end,
 * plus the USB reconnect/permission policies that keep the app from hammering the user.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DeviceSessionUsbDriverTest {

    private fun TestScope.clock() = object : SurveyClock {
        override fun elapsedMs() = 1_000_000L + testScheduler.currentTime
        override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
    }

    /** [SimulatedRadiacode] adapted to a [LoopbackStreamTransport] mimicking USB vendor bulk (0483:F123). */
    private class RadiacodeBulkPeer(val sim: SimulatedRadiacode) : SimulatedStreamPeer {
        override fun attach(link: StreamPeerLink) {
            sim.setNotificationHandler { link.send(it) }
            sim.onPowerOff = { link.disconnect("detector switched off") }
        }

        override suspend fun onWrite(data: ByteArray) = sim.write(data)
    }

    @Test
    fun radiacodeUsbBulkTargetHandshakesAndStreamsThroughTheSession() = runTest {
        val clock = clock()
        val sim = SimulatedRadiacode(Scenarios.constant(60.0), { clock.elapsedMs() + 1_000_000 }, Random(17))
        var created = 0
        lateinit var currentTransport: LoopbackStreamTransport
        val session = DeviceSession(
            context = ApplicationProvider.getApplicationContext(),
            scope = backgroundScope,
            clock = clock,
            drivers = DriverRegistry(listOf(RadiacodeDriver())),
            usbTransportFactory = { _, _ ->
                created++
                LoopbackStreamTransport(RadiacodeUsbBulkProfile, RadiacodeBulkPeer(sim)).also { currentTransport = it }
            },
            captureDir = { null },
        )
        val updates = mutableListOf<DeviceUpdate>()
        session.sink = { updates += it }

        session.start(Target.Usb("usb-rc110", "RadiaCode", 0x0483, 0xF123, RadiacodeDriver.ID))
        runCurrent()
        assertThat(created).isEqualTo(1)
        assertThat(session.state.value.handshake?.identity?.driverId).isEqualTo(RadiacodeDriver.ID)
        assertThat(session.state.value.transport).isEqualTo(TransportKind.USB)
        assertThat(session.state.value.link).isEqualTo(app.fieldtick.model.LinkState.CONNECTED)

        advanceTimeBy(5_000)
        runCurrent()
        val samples = updates.filterIsInstance<DeviceUpdate.Samples>().flatMap { it.samples }
        assertThat(samples).isNotEmpty()
        assertThat(samples.first().cps).isGreaterThan(0.0)

        // Unplug: the session waits for a re-attach instead of a fast retry storm.
        currentTransport.detach("USB cable unplugged")
        session.onUsbAttachChanged(attached = false)
        runCurrent()
        assertThat(session.state.value.problem).isInstanceOf(LinkProblem.Detached::class.java)
        advanceTimeBy(55_000)
        runCurrent()
        assertThat(created).isEqualTo(1)

        session.onUsbAttachChanged(attached = true)
        runCurrent()
        assertThat(created).isEqualTo(2)
        assertThat(session.state.value.problem).isNull()
        session.stop()
        runCurrent()
    }

    /** Minimal ScintiCore DPU responder: answers the handshake and 1 Hz poll commands, `$ERR` for the rest. */
    private class MiniScintiCoreDpu(private val cps: Int = 40) : SimulatedStreamPeer {
        private lateinit var link: StreamPeerLink
        private var buf = ByteArray(0)

        /** Every command header received, in order. */
        val commands = mutableListOf<String>()

        override fun attach(l: StreamPeerLink) {
            link = l
        }

        override suspend fun onWrite(data: ByteArray) {
            buf += data
            while (true) {
                val at = buf.indexOf(ScintiCoreProtocol.SYNC)
                if (at < 0) {
                    buf = if (buf.isNotEmpty() && buf.last() == ScintiCoreProtocol.SYNC) {
                        buf.copyOfRange(buf.size - 1, buf.size)
                    } else {
                        ByteArray(0)
                    }
                    return
                }
                if (at > 0) buf = buf.copyOfRange(at, buf.size)
                if (buf.size < ScintiCoreProtocol.FRAME_SIZE) return
                if (buf[ScintiCoreProtocol.FRAME_SIZE - 1] != ScintiCoreProtocol.TERMINATOR) {
                    buf = buf.copyOfRange(1, buf.size) // false sync: drop one byte, like the driver's framer
                    continue
                }
                val frame = buf.copyOfRange(0, ScintiCoreProtocol.FRAME_SIZE)
                buf = buf.copyOfRange(ScintiCoreProtocol.FRAME_SIZE, buf.size)
                val cmd = String(frame, 1, 3, Charsets.US_ASCII)
                commands += cmd
                link.send(response(cmd))
            }
        }

        private fun response(cmd: String): ByteArray {
            val payload = when (cmd) {
                ScintiCoreProtocol.CMD_RUS -> ByteArray(0)
                ScintiCoreProtocol.CMD_RST -> byteArrayOf(2) // AFBR + LYSO
                ScintiCoreProtocol.CMD_REO -> u16(0)
                ScintiCoreProtocol.CMD_REM -> u32(1000)
                ScintiCoreProtocol.CMD_RPS -> byteArrayOf(0, 0) // vibrator, buzzer off
                ScintiCoreProtocol.CMD_RCE -> byteArrayOf(1) // hardware click output enabled
                ScintiCoreProtocol.CMD_RID -> u16(10)
                ScintiCoreProtocol.CMD_RCS -> u16(cps.toLong())
                ScintiCoreProtocol.CMD_RDS -> f32(cps / ScintiCoreCommon.CPS_PER_MICRO_SV_H)
                ScintiCoreProtocol.CMD_RDT -> u32(ScintiCoreProtocol.TEMP_RAW_OFFSET + 22_400)
                else -> return resp16(ScintiCoreProtocol.CMD_ERR, byteArrayOf(0xFF.toByte()))
            }
            return resp16(cmd, payload)
        }

        private fun resp16(cmd: String, payload: ByteArray = ByteArray(0)): ByteArray {
            val f = ByteArray(ScintiCoreProtocol.FRAME_SIZE) { ScintiCoreProtocol.PAD }
            f[0] = ScintiCoreProtocol.SYNC
            cmd.forEachIndexed { i, c -> f[1 + i] = c.code.toByte() }
            payload.forEachIndexed { i, b -> f[4 + i] = b }
            f[14] = ScintiCoreProtocol.checksum(f, 0, 14).toByte()
            f[15] = ScintiCoreProtocol.TERMINATOR
            return f
        }

        private fun u16(v: Long) = byteArrayOf(v.toByte(), (v ushr 8).toByte())
        private fun u32(v: Long) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
        private fun f32(v: Double) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v.toFloat()).array()
    }

    @Test
    fun scinticoreUsbSerialTargetHandshakesStreamsAndKeepsStableSerialIdentity() = runTest {
        val clock = clock()
        var created = 0
        lateinit var currentTransport: LoopbackStreamTransport
        lateinit var currentDpu: MiniScintiCoreDpu
        val session = DeviceSession(
            context = ApplicationProvider.getApplicationContext(),
            scope = backgroundScope,
            clock = clock,
            drivers = DriverRegistry(listOf(ScintiCoreDriver())),
            usbTransportFactory = { _, _ ->
                created++
                val dpu = MiniScintiCoreDpu()
                currentDpu = dpu
                LoopbackStreamTransport(
                    ScintiCoreDriver.DPU_SERIAL_PROFILE,
                    dpu,
                    peerAddress = "DPU-1234", // the adapter's stable USB serial number
                ).also { currentTransport = it }
            },
            captureDir = { null },
        )
        val updates = mutableListOf<DeviceUpdate>()
        session.sink = { updates += it }

        // CH340 is ambiguous: the driver was chosen explicitly (disambiguation dialog), as Target.Usb carries.
        session.start(Target.Usb("usb-ch340", "ScintiCore DPU", 0x1A86, 0x7523, ScintiCoreDriver.ID))
        runCurrent()
        assertThat(created).isEqualTo(1)
        val hs = session.state.value.handshake
        assertThat(hs?.identity?.driverId).isEqualTo(ScintiCoreDriver.ID)
        // The saved-detector identity keys on the adapter's serial number, not the volatile /dev/bus name.
        assertThat(hs?.identity?.serial).isEqualTo("DPU-1234")
        assertThat(hs?.identity?.extra?.get("link")).isEqualTo("USB serial (DPU UART)")
        assertThat(session.state.value.transport).isEqualTo(TransportKind.USB)
        // Handshake order: ping, head, energy calibration, peripherals, click output, divider.
        assertThat(currentDpu.commands.subList(0, 7))
            .containsExactly(
                ScintiCoreProtocol.CMD_RUS, ScintiCoreProtocol.CMD_RST, ScintiCoreProtocol.CMD_REO,
                ScintiCoreProtocol.CMD_REM, ScintiCoreProtocol.CMD_RPS, ScintiCoreProtocol.CMD_RCE,
                ScintiCoreProtocol.CMD_RID,
            )
            .inOrder()

        advanceTimeBy(3_000)
        runCurrent()
        val samples = updates.filterIsInstance<DeviceUpdate.Samples>().flatMap { it.samples }
        assertThat(samples).isNotEmpty()
        assertThat(samples.first().cps).isEqualTo(40.0)

        session.stop()
        runCurrent()
    }

    @Test
    fun bleOnlyDriverOverUsbFailsFastWithoutClaimingATransport() = runTest {
        val clock = clock()
        var created = 0
        val session = DeviceSession(
            context = ApplicationProvider.getApplicationContext(),
            scope = backgroundScope,
            clock = clock,
            drivers = DriverRegistry(listOf(app.fieldtick.detector.bgeigie.BGeigieDriver(), RadiacodeDriver())),
            usbTransportFactory = { _, _ ->
                created++
                LoopbackStreamTransport(RadiacodeUsbBulkProfile, RadiacodeBulkPeer(SimulatedRadiacode()))
            },
            captureDir = { null },
        )
        // A BLE-only driver id on a Target.Usb (stale persisted target, hand-edited config) must
        // fail immediately with a clear error and never claim a USB transport — not even through an
        // injected transport factory.
        session.start(Target.Usb("usb-x", "BLE-only?", 0x1234, 0x5678, "bgeigie"))
        runCurrent()
        assertThat(created).isEqualTo(0)
        assertThat(session.state.value.lastError).contains("no USB link profile")
        session.stop()
        runCurrent()
    }

    @Test
    fun usbPermissionLossWaitsForTheUserInsteadOfReShowingTheSystemDialog() = runTest {
        val clock = clock()
        val sim = SimulatedRadiacode(Scenarios.constant(30.0), { clock.elapsedMs() + 1_000_000 }, Random(23))
        var created = 0
        lateinit var currentTransport: LoopbackStreamTransport
        val session = DeviceSession(
            context = ApplicationProvider.getApplicationContext(),
            scope = backgroundScope,
            clock = clock,
            drivers = DriverRegistry(listOf(RadiacodeDriver())),
            usbTransportFactory = { _, _ ->
                created++
                LoopbackStreamTransport(RadiacodeUsbBulkProfile, RadiacodeBulkPeer(sim)).also { currentTransport = it }
            },
            captureDir = { null },
        )
        session.start(Target.Usb("usb-rc110", "RadiaCode", 0x0483, 0xF123, RadiacodeDriver.ID))
        runCurrent()
        assertThat(session.state.value.handshake).isNotNull()

        // Permission revoked mid-session (e.g. the user tapped "deny" or the grant was reset).
        currentTransport.permissionLost("USB permission revoked")
        advanceTimeBy(3_000) // the driver notices the dead stream on its next poll
        runCurrent()
        assertThat(session.state.value.problem).isInstanceOf(LinkProblem.PermissionDenied::class.java)

        // The session must NOT re-request permission on a timer (that would pop the system dialog
        // again and again); it waits for a fresh attach or the user's explicit reconnect.
        advanceTimeBy(120_000)
        runCurrent()
        assertThat(created).isEqualTo(1)

        session.kick() // user tapped "Reconnect"
        runCurrent()
        assertThat(created).isEqualTo(2)
        session.stop()
        runCurrent()
    }
}