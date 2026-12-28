package app.fieldtick.group.transport.nearby

import app.fieldtick.group.DutyMode
import app.fieldtick.group.LinkId
import app.fieldtick.group.LocalAdvert
import app.fieldtick.group.PeerRef
import app.fieldtick.group.TransportEvent
import app.fieldtick.group.TransportId
import app.fieldtick.group.TransportStatus
import app.fieldtick.group.TransportStatus.Unavailable.Reason
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class NearbyTransportTest {
    private val hint = hintOf(1)
    private val local = LocalAdvert(hint, mh(1))

    private val created = mutableListOf<NearbyConnectionsTransport>()

    /** runTest that always stops transports: a failed assertion must not leave duty-cycle loops spinning in virtual time forever. */
    private fun runNb(body: suspend TestScope.() -> Unit) = runTest {
        try { body() } finally { created.forEach { it.stop() }; created.clear() }
    }

    private class Rig(val scope: TestScope, val backend: FakeNearbyBackend, val transport: NearbyConnectionsTransport, val events: Channel<TransportEvent>) {
        fun drain(): List<TransportEvent> { with(scope) { runCurrent() }; return generateSequence { events.tryReceive().getOrNull() }.toList() }
    }

    private fun TestScope.rig(
        playProblem: String? = null,
        missing: () -> List<String> = { emptyList() },
        config: NearbyConfig = NearbyConfig(),
    ): Rig {
        val backend = FakeNearbyBackend { currentTime }
        val t = NearbyConnectionsTransport(backend, { playProblem }, missing, config, StandardTestDispatcher(testScheduler), { currentTime }, Random(3))
        val ch = Channel<TransportEvent>(Channel.UNLIMITED)
        created += t
        t.events.onEach { ch.trySend(it) }.launchIn(backgroundScope)
        runCurrent() // subscribe before anything is emitted (the shared flow has no replay)
        return Rig(this, backend, t, ch)
    }

    private fun Rig.connectEndpoint(id: String, member: Int, incoming: Boolean = false, digits: String? = "1234"): LinkId {
        backend.listener!!.onConnectionInitiated(id, NearbyConnectionInit(incoming, infoOf(hint, member), digits))
        backend.listener!!.onConnectionResult(id, true, 0)
        val up = drain().filterIsInstance<TransportEvent.LinkUp>().last()
        return up.link
    }

    // --- availability ----------------------------------------------------------------------------------

    @Test fun missingPlayServicesIsReportedAndNothingIsStarted() = runNb {
        val r = rig(playProblem = "Google Play services unavailable (code 1)")
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        val s = r.transport.status.value as TransportStatus.Unavailable
        assertThat(s.reason).isEqualTo(Reason.PLAY_SERVICES_MISSING)
        assertThat(r.backend.calls).isEmpty()
    }

    @Test fun missingPermissionsAreReportedWithTheExactList() = runNb {
        val r = rig(missing = { listOf("android.permission.BLUETOOTH_ADVERTISE") })
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        assertThat(r.transport.status.value).isEqualTo(TransportStatus.PermissionsMissing(listOf("android.permission.BLUETOOTH_ADVERTISE")))
        assertThat(r.backend.calls).isEmpty()
    }

    @Test fun grantingPermissionsAndStartingAgainRecovers() = runNb {
        var missing = listOf("p")
        val r = rig(missing = { missing })
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        missing = emptyList()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        assertThat(r.transport.status.value).isEqualTo(TransportStatus.Ready)
        assertThat(r.backend.count("adv+")).isEqualTo(1)
    }

    @Test fun nearbyApiUnavailableBehindSandboxedPlayServicesSurfaces() = runNb {
        val r = rig()
        r.backend.advertisingResult = NearbyResult.Failed(NearbyFailure.API_UNAVAILABLE, 17)
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        assertThat((r.transport.status.value as TransportStatus.Unavailable).reason).isEqualTo(Reason.NEARBY_API_UNAVAILABLE)
    }

    @Test fun hangingNearbyCallIsATimeoutMappedToApiUnavailable() = runNb {
        val r = rig()
        r.backend.advertisingResult = NearbyResult.Failed(NearbyFailure.TIMEOUT)
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        assertThat((r.transport.status.value as TransportStatus.Unavailable).reason).isEqualTo(Reason.NEARBY_API_UNAVAILABLE)
    }

    @Test fun bluetoothAndLocationOffMapToTheirReasons() = runNb {
        val r = rig()
        r.backend.advertisingResult = NearbyResult.Failed(NearbyFailure.BLUETOOTH_OFF)
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        assertThat((r.transport.status.value as TransportStatus.Unavailable).reason).isEqualTo(Reason.BLUETOOTH_OFF)
        r.backend.advertisingResult = NearbyResult.Failed(NearbyFailure.LOCATION_OFF)
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        assertThat((r.transport.status.value as TransportStatus.Unavailable).reason).isEqualTo(Reason.LOCATION_OFF)
    }

    @Test fun alreadyAdvertisingCountsAsStarted() = runNb {
        val r = rig()
        r.backend.advertisingResult = NearbyResult.Failed(NearbyFailure.ALREADY_ACTIVE)
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        assertThat(r.transport.status.value).isEqualTo(TransportStatus.Ready)
    }

    // --- advertising / discovery ---------------------------------------------------------------------

    @Test fun advertisesOnlyTheOpaqueRotatingTags() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.LOW_POWER_ADVERTISE)
        assertThat(r.backend.advertisedInfo).isEqualTo(EndpointInfo(hint.bytes, local.memberHint).encode())
        assertThat(r.backend.advertisedLowPower).isTrue()
        assertThat(r.backend.count("disc+")).isEqualTo(0)
        assertThat(r.transport.status.value).isEqualTo(TransportStatus.Ready)
    }

    @Test fun startIsIdempotentAndRestartsAdvertisingWhenTheTagRotates() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.LOW_POWER_ADVERTISE)
        r.transport.start(local, setOf(hint), DutyMode.LOW_POWER_ADVERTISE)
        assertThat(r.backend.count("adv+")).isEqualTo(1)
        val next = LocalAdvert(hintOf(9), mh(1))
        r.transport.start(next, setOf(hint, next.hint), DutyMode.LOW_POWER_ADVERTISE)
        assertThat(r.backend.count("adv+")).isEqualTo(2)
        assertThat(r.backend.count("adv-")).isEqualTo(1)
        assertThat(r.backend.advertisedInfo).isEqualTo(EndpointInfo(next.hint.bytes, next.memberHint).encode())
    }

    @Test fun fullModeAdvertisesAtFullPowerAndDiscoversContinuously() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        advanceTimeBy(29_000); runCurrent()
        assertThat(r.backend.advertisedLowPower).isFalse()
        assertThat(r.backend.count("disc+")).isEqualTo(1)
        assertThat(r.backend.count("disc-")).isEqualTo(0)
    }

    /**
     * G-1: Nearby re-used a joiner's cached endpoint id for its join advert and did not report the changed info to an inviter
     * that was already discovering, for over 5 minutes. FULL mode restarts discovery (30 s, then backing off to 2 min), and at
     * once when the accepted hints change; a repeated start in FULL mode does not reset the cycle.
     */
    @Test fun fullModeRestartsDiscoverySoAChangedAdvertIsSeen() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        runCurrent()
        advanceTimeBy(20_000); runCurrent()
        r.transport.start(local, setOf(hint), DutyMode.FULL) // same hints: no restart, same cycle
        advanceTimeBy(10_001); runCurrent()
        val restarts = r.backend.timeline.filter { it.first == "disc+" }.map { it.second }
        assertThat(restarts).containsExactly(0L, 30_000L).inOrder()
        advanceTimeBy(45_000 + 67_500 + 101_250 + 120_000); runCurrent()
        assertThat(r.backend.timeline.filter { it.first == "disc+" }.map { it.second })
            .containsExactly(0L, 30_000L, 75_000L, 142_500L, 243_750L, 363_750L).inOrder()
        // every restart stops discovery first
        assertThat(r.backend.count("disc-")).isEqualTo(5)

        // The joiner's advert (same endpoint id) is dropped while its join hint is not accepted yet ...
        val join = hintOf(7)
        r.backend.listener!!.onEndpointFound("KORQ", infoOf(join, 2))
        assertThat(r.drain().filterIsInstance<TransportEvent.PeerFound>()).isEmpty()
        // ... the invite opens (new hints): discovery starts over at once, and the re-report is announced
        val before = r.backend.count("disc+")
        r.transport.start(local, setOf(hint, join), DutyMode.FULL)
        assertThat(r.backend.count("disc+")).isEqualTo(before + 1)
        r.backend.listener!!.onEndpointFound("KORQ", infoOf(join, 2))
        assertThat(r.drain().filterIsInstance<TransportEvent.PeerFound>().map { it.peer.id }).containsExactly("KORQ")
    }

    @Test fun dutyDiscoveryIsEightSecondsOnTwentyTwoOff() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.DISCOVER_DUTY)
        runCurrent(); advanceTimeBy(61_000); runCurrent()
        assertThat(r.backend.timeline.filter { it.first == "disc+" }.map { it.second }.take(3)).containsExactly(0L, 30_000L, 60_000L).inOrder()
        assertThat(r.backend.timeline.filter { it.first == "disc-" }.map { it.second }.take(2)).containsExactly(8_000L, 38_000L).inOrder()
    }

    @Test fun burstDiscoveryIsEightSecondsOnSevenOff() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.DISCOVER_BURST)
        runCurrent(); advanceTimeBy(31_000); runCurrent()
        assertThat(r.backend.timeline.filter { it.first == "disc+" }.map { it.second }.take(3)).containsExactly(0L, 15_000L, 30_000L).inOrder()
    }

    @Test fun idleStopsRadiosButKeepsLinks() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        val link = r.connectEndpoint("e1", 2)
        r.transport.setDutyMode(DutyMode.IDLE)
        assertThat(r.backend.count("adv-")).isEqualTo(1)
        assertThat(r.backend.count("disc-")).isEqualTo(1)
        assertThat(r.transport.send(link, byteArrayOf(1))).isTrue()
        r.transport.stop(); runCurrent()
        assertThat(r.drain().filterIsInstance<TransportEvent.LinkDown>().map { it.link }).containsExactly(link)
    }

    // --- discovery filtering ---------------------------------------------------------------------------

    @Test fun onlyEndpointsWithAnAcceptedHintAreAnnounced() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        val l = r.backend.listener!!
        l.onEndpointFound("stranger", infoOf(hintOf(99), 3))
        l.onEndpointFound("otherApp", "Pixel 9".toByteArray())
        l.onEndpointFound("nullInfo", null)
        l.onEndpointFound("friend", infoOf(hint, 3))
        runCurrent()
        val found = r.drain().filterIsInstance<TransportEvent.PeerFound>()
        assertThat(found.map { it.peer.id }).containsExactly("friend")
        assertThat(found.single().peer.transport).isEqualTo(TransportId.NEARBY)
        assertThat(found.single().memberHint).isEqualTo(mh(3))
        assertThat(found.single().hint).isEqualTo(hint)
    }

    @Test fun rediscoveryBurstDoesNotFloodTheCore() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        repeat(5) { r.backend.listener!!.onEndpointFound("friend", infoOf(hint, 3)) }
        runCurrent()
        assertThat(r.drain().filterIsInstance<TransportEvent.PeerFound>()).hasSize(1)
    }

    // --- connections ----------------------------------------------------------------------------------

    @Test fun incomingConnectionFromAStrangerIsRejected() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        r.backend.listener!!.onConnectionInitiated("evil", NearbyConnectionInit(true, infoOf(hintOf(77), 5), "0000"))
        r.backend.listener!!.onConnectionInitiated("noinfo", NearbyConnectionInit(true, null, "0000"))
        r.backend.listener!!.onConnectionInitiated("alien", NearbyConnectionInit(true, "hello".toByteArray(), "0000"))
        runCurrent()
        assertThat(r.backend.rejected).containsExactly("evil", "noinfo", "alien")
        assertThat(r.backend.accepted).isEmpty()
    }

    @Test fun matchingIncomingConnectionIsAcceptedAndComesUpWithAuthDigits() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        r.backend.listener!!.onConnectionInitiated("friend", NearbyConnectionInit(true, infoOf(hint, 4), "4271"))
        runCurrent()
        assertThat(r.backend.accepted).containsExactly("friend")
        r.backend.listener!!.onConnectionResult("friend", true, 0)
        val up = r.drain().filterIsInstance<TransportEvent.LinkUp>().single()
        assertThat(up.incoming).isTrue()
        assertThat(up.authDigits).isEqualTo("4271")
        assertThat(up.peer.id).isEqualTo("friend")
    }

    /**
     * `GroupTransport.connect` contract (core/group Transport.kt), found by the core protocol review (round 1): the request must carry
     * the hint the endpoint was discovered with, which its gate accepts, not this phone's own advert. Otherwise a member that missed a
     * rekey is refused by everyone on the new key for good, and a phone in two groups never links its second group. Fails until
     * `NearbyConnectionsTransport.connect` (requestConnection at about line 250) uses the discovered endpoint's hint.
     */
    @Test fun aConnectionRequestCarriesTheHintThePeerWasDiscoveredWith() = runNb {
        val r = rig()
        val older = hintOf(40)
        r.transport.start(local, setOf(hint, older), DutyMode.FULL)       // advertises the new tag, still accepts the old one
        r.backend.listener!!.onEndpointFound("behind", infoOf(older, 4)); runCurrent()
        r.transport.connect(PeerRef(TransportId.NEARBY, "behind"))
        val sent = EndpointInfo.parse(r.backend.requestedInfo.getValue("behind"))!!
        assertThat(sent.hint.toList()).isEqualTo(older.bytes.toList())
    }

    @Test fun connectRequestsAConnectionAndOutgoingLinkComesUp() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        r.backend.listener!!.onEndpointFound("friend", infoOf(hint, 4)); runCurrent()
        r.transport.connect(PeerRef(TransportId.NEARBY, "friend"))
        assertThat(r.backend.requested).containsExactly("friend")
        r.transport.connect(PeerRef(TransportId.NEARBY, "friend")) // idempotent while pending
        assertThat(r.backend.requested).hasSize(1)
        val link = r.connectEndpoint("friend", 4)
        val up = r.backend.listener // keep reference use
        assertThat(up).isNotNull()
        assertThat(link.value).startsWith("nb:friend:")
    }

    @Test fun framesAreDeliveredOnlyForConnectedEndpoints() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        r.backend.listener!!.onBytes("nobody", byteArrayOf(1)) // payload from an endpoint we never accepted
        val link = r.connectEndpoint("friend", 4)
        r.backend.listener!!.onBytes("friend", byteArrayOf(7, 7))
        r.backend.listener!!.onBytes("friend", ByteArray(40_000)) // beyond the design's frame limit: dropped
        val frames = r.drain().filterIsInstance<TransportEvent.Frame>()
        assertThat(frames).hasSize(1)
        assertThat(frames.single().link).isEqualTo(link)
        assertThat(frames.single().bytes).isEqualTo(byteArrayOf(7, 7))
    }

    @Test fun linkCapIsFourAndExtraConnectionsAreRejected() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        repeat(4) { r.connectEndpoint("e$it", 10 + it) }
        r.backend.listener!!.onConnectionInitiated("e5", NearbyConnectionInit(true, infoOf(hint, 20), null))
        runCurrent()
        assertThat(r.backend.rejected).containsExactly("e5")
        // and dialing a fifth is refused too
        r.backend.listener!!.onEndpointFound("e6", infoOf(hint, 21)); runCurrent()
        r.transport.connect(PeerRef(TransportId.NEARBY, "e6"))
        assertThat(r.backend.requested).doesNotContain("e6")
    }

    @Test fun failedConnectionIsReannouncedAfterBackoffNotImmediately() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        r.backend.listener!!.onEndpointFound("friend", infoOf(hint, 4)); runCurrent(); r.drain()
        r.transport.connect(PeerRef(TransportId.NEARBY, "friend"))
        r.backend.listener!!.onConnectionResult("friend", false, 8004) // rejected / failed
        runCurrent()
        assertThat(r.drain().filterIsInstance<TransportEvent.PeerFound>()).isEmpty() // backoff pending
        r.transport.connect(PeerRef(TransportId.NEARBY, "friend")) // too early: gated
        assertThat(r.backend.requested).hasSize(1)
        advanceTimeBy(2_700); runCurrent()
        assertThat(r.drain().filterIsInstance<TransportEvent.PeerFound>()).hasSize(1)
        r.transport.connect(PeerRef(TransportId.NEARBY, "friend"))
        assertThat(r.backend.requested).hasSize(2)
    }

    @Test fun requestFailureAndTimeoutBothBackOff() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        r.backend.listener!!.onEndpointFound("friend", infoOf(hint, 4)); runCurrent()
        r.backend.requestResult = NearbyResult.Failed(NearbyFailure.OTHER, 13)
        r.transport.connect(PeerRef(TransportId.NEARBY, "friend"))
        r.transport.connect(PeerRef(TransportId.NEARBY, "friend"))
        assertThat(r.backend.requested).hasSize(1)
        // a request Nearby never resolves is abandoned after 30 s
        r.backend.requestResult = NearbyResult.Ok
        advanceTimeBy(10_000)
        r.transport.connect(PeerRef(TransportId.NEARBY, "friend"))
        advanceTimeBy(31_000); runCurrent()
        assertThat(r.backend.disconnected).contains("friend")
    }

    @Test fun aStaleConnectTimerDoesNotKillALaterAttemptToTheSameEndpoint() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        r.backend.listener!!.onEndpointFound("friend", infoOf(hint, 4)); runCurrent()
        r.transport.connect(PeerRef(TransportId.NEARBY, "friend"))
        r.backend.listener!!.onConnectionInitiated("friend", NearbyConnectionInit(false, infoOf(hint, 4), "1"))
        r.backend.listener!!.onConnectionResult("friend", true, 0)       // up well within the 30 s timer
        advanceTimeBy(5_000)
        r.backend.listener!!.onDisconnected("friend")                    // dropped
        advanceTimeBy(5_000); runCurrent()                                 // reannounce after the backoff
        r.transport.connect(PeerRef(TransportId.NEARBY, "friend"))        // second attempt, still pending when the first timer fires
        assertThat(r.backend.requested).hasSize(2)
        advanceTimeBy(21_000); runCurrent()                                // 31 s after the FIRST connect()
        assertThat(r.backend.disconnected).isEmpty()
    }

    @Test fun disconnectEmitsOneLinkDownAndRediscovers() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        r.backend.listener!!.onEndpointFound("friend", infoOf(hint, 4)); runCurrent()
        val link = r.connectEndpoint("friend", 4)
        r.backend.listener!!.onDisconnected("friend")
        r.backend.listener!!.onDisconnected("friend") // duplicate callback
        val downs = r.drain().filterIsInstance<TransportEvent.LinkDown>()
        assertThat(downs.map { it.link }).containsExactly(link)
        advanceTimeBy(3_000); runCurrent()
        assertThat(r.drain().filterIsInstance<TransportEvent.PeerFound>()).hasSize(1)
        assertThat(r.transport.send(link, byteArrayOf(1))).isFalse()
    }

    @Test fun closeDisconnectsAndEmitsExactlyOneLinkDown() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        val link = r.connectEndpoint("friend", 4)
        r.transport.close(link)
        r.backend.listener!!.onDisconnected("friend")
        assertThat(r.backend.disconnected).containsExactly("friend")
        assertThat(r.drain().filterIsInstance<TransportEvent.LinkDown>()).hasSize(1)
    }

    @Test fun sendRespectsFrameLimitLinkStateAndNearbyFailure() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        val link = r.connectEndpoint("friend", 4)
        assertThat(r.transport.send(link, ByteArray(32_000))).isTrue()
        assertThat(r.transport.send(link, ByteArray(32_001))).isFalse()
        assertThat(r.transport.send(LinkId("nb:nope:1"), byteArrayOf(1))).isFalse()
        r.backend.sendResult = NearbyResult.Failed(NearbyFailure.OTHER)
        assertThat(r.transport.send(link, byteArrayOf(1))).isFalse()
        assertThat(r.transport.capabilities.maxFrameBytes).isEqualTo(32_000)
    }

    @Test fun stopEmitsLinkDownStopsRadiosAndReportsStopped() = runNb {
        val r = rig()
        r.transport.start(local, setOf(hint), DutyMode.FULL)
        val a = r.connectEndpoint("a", 4)
        val b = r.connectEndpoint("b", 5)
        r.transport.stop()
        assertThat(r.drain().filterIsInstance<TransportEvent.LinkDown>().map { it.link }).containsExactly(a, b)
        assertThat(r.backend.count("stopAll")).isEqualTo(1)
        assertThat(r.transport.status.value).isEqualTo(TransportStatus.Stopped)
    }
}
