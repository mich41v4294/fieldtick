package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.sync.withLock
import org.junit.Test

/**
 * A member admitted after a control-key rotation and promoted later must be able to act as an organizer (group-decisions). It holds the
 * control events from before the rotation only as rows it cannot read; its declared causal past (`seen`, 16.2) used to count only the
 * rows it could read, so it stopped before them, its promotion was outside that past, and every phone judged its demotions and
 * removals invalid (its own included).
 */
class OrganizerAfterRotationTest {
    private class W(val net: SimNetwork, val a: SimNode, val b: SimNode, val c: SimNode, val d: SimNode, val g: GroupId)

    /** A (creator) with B and C; A rotates the control key; D joins after the rotation (it cannot read the earlier control events). */
    private fun world(seed: Long): W {
        val net = SimNetwork(seed)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c)).id
        for (n in listOf(a, b, c)) n.repo.setControlSyncWanted(true)
        check(net.settle(g))
        a.exec { a.repo.rekey(g) }
        check(net.settle(g))
        val d = net.node("D")
        for (x in listOf(a, b, c)) net.link(d, x)
        Scenario.profile(d, "Dana")
        check(Scenario.join(net, a, d, g, history = HistoryShare.None))
        d.repo.setControlSyncWanted(true)
        // (no settle from here: D holds the control events from before the rotation as unreadable rows, the others hold them live)
        check(net.until(600_000) { unreadable(d, g).isNotEmpty() && d.members(g).count { it.state == MemberState.ACTIVE } == 4 })
        net.advance(60_000)
        return W(net, a, b, c, d, g)
    }

    private fun unreadable(n: SimNode, g: GroupId) = n.exec { n.engine.lock.withLock { n.engine.rts.getValue(g).unreadableHere.toMap() } }
    private fun organizers(n: SimNode, g: GroupId) = n.members(g).filter { it.role == Role.ORGANIZER && it.state == MemberState.ACTIVE }.map { it.id }.toSet()
    private fun state(n: SimNode, g: GroupId, of: SimNode) = n.members(g).first { it.id == of.id }.state
    private fun everywhere(w: W, nodes: List<SimNode>, what: String, cond: (SimNode) -> Boolean) = check(w.net.until(900_000) { nodes.all(cond) }) {
        "$what: " + nodes.joinToString("\n") { x -> x.name + " orgs=" + organizers(x, w.g).map { id -> w.net.nodes.first { it.id == id }.name } +
            " states=" + x.members(w.g).map { it.name + ":" + it.state } + " " + x.exec { x.engine.lock.withLock { x.engine.rts.getValue(w.g).roster.let { "pending=" + it.pendingAuthority + " authorized=" + it.authorized.size } } } }
    }

    @Test fun aMemberPromotedAfterJoiningPastARotationCanDemoteAndRemove() {
        val w = world(2201)
        val (a, b, c, d) = listOf(w.a, w.b, w.c, w.d)
        // D's declared past covers A's control log from before the rotation (rows it cannot read)
        val aPrefixOnA = a.exec { a.engine.lock.withLock { a.engine.authoritySeen(a.engine.rts.getValue(w.g)) } }.getValue(a.id)
        assertThat(d.exec { d.engine.lock.withLock { d.engine.authoritySeen(d.engine.rts.getValue(w.g)) } }[a.id] ?: 0L).isAtLeast(aPrefixOnA)
        a.exec { a.repo.promote(w.g, d.id) }
        everywhere(w, listOf(a, b, c, d), "D promoted") { x -> d.id in organizers(x, w.g) }
        d.exec { d.repo.demote(w.g, a.id) }
        everywhere(w, listOf(a, b, c, d), "A demoted by D") { x -> organizers(x, w.g) == setOf(d.id) }
        val gen0 = a.exec { a.store.keyGens(w.g, w.g.hex).max() }
        d.exec { d.repo.removeMember(w.g, c.id) }
        everywhere(w, listOf(a, b, d), "C removed by D") { x -> state(x, w.g, c) == MemberState.REVOKED }
        // the remover rotated the control key away from C
        check(w.net.until(600_000) { listOf(a, b, d).all { x -> x.exec { x.store.keyGens(w.g, w.g.hex).max() } > gen0 } })
        val gen = d.exec { d.store.keyGens(w.g, w.g.hex).max() }
        for (x in listOf(a, b)) assertWithMessage(x.name).that(x.exec { x.store.keyGens(w.g, w.g.hex) }).contains(gen)
        assertThat(c.exec { c.store.keyGens(w.g, w.g.hex) }).doesNotContain(gen)
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun theRecordSurvivesARestartBetweenThePromotionAndTheAction() {
        val w = world(2202)
        val (a, b, c, d) = listOf(w.a, w.b, w.c, w.d)
        a.exec { a.repo.promote(w.g, d.id) }
        everywhere(w, listOf(a, b, c, d), "D promoted") { x -> d.id in organizers(x, w.g) }
        val before = unreadable(d, w.g)
        d.crash(); d.restart(); d.repo.setControlSyncWanted(true)
        w.net.advance(30_000)
        assertThat(unreadable(d, w.g)).isEqualTo(before)
        d.exec { d.repo.removeMember(w.g, b.id) }
        everywhere(w, listOf(a, c, d), "B removed by D after its restart") { x -> state(x, w.g, b) == MemberState.REVOKED }
        assertThat(w.net.errors).isEmpty()
    }

    /** The promotion reaches D late, relayed by C while A stays out of reach; D then promotes and demotes B. */
    @Test fun aPromotionLearnedLateThroughARelayStillLetsTheMemberAct() {
        val w = world(2203)
        val (a, b, c, d) = listOf(w.a, w.b, w.c, w.d)
        w.net.partition(setOf(a, b, c), setOf(d))
        a.exec { a.repo.promote(w.g, d.id) }
        w.net.advance(120_000)
        assertThat(organizers(d, w.g)).doesNotContain(d.id)
        w.net.heal(c, d) // A and B stay cut off from D: the promotion comes through C
        everywhere(w, listOf(d), "D learns its promotion from C") { x -> d.id in organizers(x, w.g) }
        d.exec { d.repo.promote(w.g, b.id) }
        everywhere(w, listOf(a, b, c, d), "B promoted by D") { x -> b.id in organizers(x, w.g) }
        d.exec { d.repo.demote(w.g, b.id) }
        everywhere(w, listOf(a, b, c, d), "B demoted by D") { x -> b.id !in organizers(x, w.g) && d.id in organizers(x, w.g) }
        w.net.healAll()
        w.net.advance(300_000)
        for (x in listOf(a, b, c, d)) assertWithMessage(x.name).that(organizers(x, w.g)).containsExactly(a.id, d.id)
        assertThat(w.net.errors).isEmpty()
    }

    /** A row this phone could read is never recorded as unreadable here: the record holds only what came under an older generation. */
    @Test fun onlyRowsUnderAnOlderGenerationAreRecorded() {
        val w = world(2204)
        val d = w.d
        val rec = unreadable(d, w.g)
        val lowest = d.exec { d.store.keyGens(w.g, w.g.hex).min() }
        for ((m, ranges) in rec) for (r in ranges.ranges) for (seq in r) {
            val env = w.net.nodes.first { it.id == m }.store.allLive().first { it.scope == w.g.hex && it.writer == m && it.seq == seq }
            assertWithMessage("${m.hex.take(4)}#$seq").that(env.gen).isLessThan(lowest)
        }
        assertThat(d.store.allLive().none { it.scope == w.g.hex && rec[it.writer]?.contains(it.seq) == true }).isTrue()
        assertThat(w.net.errors).isEmpty()
    }
}
