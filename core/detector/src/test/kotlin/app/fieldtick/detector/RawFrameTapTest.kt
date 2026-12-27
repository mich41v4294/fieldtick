package app.fieldtick.detector

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.UUID

class RawFrameTapTest {
    private val profile = NordicUart.profile("tap-test")

    private class Echo : SimulatedPeripheral {
        var link: PeripheralLink? = null
        override fun attach(link: PeripheralLink) { this.link = link }
        override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) { link!!.notify(NordicUart.TX, chunk.reversedArray()) }
    }

    @Test fun `tap sees both directions and the driver side is unchanged`() = runBlocking {
        val loop = LoopbackGattTransport(profile, Echo())
        val seen = ArrayList<Triple<FrameDirection, Channel, List<Byte>>>()
        val tapped = TappingTransport(loop) { d, c, b -> seen += Triple(d, c, b.toList()) }
        val got = ArrayList<InboundPacket>()
        tapped.setInboundHandler { got += it }

        tapped.write(byteArrayOf(1, 2, 3), Channel.Gatt(NordicUart.RX))

        assertThat(got.single().bytes.toList()).containsExactly(3.toByte(), 2.toByte(), 1.toByte()).inOrder()
        assertThat(seen.map { it.first }).containsExactly(FrameDirection.OUT, FrameDirection.IN).inOrder()
        assertThat(seen[0].third).containsExactly(1.toByte(), 2.toByte(), 3.toByte()).inOrder()
        assertThat(loop.writes.single().second.toList()).containsExactly(1.toByte(), 2.toByte(), 3.toByte()).inOrder()
        assertThat(tapped.mtu).isEqualTo(loop.mtu)
        assertThat(tapped.link).isEqualTo(loop.link)
    }

    @Test fun `a throwing tap never breaks the driver`() = runBlocking {
        val loop = LoopbackGattTransport(profile, Echo())
        val tapped = TappingTransport(loop) { _, _, _ -> error("boom") }
        val got = ArrayList<InboundPacket>()
        tapped.setInboundHandler { got += it }
        tapped.write(byteArrayOf(9), Channel.Gatt(NordicUart.RX))
        assertThat(got).hasSize(1)
    }

    @Test fun `tap receives private copies`() = runBlocking {
        val loop = LoopbackGattTransport(profile, Echo())
        var kept: ByteArray? = null
        val tapped = TappingTransport(loop) { d, _, b -> if (d == FrameDirection.IN) kept = b }
        var delivered: ByteArray? = null
        tapped.setInboundHandler { delivered = it.bytes }
        tapped.write(byteArrayOf(5, 6), Channel.Gatt(NordicUart.RX))
        delivered!![0] = 0
        assertThat(kept!![0]).isEqualTo(6.toByte())
    }
}
