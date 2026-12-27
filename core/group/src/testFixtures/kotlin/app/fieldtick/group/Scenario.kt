package app.fieldtick.group

import app.fieldtick.model.GeoFix
import kotlin.math.cos

/** Reusable test steps on top of [SimNetwork]. */
object Scenario {
    val COLOURS = intArrayOf(0xFFE53935.toInt(), 0xFF1E88E5.toInt(), 0xFF43A047.toInt(), 0xFFFDD835.toInt(), 0xFF8E24AA.toInt(), 0xFF00ACC1.toInt())

    fun profile(n: SimNode, name: String, colour: Int = COLOURS[n.net.nodes.indexOf(n) % COLOURS.size]) {
        n.exec { n.repo.setProfile(name, colour) }
    }

    /** [creator] makes a group and every other node joins through the real QR handshake over the simulated network. */
    fun formGroup(net: SimNetwork, creator: SimNode, others: List<SimNode>, name: String = "Test group"): Group {
        profile(creator, "Alex")
        val g = creator.exec { creator.repo.createGroup(name) }
        for ((i, o) in others.withIndex()) {
            profile(o, listOf("Jana", "Petr", "Eva", "Tomas", "Lida", "Karel")[i % 6])
            check(join(net, creator, o, g.id)) { "join of ${o.name} failed" }
        }
        return g
    }

    fun join(net: SimNetwork, inviter: SimNode, joiner: SimNode, group: GroupId, viaCode: Boolean = false, history: HistoryShare? = null): Boolean {
        val inv = inviter.exec { inviter.repo.beginInvite(group) }
        val js = joiner.exec { if (viaCode) joiner.repo.joinFromCode(inv.code) else joiner.repo.joinFromQr(inv.payload) }
        if (!net.until(120_000) { inv.state.value is InviteState.Request || js.state.value is JoinState.Failed }) { inv.close(); js.close(); net.advance(2_000); return false }
        val req = inv.state.value as? InviteState.Request ?: run { inv.close(); js.close(); net.advance(2_000); return false }
        val shown = (js.state.value as? JoinState.WaitingForApproval)?.confirmationCode
        check(shown == req.confirmationCode) { "confirmation codes differ: $shown vs ${req.confirmationCode}" }
        if (history != null) inv.approve(history) else inv.approve()
        val ok = net.until(60_000) { js.state.value is JoinState.Joined || js.state.value is JoinState.Failed }
        inv.close(); js.close()
        net.advance(2_000)
        return ok && js.state.value is JoinState.Joined
    }

    fun linkAll(net: SimNetwork, nodes: List<SimNode>, profile: LinkProfile = LinkProfile.GOOD) {
        for (i in nodes.indices) for (j in i + 1 until nodes.size) net.link(nodes[i], nodes[j], profile)
    }

    /** Starts an outing on [starter] and has everyone join it. Returns the outing. */
    fun outing(net: SimNetwork, starter: SimNode, group: GroupId, others: List<SimNode>): Outing {
        for (n in others + starter) n.repo.setControlSyncWanted(true)
        val o = starter.exec { starter.repo.startOuting(group, "Walk") }
        for (n in others) {
            // up to 10 min: at the 4-link cap a group of 6 to 8 can split into two linked parts that only merge by link rotation, after
            // a member has gone unheard for 3 min (group-r2-protocol)
            val ok = net.until(600_000) { n.exec { n.store.outings(group) }.any { it.id == o.id } }
            check(ok) { "${n.name} never learned about the outing; " + (others + starter).joinToString { x -> "${x.name}:${x.transport.mode}:${x.repo.syncStatus.value.links.map { it.state + "/" + it.peer?.hex?.take(4) }}:${x.engine.linkLog.takeLast(3)}" } }
            n.exec { n.repo.joinOuting(o.id, null) }
        }
        return o
    }

    fun straight(net: SimNetwork, startLat: Double, startLon: Double, n: Int, stepM: Double = 20.0): List<GeoFix> =
        List(n) { i -> GeoFix(net.wallNow(), net.sched.currentTime, startLat + i * stepM / 111_195.0, startLon + i * 0.0 / (111_195.0 * cos(Math.toRadians(startLat))), 5f, speedMps = 1.4f) }
}
