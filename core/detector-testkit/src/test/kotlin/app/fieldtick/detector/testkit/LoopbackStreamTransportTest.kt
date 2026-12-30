package app.fieldtick.detector.testkit

import app.fieldtick.detector.Channel
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.UsbId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class LoopbackStreamTransportTest {
    private class EchoPeer : SimulatedStreamPeer {
        lateinit var link: StreamPeerLink
        val received = ArrayList<ByteArray>()
        override fun attach(link: StreamPeerLink) { this.link = link }
        override suspend fun onWrite(data: ByteArray) { received += data; link.send(data) }
    }

    private fun serialLink() = LinkProfile.UsbSerial(
        name = "test serial",
        ids = listOf(UsbId(0x0483, 0x5740, interfaceClass = UsbId.CLASS_CDC_COMM)),
        baud = 115200,
    )

    @Test
    fun byteAtATimeSplitsEveryPayloadIntoSingleBytes() = runTest {
        val peer = EchoPeer()
        val t = LoopbackStreamTransport(serialLink(), peer)
        t.byteAtATime = true
        val got = ArrayList<InboundPacket>()
        t.setInboundHandler { got += it }
        t.write("OK 42\r\n".toByteArray())
        assertThat(got).hasSize(7)
        assertThat(got.all { it.channel == Channel.Stream && it.bytes.size == 1 }).isTrue()
        assertThat(got.map { it.bytes[0] }.toByteArray().decodeToString()).isEqualTo("OK 42\r\n")
    }

    @Test
    fun burstCoalescing64KiBAndFlush() = runTest {
        val peer = EchoPeer()
        val t = LoopbackStreamTransport(serialLink(), peer)
        val got = ArrayList<ByteArray>()
        t.setInboundHandler { got += it.bytes }
        t.coalesceThresholdBytes = 65_536

        val chunk = ByteArray(16_384) { (it and 0xFF).toByte() }
        repeat(3) { peer.link.send(chunk) }
        assertThat(got).isEmpty() // below 64 KiB threshold
        peer.link.send(chunk) // hits 64 KiB
        assertThat(got).hasSize(1)
        assertThat(got[0]).hasLength(65_536)

        // Partial remainder delivered on flushBurst
        peer.link.send("tail".toByteArray())
        assertThat(got).hasSize(1)
        t.flushBurst()
        assertThat(got).hasSize(2)
        assertThat(got[1].decodeToString()).isEqualTo("tail")

        // Direct 64 KiB burst bypasses threshold
        val direct = ByteArray(65_536) { 0x5A }
        t.deliverBurst(direct)
        assertThat(got).hasSize(3)
        assertThat(got[2]).hasLength(65_536)
    }

    @Test
    fun dropMidFrameAndGarbageInjection() = runTest {
        val peer = EchoPeer()
        val t = LoopbackStreamTransport(serialLink(), peer)
        val got = ArrayList<String>()
        t.setInboundHandler { got += it.bytes.decodeToString() }

        t.dropNextInbound = true
        peer.link.send("DROPPED".toByteArray())
        peer.link.send("KEPT".toByteArray())
        assertThat(got).containsExactly("KEPT")

        t.dropNextInboundBytes = 5
        peer.link.send("ABC".toByteArray()) // drops 3, 2 remaining
        peer.link.send("DEFGH".toByteArray()) // drops 2 ("DE"), emits "FGH"
        assertThat(got).containsExactly("KEPT", "FGH").inOrder()

        t.injectGarbage(byteArrayOf(0x00, 0x7F))
        assertThat(got).hasSize(3)
    }

    @Test
    fun stallDropsInboundAndSuspendsWritesUntilUnstalled() = runTest {
        val peer = EchoPeer()
        val t = LoopbackStreamTransport(serialLink(), peer)
        val got = ArrayList<ByteArray>()
        t.setInboundHandler { got += it.bytes }

        t.setStalled(true)
        peer.link.send("ignored".toByteArray())
        assertThat(got).isEmpty()

        val writeJob = async { t.write("hello".toByteArray()) }
        runCurrent()
        assertThat(writeJob.isCompleted).isFalse()

        t.setStalled(false)
        runCurrent()
        assertThat(writeJob.isCompleted).isTrue()
        assertThat(got.single().decodeToString()).isEqualTo("hello")
    }

    @Test
    fun terminalEventsReportExactTypesAndFailWrites() = runTest {
        val cases = listOf<Pair<(LoopbackStreamTransport) -> Unit, TransportEvent>>(
            { t: LoopbackStreamTransport -> t.drop("lost") } to TransportEvent.Disconnected("lost"),
            { t: LoopbackStreamTransport -> t.detach("unplugged") } to TransportEvent.Detached("unplugged"),
            { t: LoopbackStreamTransport -> t.permissionLost("revoked") } to TransportEvent.PermissionLost("revoked"),
            { t: LoopbackStreamTransport -> t.blockedWhileLocked("unlock") } to TransportEvent.BlockedWhileLocked("unlock"),
        )
        for ((trigger, expected) in cases) {
            val t = LoopbackStreamTransport(serialLink(), EchoPeer())
            val events = ArrayList<TransportEvent>()
            t.setLinkListener { events += it }
            trigger(t)
            trigger(t) // idempotent
            assertThat(events).containsExactly(expected)
            assertThat(t.isTerminated).isTrue()
            val err = runCatching { t.write(byteArrayOf(1)) }.exceptionOrNull()
            assertThat(err).isInstanceOf(DetectorLinkLostException::class.java)
        }
    }

    @Test
    fun usbBulkMaxWriteAndAudioInputSelfSourcing() = runTest {
        val bulk = LinkProfile.UsbBulk(
            name = "RadiaCode USB",
            ids = listOf(UsbId(0x0483, 0xF123, interfaceClass = UsbId.CLASS_VENDOR)),
            iface = 0, epOut = 0x01, epIn = 0x81, maxPacket = 256,
        )
        val tb = LoopbackStreamTransport(bulk, EchoPeer())
        assertThat(tb.maxWrite).isEqualTo(256)

        val audio = LinkProfile.AudioInput(name = "Audio click", sampleRateHz = 48_000, channels = 1)
        val ta = LoopbackStreamTransport(audio, EchoPeer())
        assertThat(ta.maxWrite).isEqualTo(Int.MAX_VALUE)
        assertThat(runCatching { ta.write(byteArrayOf(1)) }.exceptionOrNull()).isInstanceOf(UnsupportedOperationException::class.java)
    }

    @Test
    fun aRunOfThrowingHandlersDropsTheLinkLikeARealTransport() = runTest {
        val peer = EchoPeer()
        val t = LoopbackStreamTransport(serialLink(), peer, maxConsecutiveInboundFailures = 2)
        val events = ArrayList<TransportEvent>()
        t.setLinkListener { events += it }
        t.setInboundHandler { error("parser bug") }
        peer.link.send(byteArrayOf(1))
        assertThat(events).isEmpty() // an isolated failure is tolerated
        peer.link.send(byteArrayOf(2))
        assertThat(events).hasSize(1)
        assertThat((events.single() as TransportEvent.Disconnected).reason).contains("parser bug")
        assertThat(t.isTerminated).isTrue()
        val e = runCatching { t.write(byteArrayOf(3)) }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorLinkLostException::class.java)
    }
}
