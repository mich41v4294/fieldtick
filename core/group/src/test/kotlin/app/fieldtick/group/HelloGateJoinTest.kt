package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Joining over a network that gates links on the advertised hint, as the real transports do (`SimNetwork.strictHello`).
 * Found in the two-emulator end-to-end run: a joiner with no group of its own advertised a random hint, so the
 * inviter's LAN hello check (and Nearby's endpoint-info check) refused every link and nobody could ever join.
 */
class HelloGateJoinTest {
    private fun strictPair(seed: Long): Triple<SimNetwork, SimNode, SimNode> {
        val net = SimNetwork(seed).apply { strictHello = true }
        val a = net.node("A"); val b = net.node("B")
        net.link(a, b)
        Scenario.profile(a, "Alex"); Scenario.profile(b, "Jana")
        return Triple(net, a, b)
    }

    @Test fun typedCodeJoinPassesTheHelloGate() {
        val (net, a, b) = strictPair(41)
        val g = a.exec { a.repo.createGroup("G") }
        assertThat(Scenario.join(net, a, b, g.id, viaCode = true)).isTrue()
        assertThat(b.members(g.id).map { it.name }).containsExactly("Alex", "Jana")
        assertThat(net.errors).isEmpty()
    }

    @Test fun qrJoinPassesTheHelloGate() {
        val (net, a, b) = strictPair(42)
        val g = a.exec { a.repo.createGroup("G") }
        assertThat(Scenario.join(net, a, b, g.id, viaCode = false)).isTrue()
        assertThat(net.errors).isEmpty()
    }

    @Test fun afterJoiningTheOutingSyncsThroughTheGate() {
        val (net, a, b) = strictPair(43)
        val g = a.exec { a.repo.createGroup("G") }
        assertThat(Scenario.join(net, a, b, g.id, viaCode = true)).isTrue()
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.feed.onFind(FindSnapshot("22222222-2222-2222-2222-222222222222", net.wallNow(), 50.0, 14.0, 5f, "Torbernite", "green", 900, 400, 2.5, 2))
        net.advance(20_000)
        assertThat(net.settle(g.id)).isTrue()
        assertThat(b.exec { b.store.finds(o.id) }.map { it.name }).containsExactly("Torbernite")
        assertThat(net.errors).isEmpty()
    }
}
