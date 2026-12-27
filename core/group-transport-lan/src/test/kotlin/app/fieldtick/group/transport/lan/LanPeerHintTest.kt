package app.fieldtick.group.transport.lan

import app.fieldtick.group.DutyMode
import app.fieldtick.group.PeerRef
import app.fieldtick.group.TransportEvent
import app.fieldtick.group.TransportId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test

/**
 * The `GroupTransport.connect` contract (core/group Transport.kt): the dialer's hello carries the hint the peer was discovered with,
 * not the dialer's own advert. Found by the core protocol review (round 1) once the simulator gated links like this transport: a
 * phone advertises one hint, so with its own hint in the hello
 * - a member that missed a rekey (still on the old control key) is refused by everyone on the new key, for good;
 * - a phone in two groups never links its second group; an inviter cannot link its group while an invite is open.
 * Fails until `LanTransport` sends the discovered hint in `LanHello` when dialling a discovered peer.
 */
class LanPeerHintTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fastConfig = LanConfig(keepaliveMs = 200, readTimeoutMs = 1_500, helloTimeoutMs = 1_000, connectTimeoutMs = 1_000)
    private val discoveryA = FakeDiscovery()
    private val a = LanTransport(fastConfig, discoveryA)
    private val b = LanTransport(fastConfig, FakeDiscovery())
    private val pa = EventProbe(a, scope)
    private val pb = EventProbe(b, scope)

    @After fun tearDown() = runBlocking { a.stop(); b.stop(); scope.cancel() }

    @Test fun aDialerOnANewerKeyLinksToAPeerStillAdvertisingTheOlderOne() = runBlocking {
        val older = hintOf(1); val newer = hintOf(40)
        a.start(advert(newer, 1), setOf(newer, older), DutyMode.FULL)   // rekeyed: advertises the new tag, still accepts the old
        b.start(advert(older, 2), setOf(older), DutyMode.FULL)          // missed the KeyUpdate: knows only the old tag
        discoveryA.hear(LanPeerAd("127.0.0.1", b.listeningPort, older, byteArrayOf(0, 0, 0, 2)))
        val found = pa.next<TransportEvent.PeerFound>()
        assertThat(found.hint).isEqualTo(older)
        a.connect(PeerRef(TransportId.LAN, found.peer.id, found.peer.label))
        pa.next<TransportEvent.LinkUp>()
        pb.next<TransportEvent.LinkUp>()
        Unit
    }
}
