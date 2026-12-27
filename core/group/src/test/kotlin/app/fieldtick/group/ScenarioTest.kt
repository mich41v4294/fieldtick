package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ScenarioTest {
    private fun cfg() = GroupConfig()

    @Test fun twoPhonesJoinByQrShareAnOutingAndConverge() {
        val net = SimNetwork(1)
        val a = net.node("A"); val b = net.node("B")
        net.link(a, b)
        val g = Scenario.formGroup(net, a, listOf(b))
        assertThat(net.errors).isEmpty()
        assertThat(b.members(g.id).map { it.name }).containsExactly("Alex", "Jana")
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 12), 10_000)
        b.walk(Scenario.straight(net, 50.001, 14.0, 12), 10_000)
        net.advance(150_000)
        a.feed.onFind(FindSnapshot("11111111-1111-1111-1111-111111111111", net.wallNow(), 50.0, 14.0, 5f, "Fluorite", "yellow", 900, 400, 2.5, 2))
        net.advance(20_000)
        assertThat(net.settle(g.id)).isTrue()
        val trackA = b.exec { b.store.trackPoints(o.id, a.id) }
        val trackB = a.exec { a.store.trackPoints(o.id, b.id) }
        assertThat(trackA).isNotEmpty(); assertThat(trackB).isNotEmpty()
        assertThat(trackA).isEqualTo(a.exec { a.store.trackPoints(o.id, a.id) })
        assertThat(b.exec { b.store.finds(o.id) }.map { it.name }).containsExactly("Fluorite")
        assertThat(net.errors).isEmpty()
    }

    @Test fun presenceReachesTheOtherPhone() {
        val net = SimNetwork(2)
        val a = net.node("A"); val b = net.node("B")
        net.link(a, b)
        val g = Scenario.formGroup(net, a, listOf(b))
        Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 6), 5_000)
        net.advance(40_000)
        val p = b.repo.presence.value[a.id]
        assertThat(p).isNotNull()
        assertThat(p!!.lat).isWithin(0.01).of(50.0)
        assertThat(net.errors).isEmpty()
    }

    @Test fun typedCodeJoinWorksAndWrongCodeIsRefused() {
        val net = SimNetwork(3)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        net.link(a, b); net.link(a, c)
        Scenario.profile(a, "Alex"); Scenario.profile(b, "Jana"); Scenario.profile(c, "Petr")
        val g = a.exec { a.repo.createGroup("G") }
        assertThat(Scenario.join(net, a, b, g.id, viaCode = true)).isTrue()
        assertThat(b.members(g.id)).hasSize(2)
        // a wrong code never finds the inviter or fails
        val inv = a.exec { a.repo.beginInvite(g.id) }
        val wrong = if (inv.code.last() == '0') inv.code.dropLast(1) + "1" else inv.code.dropLast(1) + "0"
        val js = c.exec { c.repo.joinFromCode(wrong) }
        net.advance(60_000)
        assertThat(js.state.value).isNotInstanceOf(JoinState.Joined::class.java)
        assertThat(inv.state.value).isNotInstanceOf(InviteState.Request::class.java)
        assertThat(net.errors).isEmpty()
    }
}
