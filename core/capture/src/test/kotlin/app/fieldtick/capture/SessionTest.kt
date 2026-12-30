package app.fieldtick.capture

import app.fieldtick.codec.toHex
import app.fieldtick.detector.FrameDirection
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionTest {
    private fun TestScope.recorder(limits: CaptureLimits = CaptureLimits()) =
        DetectorCaptureRecorder(CaptureTransport.BLE, limits, { currentTime }, { 1 })

    private val dis = mapOf(
        uuid16(0x2A24) to "EX-100".toByteArray(),
        uuid16(0x2A25) to "SN123456".toByteArray(),
        uuid16(0x2A26) to "1.2.3".toByteArray(),
    )

    @Test fun `ble capture walks every step, reads only DIS, subscribes and never writes`() = runTest {
        val notif = listOf(NUS_TX to byteArrayOf(1, 2, 3), NUS_TX to byteArrayOf(4))
        val port = FakeGattPort(sampleServices, dis, notifications = notif)
        val s = DetectorCaptureSession(this, CaptureSource.Ble(CaptureAdvertisement(0, "Example", "02:00:5E:11:22:33", -60), port), recorder(), listenMs = 5_000).start()
        val data = s.await()

        assertThat(data.outcome).isEqualTo(CaptureOutcome.COMPLETE)
        // Exactly: connect, discover, three DIS reads, subscribe to both notify characteristics, close.
        assertThat(port.calls).containsExactly(
            "connect", "discover",
            "read:$DIS/${uuid16(0x2A24)}", "read:$DIS/${uuid16(0x2A25)}", "read:$DIS/${uuid16(0x2A26)}",
            "subscribe:$NUS_TX:notify", "subscribe:0000ffe1-0000-1000-8000-00805f9b34fb:notify", "close",
        ).inOrder()
        // The readable vendor characteristic (ffe1) and the writable RX were not touched.
        assertThat(port.calls.none { it.startsWith("write") }).isTrue()
        assertThat(port.calls.none { it.contains("ffe1") && it.startsWith("read") }).isTrue()
        assertThat(data.frames).hasSize(2)
        assertThat(data.frames.all { it.direction == FrameDirection.IN }).isTrue()
        assertThat(data.deviceInfo.map { it.label }).containsExactly("Model number", "Serial number", "Firmware revision")
        assertThat(data.gatt!!.mtu).isEqualTo(247)
        val model = data.gatt!!.services.first { it.uuid == DIS }.characteristics.first { it.uuid == uuid16(0x2A24) }
        assertThat(model.valueHex).isEqualTo("EX-100".toByteArray().toHex())
        assertThat(s.progress.value.steps.map { it.status }.toSet()).containsExactly(StepStatus.DONE)
        assertThat(s.progress.value.finished).isTrue()
    }

    @Test fun `indicate-only characteristic is subscribed with indicate`() = runTest {
        val svc = listOf(GattServiceInfo("0000aaaa-0000-1000-8000-00805f9b34fb", true, listOf(GattCharacteristicInfo("0000bbbb-0000-1000-8000-00805f9b34fb", setOf("indicate")))))
        val port = FakeGattPort(svc)
        DetectorCaptureSession(this, CaptureSource.Ble(null, port), recorder(), listenMs = 1_000).start().await()
        assertThat(port.calls).contains("subscribe:0000bbbb-0000-1000-8000-00805f9b34fb:indicate")
    }

    @Test fun `failed connect still yields a partial capture with the advertisement`() = runTest {
        val port = FakeGattPort(sampleServices, failConnect = true)
        val s = DetectorCaptureSession(this, CaptureSource.Ble(CaptureAdvertisement(0, "Example", "a", -60), port), recorder(), listenMs = 5_000).start()
        val data = s.await()
        assertThat(data.outcome).isEqualTo(CaptureOutcome.PARTIAL)
        assertThat(data.advertisements).hasSize(1)
        assertThat(data.errors.single()).contains("could not connect")
        assertThat(port.calls).containsExactly("connect", "close").inOrder()
        assertThat(s.progress.value.step(CaptureStepKind.CONNECT)!!.status).isEqualTo(StepStatus.FAILED)
        assertThat(s.progress.value.step(CaptureStepKind.LISTEN)!!.status).isEqualTo(StepStatus.SKIPPED)
    }

    @Test fun `unreadable DIS characteristic is recorded as a read error and does not stop the capture`() = runTest {
        val port = FakeGattPort(sampleServices, mapOf(uuid16(0x2A24) to "EX".toByteArray()))
        val data = DetectorCaptureSession(this, CaptureSource.Ble(null, port), recorder(), listenMs = 500).start().await()
        val c = data.gatt!!.services.first { it.uuid == DIS }.characteristics
        assertThat(c.first { it.uuid == uuid16(0x2A25) }.readError).isNotNull()
        assertThat(c.first { it.uuid == uuid16(0x2A24) }.valueHex).isNotNull()
        assertThat(data.outcome).isEqualTo(CaptureOutcome.COMPLETE)
    }

    @Test fun `listening stops at the listen window and honours the duration cap`() = runTest {
        val port = FakeGattPort(sampleServices, dis)
        DetectorCaptureSession(this, CaptureSource.Ble(null, port), recorder(), listenMs = 3_000).start().await()
        assertThat(currentTime).isAtMost(3_500)
        val port2 = FakeGattPort(sampleServices, dis)
        val t0 = currentTime
        DetectorCaptureSession(this, CaptureSource.Ble(null, port2), recorder(CaptureLimits(maxDurationMs = 1_000)), listenMs = 60_000).start().await()
        assertThat(currentTime - t0).isAtMost(1_500)
    }

    @Test fun `finish ends listening early and markers land in the capture`() = runTest {
        val port = FakeGattPort(sampleServices, dis)
        val s = DetectorCaptureSession(this, CaptureSource.Ble(null, port), recorder(), listenMs = 60_000).start()
        delay(2_000)
        val m = s.addMarker("button_pressed", "short press")
        assertThat(m!!.tMs).isAtLeast(2_000)
        s.finish()
        val data = s.await()
        assertThat(currentTime).isAtMost(3_000)
        assertThat(data.markers.map { it.kind }).containsExactly("button_pressed")
        assertThat(s.progress.value.markers).isEqualTo(1)
    }

    @Test fun `cancel aborts, closes the link and still hands back the partial data`() = runTest {
        val port = FakeGattPort(sampleServices, dis)
        val s = DetectorCaptureSession(this, CaptureSource.Ble(CaptureAdvertisement(0, "x", "a", -50), port), recorder(), listenMs = 60_000).start()
        delay(1_000)
        s.cancel()
        val data = s.await()
        assertThat(data.outcome).isEqualTo(CaptureOutcome.CANCELLED)
        assertThat(port.closed).isTrue()
        assertThat(data.advertisements).hasSize(1)
    }

    @Test fun `usb capture reads descriptors then listens passively`() = runTest {
        val usb = UsbCapture(0x0483, 0x5740, setup = "CDC-ACM: 115200 8N1 line coding to the USB bridge; nothing else")
        val port = object : ReadOnlyUsbPort {
            val calls = ArrayList<String>()
            override suspend fun describe(): UsbCapture { calls += "describe"; return usb }
            override suspend fun listen(listener: RawDataListener) {
                calls += "listen"
                listener.onData("ep:0x81", byteArrayOf(0x24, 0x31))
                delay(60_000)
            }
            override suspend fun close() { calls += "close" }
        }
        val data = DetectorCaptureSession(this, CaptureSource.Usb(port), DetectorCaptureRecorder(CaptureTransport.USB, nowMs = { currentTime }), listenMs = 2_000).start().await()
        assertThat(port.calls).containsExactly("describe", "listen", "close").inOrder()
        assertThat(data.usb!!.vendorId).isEqualTo(0x0483)
        assertThat(data.frames.single().channel).isEqualTo("ep:0x81")
        assertThat(data.outcome).isEqualTo(CaptureOutcome.COMPLETE)
    }

    @Test fun `usb permission failure yields a partial capture`() = runTest {
        val port = object : ReadOnlyUsbPort {
            override suspend fun describe(): UsbCapture = throw IllegalStateException("permission denied")
            override suspend fun listen(listener: RawDataListener) = error("must not listen")
            override suspend fun close() {}
        }
        val data = DetectorCaptureSession(this, CaptureSource.Usb(port), DetectorCaptureRecorder(CaptureTransport.USB, nowMs = { currentTime }), listenMs = 2_000).start().await()
        assertThat(data.outcome).isEqualTo(CaptureOutcome.PARTIAL)
        assertThat(data.errors.single()).contains("permission denied")
    }

    @Test fun `classic bluetooth stream is read only`() = runTest {
        val done = CompletableDeferred<Unit>()
        val port = object : ReadOnlySerialPort {
            override suspend fun listen(listener: RawDataListener) { listener.onData("stream", "\$GM,1\r\n".toByteArray()); done.complete(Unit); delay(60_000) }
            override suspend fun close() {}
        }
        val data = DetectorCaptureSession(this, CaptureSource.Classic(port, "HC-05"), DetectorCaptureRecorder(CaptureTransport.CLASSIC_BT, nowMs = { currentTime }), listenMs = 1_000).start().await()
        assertThat(data.frames.single().channel).isEqualTo("stream")
        assertThat(data.frames.single().direction).isEqualTo(FrameDirection.IN)
    }

    @Test fun `lan probe is recorded and a probe with only errors is partial`() = runTest {
        val ok = LanCapture("192.168.1.5", 80, probes = listOf(LanProbe("http_get", "http://192.168.1.5/", 200, bodySample = "{}", bodyBytes = 2)))
        val d1 = DetectorCaptureSession(this, CaptureSource.Lan({ ok }), DetectorCaptureRecorder(CaptureTransport.LAN, nowMs = { currentTime }), listenMs = 1).start().await()
        assertThat(d1.lan!!.probes).hasSize(1); assertThat(d1.outcome).isEqualTo(CaptureOutcome.COMPLETE)
        val bad = LanCapture("h", 80, probes = listOf(LanProbe("http_get", "x", error = "timeout")))
        val d2 = DetectorCaptureSession(this, CaptureSource.Lan({ bad }), DetectorCaptureRecorder(CaptureTransport.LAN, nowMs = { currentTime }), listenMs = 1).start().await()
        assertThat(d2.outcome).isEqualTo(CaptureOutcome.PARTIAL)
    }

    @Test fun `facts-only source is partial`() = runTest {
        val d = DetectorCaptureSession(this, CaptureSource.Facts(CaptureTransport.AUDIO), DetectorCaptureRecorder(CaptureTransport.AUDIO, nowMs = { currentTime })).start().await()
        assertThat(d.outcome).isEqualTo(CaptureOutcome.PARTIAL)
    }

    @Test fun `only well known side-effect free characteristics are read`() {
        assertThat(DetectorCaptureSession.shouldRead(DIS, uuid16(0x2A25))).isTrue()
        assertThat(DetectorCaptureSession.shouldRead("00001800-0000-1000-8000-00805f9b34fb", uuid16(0x2A00))).isTrue()
        assertThat(DetectorCaptureSession.shouldRead(NUS_SVC, NUS_TX)).isFalse()
        assertThat(DetectorCaptureSession.shouldRead("0000ffe0-0000-1000-8000-00805f9b34fb", "0000ffe1-0000-1000-8000-00805f9b34fb")).isFalse()
    }
}
