package app.fieldtick.detector

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.coroutines.cancellation.CancellationException

class StreamTransportBaseTest {
    private class FakeStream(max: Int = 3) : StreamTransportBase(maxConsecutiveInboundFailures = max) {
        override val link: LinkProfile = LinkProfile.Tcp("fake")
        var terminalHooks = 0
        override suspend fun write(data: ByteArray, channel: Channel) = requireStream(channel)
        fun push(vararg b: Int): Boolean = deliver(ByteArray(b.size) { b[it].toByte() })
        fun end(event: TransportEvent): Boolean = emitTerminal(event)
        fun close(): Boolean = markClosed()
        override fun onTerminal(event: TransportEvent) { terminalHooks++ }
    }

    @Test fun anIsolatedHandlerFailureIsToleratedAndTheLinkStaysUp() {
        val t = FakeStream()
        val events = ArrayList<TransportEvent>()
        val got = ArrayList<Int>()
        t.setLinkListener { events += it }
        t.setInboundHandler { if (it.bytes[0].toInt() == 2) error("bad frame") else got += it.bytes[0].toInt() }
        assertThat(t.push(1)).isTrue()
        assertThat(t.push(2)).isTrue()
        assertThat(t.push(3)).isTrue()
        assertThat(got).containsExactly(1, 3).inOrder()
        assertThat(events).isEmpty()
        assertThat(t.isTerminated).isFalse()
        assertThat(t.inboundFailureCount).isEqualTo(1)
    }

    @Test fun aSuccessfulDeliveryResetsTheConsecutiveCount() {
        val t = FakeStream()
        var fail = true
        t.setInboundHandler { if (fail) error("x") }
        t.push(1); t.push(1)
        fail = false
        t.push(1)
        fail = true
        t.push(1); t.push(1)
        assertThat(t.isTerminated).isFalse()
    }

    @Test fun aRunOfFailuresEndsTheLinkOnceWithADisconnect() {
        val t = FakeStream()
        val events = ArrayList<TransportEvent>()
        t.setLinkListener { events += it }
        t.setInboundHandler { error("parser bug") }
        assertThat(t.push(1)).isTrue()
        assertThat(t.push(1)).isTrue()
        assertThat(t.push(1)).isFalse() // limit reached: the reader stops
        assertThat(events).hasSize(1)
        val ev = events.single() as TransportEvent.Disconnected
        assertThat(ev.reason).contains("3 times in a row")
        assertThat(ev.reason).contains("parser bug")
        assertThat(t.terminalEvent).isEqualTo(ev)
        // a later terminal event is ignored: still one event
        assertThat(t.end(TransportEvent.Disconnected("closed"))).isFalse()
        assertThat(events).hasSize(1)
        assertThat(t.terminalHooks).isEqualTo(1)
    }

    @Test fun cancellationIsNotAFailure() {
        val t = FakeStream()
        t.setInboundHandler { throw CancellationException("cancelled") }
        assertThrows(CancellationException::class.java) { t.push(1) }
        assertThat(t.inboundFailureCount).isEqualTo(0)
    }

    @Test fun terminalEventsAreReportedOnceAndCloseIsOneShot() {
        val t = FakeStream()
        val events = ArrayList<TransportEvent>()
        t.setLinkListener { events += it }
        assertThat(t.end(TransportEvent.PermissionLost("denied"))).isTrue()
        assertThat(t.end(TransportEvent.Disconnected("later"))).isFalse()
        assertThat(events).hasSize(1)
        assertThat(t.terminalEvent!!.terminalReason).isEqualTo("denied")
        assertThat(t.close()).isTrue()
        assertThat(t.close()).isFalse()
    }

    @Test fun aThrowingListenerDoesNotBreakTheTransport() {
        val t = FakeStream()
        t.setLinkListener { error("listener bug") }
        assertThat(t.end(TransportEvent.Disconnected("x"))).isTrue()
        assertThat(t.isTerminated).isTrue()
    }

    @Test fun streamTransportsRejectGattChannels() {
        val t = FakeStream()
        val e = runCatching { kotlinx.coroutines.runBlocking { t.write(byteArrayOf(1), Channel.Gatt(java.util.UUID.randomUUID())) } }.exceptionOrNull()
        assertThat(e).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test fun theDispatcherDeliversOwnedCopiesAndCountsFailures() {
        var fatal: String? = null
        val d = InboundDispatcher(maxConsecutiveFailures = 2) { fatal = it }
        d.handler = { error("boom") }
        assertThat(d.deliver(InboundPacket(Channel.Stream, byteArrayOf(1)))).isTrue()
        assertThat(d.deliver(InboundPacket(Channel.Stream, byteArrayOf(1)))).isFalse()
        assertThat(fatal).contains("2 times in a row")
        assertThat(d.failureCount).isEqualTo(2)
    }
}
