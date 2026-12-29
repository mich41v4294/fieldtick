package app.fieldtick.group

import app.fieldtick.model.Clock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runCurrent
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * LinkManager must not swallow cancellation around transport calls (a cancelled group mode kept dialling and starting
 * transports), and its teardown must still stop every transport when the scope is cancelled mid-way.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkManagerCancellationTest {
    private class FakeTransport(override val id: TransportId) : GroupTransport {
        override val capabilities = TransportCaps(32_000, true, BandwidthClass.MEDIUM)
        private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 16)
        override val events: Flow<TransportEvent> = _events.asSharedFlow()
        val startCalls = AtomicInteger()
        val stopEntered = AtomicInteger()
        val stopDone = AtomicInteger()
        /** When set, start() suspends until cancelled. */
        @Volatile var blockStart = false
        /** When set, stop() suspends until the gate opens (a suspension point that throws if the caller was cancelled). */
        @Volatile var stopGate: CompletableDeferred<Unit>? = null
        override suspend fun start(local: LocalAdvert, hints: Set<GroupHint>, mode: DutyMode) {
            startCalls.incrementAndGet()
            if (blockStart) awaitCancellation()
        }
        override suspend fun setDutyMode(mode: DutyMode) {}
        override suspend fun connect(peer: PeerRef) {}
        override suspend fun send(link: LinkId, frame: ByteArray) = true
        override suspend fun close(link: LinkId) {}
        override suspend fun stop() { stopEntered.incrementAndGet(); stopGate?.await(); stopDone.incrementAndGet() }
    }

    private class Rig {
        val sched = TestCoroutineScheduler()
        val scope = CoroutineScope(StandardTestDispatcher(sched) + SupervisorJob())
        val t1 = FakeTransport(TransportId.SIM)
        val t2 = FakeTransport(TransportId.LAN)
        val engine = GroupEngine(InMemoryGroupStore(), JdkGroupCrypto(7), GroupConfig(), Clock { sched.currentTime })
        init {
            engine.attach(scope, listOf(t1, t2), Clock { sched.currentTime })
            settle()
        }
        fun settle() { sched.advanceTimeBy(50); sched.runCurrent() }
    }

    @Test fun cancellingWhileATransportStartsStopsTheRemainingStarts() {
        val rig = Rig()
        rig.t1.blockStart = true
        rig.scope.launch { rig.engine.setProfile("Alex", 0); val g = rig.engine.createGroup("G"); rig.engine.beginInvite(g.id) }
        rig.sched.advanceTimeBy(10_000); rig.sched.runCurrent()
        assertThat(rig.t1.startCalls.get()).isEqualTo(1)
        assertThat(rig.t2.startCalls.get()).isEqualTo(0)

        rig.scope.cancel()
        rig.settle()
        assertThat(rig.t2.startCalls.get()).isEqualTo(0) // the cancelled start did not carry on to the next transport
    }

    @Test fun teardownStopsEveryTransportEvenWhenCancelledMidWay() {
        val rig = Rig()
        val gate = CompletableDeferred<Unit>()
        rig.t1.stopGate = gate
        val before2 = rig.t2.stopDone.get()
        val job = rig.scope.launch { rig.engine.detach() }
        rig.settle()
        assertThat(rig.t1.stopEntered.get()).isGreaterThan(0)

        job.cancel() // cancelled while the first transport is still stopping
        gate.complete(Unit)
        rig.settle()
        assertThat(rig.t1.stopDone.get()).isGreaterThan(0)
        assertThat(rig.t2.stopDone.get()).isGreaterThan(before2) // the second transport was stopped too
    }
}
