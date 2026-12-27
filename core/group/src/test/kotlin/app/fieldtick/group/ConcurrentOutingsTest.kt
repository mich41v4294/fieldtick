package app.fieldtick.group

import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import org.junit.Test

/**
 * The owner's question (round 2): the group splits, the organizer and another member each start an outing at about the same time in
 * different places with different people, nothing links the two parts during the outings, and later everyone meets again. Both outings
 * must end up as two separate outings, with the right data in each, on every phone: the two parts' members, a member who stayed home,
 * and a member who joined the group during the split.
 */
class ConcurrentOutingsTest {
    private class World(val net: SimNetwork, val a: SimNode, val b: SimNode, val c: SimNode, val d: SimNode, val e: SimNode, val home: SimNode, val late: SimNode, val g: GroupId) {
        val all get() = listOf(a, b, c, d, e, home, late)
    }

    private fun world(seed: Long): World {
        val net = SimNetwork(seed).apply { linkCaps = false }
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C"); val d = net.node("D"); val e = net.node("E")
        val home = net.node("H"); val late = net.node("L")
        Scenario.linkAll(net, listOf(a, b, c, d, e, home, late))
        val g = Scenario.formGroup(net, a, listOf(b, c, d, e, home)).id
        for (n in listOf(a, b, c, d, e, home)) n.repo.setControlSyncWanted(true)
        check(net.settle(g, nodesToCheck = listOf(a, b, c, d, e, home)))
        net.linkCaps = true
        return World(net, a, b, c, d, e, home, late, g)
    }

    private fun find(net: SimNetwork, n: SimNode, i: Int, name: String) =
        n.feed.onFind(FindSnapshot("c0c0c0c0-0000-0000-0000-%012d".format(i), net.wallNow(n.skewMs), 50.0, 14.0, 5f, name, "", 500, 100, 2.0, 2))

    private fun outingsOf(n: SimNode, g: GroupId) = n.exec { n.store.outings(g) }

    /** Runs the split: North (A with B and C), South (D with E); H stays home; L joins the group through A during the split. */
    private fun split(sameMomentSameName: Boolean, seed: Long, beforeSplit: (World) -> Unit = {}, duringSplit: (World) -> Unit = {}): Triple<World, Outing, Outing> {
        val w = world(seed)
        val net = w.net
        beforeSplit(w)
        net.partition(setOf(w.a, w.b, w.c, w.late), setOf(w.d, w.e), setOf(w.home))
        net.advance(60_000)
        val t0 = net.sched.currentTime
        val north = w.a.exec { w.a.repo.startOuting(w.g, if (sameMomentSameName) "Walk" else "North") }
        // the same wall-clock millisecond on D's phone as on A's
        if (sameMomentSameName) w.d.skewMs -= net.sched.currentTime - t0
        val south = w.d.exec { w.d.repo.startOuting(w.g, if (sameMomentSameName) "Walk" else "South") }
        if (sameMomentSameName) { w.d.skewMs += net.sched.currentTime - t0; assertThat(south.startMs).isEqualTo(north.startMs) }
        assertThat(south.id).isNotEqualTo(north.id)
        for ((n, o) in listOf(w.b to north, w.c to north, w.e to south)) {
            check(net.until(600_000) { outingsOf(n, w.g).any { it.id == o.id } }) { "${n.name} never learned of its outing" }
            n.exec { n.repo.joinOuting(o.id, null) }
        }
        // nobody hears of the other part's outing
        for (n in listOf(w.a, w.b, w.c)) assertThat(outingsOf(n, w.g).map { it.id }).doesNotContain(south.id)
        for (n in listOf(w.d, w.e)) assertThat(outingsOf(n, w.g).map { it.id }).doesNotContain(north.id)
        duringSplit(w)
        // L joins the group through A while the parts are apart
        Scenario.profile(w.late, "Lou")
        check(Scenario.join(net, w.a, w.late, w.g)); w.late.repo.setControlSyncWanted(true)
        // both parts walk, share finds, cover ground, raise an alarm and propose a sweep plan
        val poly = listOf(50.0 to 14.0, 50.0 to 14.01, 50.01 to 14.01)
        for ((i, n) in listOf(w.a, w.b, w.c, w.d, w.e).withIndex()) {
            n.walk(Scenario.straight(net, if (n in listOf(w.a, w.b, w.c)) 50.0 + i * 0.001 else 49.0 + i * 0.001, 14.0, 20), 15_000)
            find(net, n, i, "${n.name}-find")
            n.feed.onCoverage("wm-z21", LongArray(3) { CellCodec.encode(21, i * 10 + it, i) })
        }
        net.advance(30_000)
        w.b.feed.onAlarm(AlarmLevel.WARNING, "x", 3.0, null)
        w.e.feed.onAlarm(AlarmLevel.WARNING, "x", 4.0, null)
        w.a.exec { w.a.repo.publishSweepPlan(SweepPlan("north-plan", poly, 20, 90, 10)) }
        w.d.exec { w.d.repo.publishSweepPlan(SweepPlan("south-plan", poly, 25, 0, 8)) }
        net.advance(20 * 15_000L)
        // everyone goes home: each part leaves its outing
        for (n in listOf(w.a, w.b, w.c, w.d, w.e)) n.exec { n.repo.leaveOuting(if (n in listOf(w.a, w.b, w.c)) north.id else south.id) }
        net.advance(60_000)
        // they meet again
        net.healAll()
        for (n in w.all) n.repo.setControlSyncWanted(true)
        val settled = net.settle(w.g, maxMs = 3_600_000)
        if (!settled) throw AssertionError("did not settle: " + w.all.joinToString { n -> "${n.name}:${outingsOf(n, w.g).map { it.name + "/" + it.state }}" })
        return Triple(w, north, south)
    }

    private fun check(w: World, north: Outing, south: Outing) {
        val g = w.g
        val northTeam = listOf(w.a, w.b, w.c).map { it.id }.toSet(); val southTeam = listOf(w.d, w.e).map { it.id }.toSet()
        // 1. two outings, the same on every phone, in the same order, ended at the same time
        val reference = outingsOf(w.a, g).map { Triple(it.id, it.name, it.startMs) to (it.startedBy to it.state) }
        assertThat(reference.map { it.first.first }).containsExactly(north.id, south.id)
        val order = w.a.repo.groups.value.single().pastOutings.map { it.id }
        val ends = outingsOf(w.a, g).associate { it.id to it.endMs }
        for (n in w.all) {
            assertWithMessage(n.name).that(outingsOf(n, g).map { Triple(it.id, it.name, it.startMs) to (it.startedBy to it.state) }).containsExactlyElementsIn(reference)
            assertWithMessage(n.name).that(n.repo.groups.value.single().pastOutings.map { it.id }).isEqualTo(order)
            assertWithMessage("${n.name} end times").that(outingsOf(n, g).associate { it.id to it.endMs }).isEqualTo(ends)
            for (o in listOf(north, south)) assertWithMessage("${n.name} holds the key of ${o.name}").that(n.exec { n.store.keyGens(g, o.id.hex) }).isNotEmpty()
        }
        assertThat(outingsOf(w.a, g).single { it.id == north.id }.startedBy).isEqualTo(w.a.id)
        assertThat(outingsOf(w.a, g).single { it.id == south.id }.startedBy).isEqualTo(w.d.id)
        // 2. every phone shows the same of each outing, and nothing of one part is in the other's outing
        for (o in listOf(north, south)) {
            val team = if (o.id == north.id) northTeam else southTeam
            val views = w.all.map { it.view(g, o.id) }
            for ((i, v) in views.withIndex()) assertWithMessage("${w.all[i].name} ${o.name}").that(v.copy(members = emptyMap())).isEqualTo(views[0].copy(members = emptyMap()))
            val v = views[0]
            assertThat(v.finds.map { it.member }.toSet()).isEqualTo(team)
            assertThat(v.finds).hasSize(team.size)
            assertThat(v.tracks.keys).isEqualTo(team)
            assertThat(v.coverage.values.flatMap { it.values }.toSet()).isEqualTo(team)
            assertThat(v.sweep?.plan?.planId).isEqualTo(if (o.id == north.id) "north-plan" else "south-plan")
            for (n in w.all) {
                val alarms = n.exec { n.engine.lock.withLock { n.engine.rts.getValue(g).alarms[o.id].orEmpty() } }
                assertWithMessage("${n.name} alarms of ${o.name}").that(alarms.map { it.member }).containsExactly(if (o.id == north.id) w.b.id else w.e.id)
            }
            // participants: who took part, as every phone sees it
            for (n in w.all) assertThat(n.exec { n.engine.lock.withLock { val rt = n.engine.rts.getValue(g); team.all { m -> rt.outingLeft[o.id]?.contains(m) == true } } }).isTrue()
        }
        // 4. the member who stayed home and the one who joined during the split can read both (the late one only through a grant)
        assertThat(w.late.exec { w.late.store.keyGens(g, south.id.hex) }).containsExactly(0)
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun aSplitGroupKeepsTwoSeparateOutingsOnEveryPhone() {
        val (w, north, south) = split(sameMomentSameName = false, seed = 4_101)
        check(w, north, south)
        assertThat(north.name).isEqualTo("North"); assertThat(south.name).isEqualTo("South")
    }

    @Test fun twoOutingsStartedInTheSameMillisecondWithTheSameNameStaySeparate() {
        val (w, north, south) = split(sameMomentSameName = true, seed = 4_102)
        check(w, north, south)
    }

    /**
     * An organizer at home removes a member during an outing: its rekey writes key material into the outing's log, which used to make it
     * count as a participant, so the outing never ended when everyone on it left, and the others kept looking for the organizer.
     */
    @Test fun anOrganizerWhoRekeysFromHomeDoesNotBecomeAParticipant() {
        val net = SimNetwork(4_104)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C"); val x = net.node("X")
        Scenario.linkAll(net, listOf(a, b, c, x))
        val g = Scenario.formGroup(net, a, listOf(b, c, x)).id
        a.repo.setControlSyncWanted(true); x.repo.setControlSyncWanted(true)
        val o = Scenario.outing(net, b, g, listOf(c))
        b.walk(Scenario.straight(net, 50.0, 14.0, 40), 10_000); c.walk(Scenario.straight(net, 50.01, 14.0, 40), 10_000)
        net.advance(60_000)
        a.exec { a.repo.removeMember(g, x.id) }
        assertThat(net.until(300_000) { listOf(b, c).all { n -> n.exec { n.store.keyGens(g, o.id.hex) }.any { it ushr 16 == 1 } } }).isTrue()
        assertThat(a.store.allLive().any { it.scope == o.id.hex && it.writer == a.id }).isTrue() // the outing's KeyUpdate
        net.cut(a, b); net.cut(a, c); net.cut(x, b); net.cut(x, c)
        net.advance(300_000)
        for (n in listOf(b, c)) assertWithMessage("${n.name} duty").that(n.transport.mode).isNotIn(listOf(DutyMode.DISCOVER_DUTY, DutyMode.DISCOVER_BURST))
        for (n in listOf(b, c)) n.exec { n.repo.leaveOuting(o.id) }
        assertThat(net.until(120_000) { listOf(b, c).all { n -> outingsOf(n, g).single { it.id == o.id }.state == OutingState.ENDED } }).isTrue()
        net.healAll()
        assertThat(net.until(600_000) { outingsOf(a, g).single { it.id == o.id }.state == OutingState.ENDED }).isTrue()
        assertThat(net.errors).isEmpty()
    }

    /** (5) A member walks from one part to the other mid-outing and joins the outing there: one phone, one outing at a time. */
    /**
     * group-orgs: the owner's split with two organizers (GROUP_MODE.md 16): A organizes the north part, D (promoted before the split) the
     * south; D also promotes E while apart. Both outings stay separate and correct, and every phone ends with the same three organizers.
     */
    @Test fun twoOrganizersEachRunTheirOwnOutingWhileTheGroupIsSplit() {
        val (w, north, south) = split(false, 1_808,
            beforeSplit = { x -> x.a.exec { x.a.repo.promote(x.g, x.d.id) }; check(x.net.settle(x.g, nodesToCheck = listOf(x.a, x.b, x.c, x.d, x.e, x.home))) },
            duringSplit = { x -> x.d.exec { x.d.repo.promote(x.g, x.e.id) } })
        check(w, north, south)
        for (n in w.all) assertWithMessage(n.name).that(n.members(w.g).filter { it.role == Role.ORGANIZER }.map { it.id }.toSet()).containsExactly(w.a.id, w.d.id, w.e.id)
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun aMemberWalkingFromOnePartToTheOtherMovesToThatOuting() {
        val w = world(4_103)
        val net = w.net
        net.partition(setOf(w.a, w.b, w.c), setOf(w.d, w.e), setOf(w.home), setOf(w.late))
        net.advance(60_000)
        val north = w.a.exec { w.a.repo.startOuting(w.g, "North") }
        val south = w.d.exec { w.d.repo.startOuting(w.g, "South") }
        check(net.until(600_000) { outingsOf(w.b, w.g).any { it.id == north.id } && outingsOf(w.e, w.g).any { it.id == south.id } })
        w.b.exec { w.b.repo.joinOuting(north.id, null) }; w.c.exec { w.c.repo.joinOuting(north.id, null) }; w.e.exec { w.e.repo.joinOuting(south.id, null) }
        w.b.walk(Scenario.straight(net, 50.0, 14.0, 10), 15_000)
        net.advance(200_000)
        // B walks over: out of reach of A and C, in reach of D and E
        net.healAll(); net.partition(setOf(w.a, w.c), setOf(w.b, w.d, w.e), setOf(w.home), setOf(w.late))
        check(net.until(600_000) { outingsOf(w.b, w.g).any { it.id == south.id } }) { "B never heard of South" }
        // while B is linked to both parts the phone shows both outings running, and the one it is on as its own
        assertThat(w.b.repo.groups.value.single().runningOutings.map { it.id }).containsExactly(north.id, south.id).inOrder()
        assertThat(w.b.repo.activeOuting.value?.id).isEqualTo(north.id)
        w.b.exec { w.b.repo.joinOuting(south.id, null) }
        assertThat(w.b.repo.activeOuting.value?.id).isEqualTo(south.id)
        assertThat(outingsOf(w.b, w.g).single { it.id == north.id }.participating).isFalse()
        w.b.walk(Scenario.straight(net, 49.0, 14.0, 10), 15_000)
        net.advance(200_000)
        net.healAll()
        assertThat(net.settle(w.g, maxMs = 3_600_000, nodesToCheck = listOf(w.a, w.b, w.c, w.d, w.e, w.home))).isTrue()
        // B's positions are split between the outings by where B was: the North track ends where B left it, the rest is in South
        val northB = w.a.view(w.g, north.id).tracks.getValue(w.b.id); val southB = w.a.view(w.g, south.id).tracks.getValue(w.b.id)
        assertThat(northB.all { it.latE7 >= 500_000_000 }).isTrue()
        assertThat(southB.all { it.latE7 < 500_000_000 }).isTrue()
        assertThat(w.a.exec { w.a.engine.lock.withLock { w.a.engine.rts.getValue(w.g).outingLeft[north.id].orEmpty() } }).contains(w.b.id)
        assertThat(net.errors).isEmpty()
    }
}
