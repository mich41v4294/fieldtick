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
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test

/**
 * A manually dialled peer (the debug `host:port` file of the two-emulator test, developer options) is announced with
 * the hint from its hello before its link comes up. Without it the core never learns that the peer is the inviter a
 * join attempt is looking for, and a join over a manual link sat in "Looking for your friend's phone" forever.
 */
class ManualPeerAnnounceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cfg = LanConfig(keepaliveMs = 200, readTimeoutMs = 1_500, helloTimeoutMs = 1_000, connectTimeoutMs = 1_000)
    private val a = LanTransport(cfg, FakeDiscovery())
    private val b = LanTransport(cfg, FakeDiscovery())
    private val pa = EventProbe(a, scope)
    private val pb = EventProbe(b, scope)

    @After fun tearDown() = runBlocking { a.stop(); b.stop(); scope.cancel() }

    @Test fun manualDialAnnouncesThePeerWithItsHelloHintBeforeLinkUp() = runBlocking {
        val inviteHint = hintOf(7)
        a.start(advert(inviteHint, 1), setOf(inviteHint), DutyMode.FULL)
        b.start(advert(inviteHint, 2), setOf(inviteHint), DutyMode.FULL)
        val id = "127.0.0.1:${a.listeningPort}"
        b.connect(PeerRef(TransportId.LAN, id))
        val seen = withTimeout(5_000) {
            buildList {
                while (true) { val e = pb.channel.receive(); add(e); if (e is TransportEvent.LinkUp) break }
            }
        }
        val found = seen.filterIsInstance<TransportEvent.PeerFound>().single()
        assertThat(found.peer.id).isEqualTo(id)
        assertThat(found.hint).isEqualTo(inviteHint)
        assertThat(found.memberHint).isEqualTo(byteArrayOf(0, 0, 0, 1))
        assertThat(seen.indexOf(found)).isLessThan(seen.indexOfFirst { it is TransportEvent.LinkUp })
        // the accepting side was dialled, not announced: nothing to tell its core
        val atA = withTimeout(5_000) {
            buildList { while (true) { val e = pa.channel.receive(); add(e); if (e is TransportEvent.LinkUp) break } }
        }
        assertThat(atA.filterIsInstance<TransportEvent.PeerFound>()).isEmpty()
    }
}
