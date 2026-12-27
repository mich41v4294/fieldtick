package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.sync.withLock
import org.junit.Test

/** Several organizers, handover and the conflict rules of GROUP_MODE.md 16 (group-orgs), on the simulator. */
class MultiOrganizerTest {
    private class W(val net: SimNetwork, val nodes: List<SimNode>, val g: GroupId) {
        operator fun get(i: Int) = nodes[i]
    }

    private fun world(seed: Long, n: Int): W {
        val net = SimNetwork(seed)
        val nodes = List(n) { net.node("N$it") }
        Scenario.linkAll(net, nodes)
        val g = Scenario.formGroup(net, nodes[0], nodes.drop(1)).id
        for (x in nodes) x.repo.setControlSyncWanted(true)
        check(net.settle(g))
        return W(net, nodes, g)
    }

    private fun organizers(n: SimNode, g: GroupId): Set<MemberId> = n.members(g).filter { it.role == Role.ORGANIZER && it.state == MemberState.ACTIVE }.map { it.id }.toSet()
    private fun controlGen(n: SimNode, g: GroupId) = n.exec { n.store.keyGens(g, g.hex).max() }
    private fun state(n: SimNode, g: GroupId, of: SimNode) = n.members(g).first { it.id == of.id }.state

    private fun settleAll(w: W, among: List<SimNode> = w.nodes) = check(w.net.settle(w.g, maxMs = 1_800_000, nodesToCheck = among)) {
        "did not settle: " + among.joinToString("\n") { n -> n.name + " gens=" + n.exec { n.store.keyGens(w.g, w.g.hex) } +
            " orgs=" + organizers(n, w.g).map { it.hex.take(4) } + " " + n.exec { n.engine.lock.withLock { n.engine.rts.getValue(w.g).let { rt -> "pending=" + rt.roster.pendingAuthority + " pku=" + rt.pendingKeyUpdates.size + " parked=" + rt.parked.size + " left=" + rt.left } } } +
            " links=" + n.repo.syncStatus.value.links.map { it.state + "/" + it.peer?.hex?.take(4) } + " log=" + n.engine.linkLog.takeLast(4) + " unsent=" + n.exec { n.engine.links?.unsentLive()?.take(5) } }
    }

    @Test fun anOrganizerPromotesAnotherAndEitherCanRemoveAMember() {
        val w = world(1601, 4)
        val (a, b, c, d) = w.nodes
        a.exec { a.repo.promote(w.g, b.id) }
        settleAll(w)
        for (n in w.nodes) assertWithMessage(n.name).that(organizers(n, w.g)).containsExactly(a.id, b.id)
        // A is not at the outing: B removes D on its own
        w.net.partition(setOf(a), setOf(b, c, d))
        b.exec { b.repo.removeMember(w.g, d.id) }
        settleAll(w, listOf(b, c))
        w.net.healAll()
        settleAll(w, listOf(a, b, c))
        for (n in listOf(a, b, c)) assertThat(state(n, w.g, d)).isEqualTo(MemberState.REVOKED)
        // the key was rotated away from D (by B, the organizer that removed it)
        assertThat(controlGen(a, w.g)).isEqualTo(controlGen(c, w.g))
        assertThat(d.exec { d.store.keyGens(w.g, w.g.hex) }).doesNotContain(controlGen(a, w.g))
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun anOrganizerCanLeaveOnceAnotherExistsAndTheOtherRotatesTheKey() {
        val w = world(1602, 3)
        val (a, b, c) = w.nodes
        // the last organizer cannot leave or step down
        assertThat(runCatching { a.exec { a.repo.leaveGroup(w.g) } }.exceptionOrNull()).isInstanceOf(LastOrganizerException::class.java)
        assertThat(runCatching { a.exec { a.repo.demote(w.g, a.id) } }.exceptionOrNull()).isInstanceOf(LastOrganizerException::class.java)
        val gen0 = controlGen(a, w.g)
        a.exec { a.repo.promote(w.g, b.id) }
        settleAll(w)
        a.exec { a.repo.leaveGroup(w.g) }
        settleAll(w, listOf(b, c))
        for (n in listOf(b, c)) {
            assertThat(state(n, w.g, a)).isEqualTo(MemberState.LEFT)
            assertThat(organizers(n, w.g)).containsExactly(b.id)
        }
        // security #14 closed: the remaining organizer rotated the control key away from the one who left
        assertThat(controlGen(b, w.g)).isGreaterThan(gen0)
        assertThat(controlGen(c, w.g)).isEqualTo(controlGen(b, w.g))
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun handOverLeavesExactlyTheNewOrganizer() {
        val w = world(1603, 3)
        val (a, b, c) = w.nodes
        a.exec { a.repo.handOver(w.g, c.id) }
        settleAll(w)
        for (n in w.nodes) assertWithMessage(n.name).that(organizers(n, w.g)).containsExactly(c.id)
        // A, now a member, can leave; C can remove and promote
        a.exec { a.repo.leaveGroup(w.g) }
        c.exec { c.repo.promote(w.g, b.id) }
        settleAll(w, listOf(b, c))
        for (n in listOf(b, c)) assertThat(organizers(n, w.g)).containsExactly(b.id, c.id)
        assertThat(runCatching { a.exec { a.repo.promote(w.g, b.id) } }.isFailure).isTrue()
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun twoOrganizersDemotingEachOtherApartEndWithOneOrganizerEverywhere() {
        val w = world(1604, 4)
        val (a, b, c, d) = w.nodes
        a.exec { a.repo.promote(w.g, b.id) }
        settleAll(w)
        w.net.partition(setOf(a, c), setOf(b, d))
        w.net.advance(60_000)
        a.exec { a.repo.demote(w.g, b.id) }
        b.exec { b.repo.demote(w.g, a.id) }
        w.net.advance(120_000)
        w.net.healAll()
        settleAll(w)
        val ref = organizers(a, w.g)
        assertThat(ref).hasSize(1)
        for (n in w.nodes) assertWithMessage(n.name).that(organizers(n, w.g)).isEqualTo(ref)
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun removalWinsOverAConcurrentPromotion() {
        val w = world(1605, 4)
        val (a, b, c, x) = w.nodes
        a.exec { a.repo.promote(w.g, b.id) }
        settleAll(w)
        w.net.partition(setOf(a, c), setOf(b, x))
        w.net.advance(60_000)
        a.exec { a.repo.removeMember(w.g, x.id) }
        b.exec { b.repo.promote(w.g, x.id) }
        w.net.advance(120_000)
        w.net.healAll()
        settleAll(w, listOf(a, b, c))
        for (n in listOf(a, b, c)) {
            assertWithMessage(n.name).that(state(n, w.g, x)).isEqualTo(MemberState.REVOKED)
            assertWithMessage(n.name).that(organizers(n, w.g)).containsExactly(a.id, b.id)
        }
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun twoOrganizersRotatingApartConvergeAndNoDepartedMemberHoldsTheKey() {
        val w = world(1606, 6)
        val (a, b, c, d, e) = w.nodes; val f = w.nodes[5]
        a.exec { a.repo.promote(w.g, b.id) }
        settleAll(w)
        w.net.partition(setOf(a, c, e), setOf(b, d, f))
        w.net.advance(60_000)
        // one member leaves in each part: each organizer rotates for the departure it saw
        e.exec { e.repo.leaveGroup(w.g) }
        f.exec { f.repo.leaveGroup(w.g) }
        w.net.advance(300_000)
        val genA = controlGen(a, w.g); val genB = controlGen(b, w.g)
        assertThat(genA).isNotEqualTo(genB) // two generations of the same epoch, one per organizer
        assertThat(genA ushr 16).isEqualTo(genB ushr 16)
        w.net.healAll()
        settleAll(w, listOf(a, b, c, d))
        val gens = listOf(a, b, c, d).map { controlGen(it, w.g) }
        assertThat(gens.toSet()).hasSize(1)
        for (gone in listOf(e, f)) assertThat(gone.exec { gone.store.keyGens(w.g, w.g.hex) }).doesNotContain(gens[0])
        // every active member can read every member's control events written meanwhile
        for (n in listOf(a, b, c, d)) for (s in listOf(a, b, c, d)) assertWithMessage("${n.name} has ${s.name}").that(state(n, w.g, s)).isEqualTo(MemberState.ACTIVE)
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun aCoOrganizerAtTheOutingRotatesItsKeyWhenSomebodyIsRemoved() {
        val w = world(1607, 4)
        val (a, b, c, d) = w.nodes
        a.exec { a.repo.promote(w.g, b.id) }
        settleAll(w)
        // A stays home; the outing runs with B, C, D
        w.net.partition(setOf(a), setOf(b, c, d))
        val o = Scenario.outing(w.net, b, w.g, listOf(c, d))
        b.exec { b.repo.removeMember(w.g, d.id) }
        w.net.advance(120_000)
        val outGen = b.exec { b.store.keyGens(w.g, o.id.hex).max() }
        assertThat(outGen).isGreaterThan(0)
        assertThat(c.exec { c.store.keyGens(w.g, o.id.hex).max() }).isEqualTo(outGen)
        assertThat(d.exec { d.store.keyGens(w.g, o.id.hex) }).doesNotContain(outGen)
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun anyOrganizerCanEndAnOutingForEveryone() {
        val w = world(1611, 4)
        val (a, b, c, d) = w.nodes
        a.exec { a.repo.promote(w.g, b.id) }
        settleAll(w)
        val o = Scenario.outing(w.net, a, w.g, listOf(c, d))
        w.net.advance(60_000)
        // B is not on the outing; C, a plain member, may not end it
        assertThat(runCatching { c.exec { c.repo.endOutingForEveryone(o.id) } }.isFailure).isTrue()
        b.exec { b.repo.endOutingForEveryone(o.id) }
        settleAll(w)
        for (n in w.nodes) assertWithMessage(n.name).that(n.exec { n.store.outings(w.g) }.single().state).isEqualTo(OutingState.ENDED)
        assertThat(a.repo.activeOuting.value).isNull()
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun aDemotedOrganizerCannotActAnyMore() {
        val w = world(1608, 3)
        val (a, b, c) = w.nodes
        a.exec { a.repo.promote(w.g, b.id) }
        settleAll(w)
        a.exec { a.repo.demote(w.g, b.id) }
        settleAll(w)
        assertThat(runCatching { b.exec { b.repo.removeMember(w.g, c.id) } }.isFailure).isTrue()
        assertThat(state(a, w.g, c)).isEqualTo(MemberState.ACTIVE)
        assertThat(organizers(c, w.g)).containsExactly(a.id)
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun anOrganizerIsDemotedBeforeItIsRemoved() {
        val w = world(1609, 3)
        val (a, b, c) = w.nodes
        a.exec { a.repo.promote(w.g, b.id) }
        settleAll(w)
        a.exec { a.repo.removeMember(w.g, b.id) }
        settleAll(w, listOf(a, c))
        for (n in listOf(a, c)) {
            assertThat(state(n, w.g, b)).isEqualTo(MemberState.REVOKED)
            assertThat(organizers(n, w.g)).containsExactly(a.id)
        }
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun aJoinerSeesEveryOrganizer() {
        val w = world(1610, 2)
        val (a, b) = w.nodes
        a.exec { a.repo.promote(w.g, b.id) }
        settleAll(w)
        val j = w.net.node("J"); w.net.link(j, a); w.net.link(j, b)
        Scenario.profile(j, "Jo")
        check(Scenario.join(w.net, b, j, w.g))
        j.repo.setControlSyncWanted(true)
        settleAll(w, listOf(a, b, j))
        assertThat(organizers(j, w.g)).containsExactly(a.id, b.id)
        // and an organizer it only knows from the Welcome may act: A removes B's invitee... no, A demotes B, J follows
        a.exec { a.repo.demote(w.g, b.id) }
        settleAll(w, listOf(a, b, j))
        assertThat(organizers(j, w.g)).containsExactly(a.id)
        assertThat(j.exec { j.engine.lock.withLock { j.engine.rts.getValue(w.g).roster.pendingAuthority } }).isEmpty()
        assertThat(w.net.errors).isEmpty()
    }
}
