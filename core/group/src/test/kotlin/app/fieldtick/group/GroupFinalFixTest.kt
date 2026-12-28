package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Findings of the final two-phone run (group-e2e-final, G-1 … G-11) that the core can reproduce on the simulator. */
class GroupFinalFixTest {
    private fun pair(seed: Long): Triple<SimNetwork, SimNode, SimNode> {
        val net = SimNetwork(seed).apply { strictHello = true }
        val a = net.node("A"); val b = net.node("B")
        net.link(a, b)
        Scenario.profile(a, "Alex"); Scenario.profile(b, "Jana")
        return Triple(net, a, b)
    }

    /**
     * G-2: B left with "Keep"; the leave reached A (A lists B as a former member), but B never heard that A has it (the link
     * went before A's summary came back), so B's leave was still "being handed on" for the 10-minute linger. Re-invited 3 min
     * later, B waited for approval, A approved, and only then did B refuse the Welcome as "already a member". A Welcome whose
     * roster lists me as having left proves the inviter holds my leave: the leave is finished and the join goes through.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun aLeaveTheInviterHoldsDoesNotBlockARejoinDuringTheLinger() {
        val (net, a, b) = pair(61)
        val g = a.exec { a.repo.createGroup("G") }
        assertThat(Scenario.join(net, a, b, g.id, viaCode = true)).isTrue()
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        net.advance(30_000)
        b.exec { b.repo.leaveGroup(g.id) }
        // A gets the leave; B's link goes at once, before it learns that A has it
        var waited = 0
        while (waited++ < 60_000 && a.engine.rts[g.id]?.roster?.members?.get(b.id)?.state != MemberState.LEFT) { net.sched.advanceTimeBy(1); net.sched.runCurrent() }
        assertThat(a.members(g.id).first { it.id == b.id }.state).isEqualTo(MemberState.LEFT)
        net.cut(a, b)
        // the state seen on the phone: the leave is still being handed on
        assertThat(b.repo.groups.value.first { it.group.id == g.id }.leaving).isTrue()
        net.advance(180_000)
        net.heal(a, b)
        val inv = a.exec { a.repo.beginInvite(g.id) }
        val js = b.exec { b.repo.joinFromCode(inv.code) }
        net.until(120_000) { inv.state.value is InviteState.Request || js.state.value is JoinState.Failed }
        assertThat(inv.state.value).isInstanceOf(InviteState.Request::class.java)
        inv.approve()
        net.until(60_000) { js.state.value is JoinState.Joined || js.state.value is JoinState.Failed }
        assertThat(js.state.value).isInstanceOf(JoinState.Joined::class.java)
        inv.close(); js.close()
        net.advance(60_000)
        assertThat(a.members(g.id).first { it.id == b.id }.state).isEqualTo(MemberState.ACTIVE)
        assertThat(b.repo.groups.value.first { it.group.id == g.id }.active).isTrue()
        assertThat(net.errors).isEmpty()
    }

    /** G-7: a group nobody else ever joined has nobody to hand its dissolve to: it ends at once (no 10-minute linger). */
    @Test fun dissolvingAGroupWithNoOtherMemberEndsAtOnce() {
        val net = SimNetwork(62).apply { strictHello = true }
        val a = net.node("A")
        Scenario.profile(a, "Alex")
        val g = a.exec { a.repo.createGroup("Quartz Hill") }
        a.exec { a.repo.dissolve(g.id) }
        net.advance(2_000)
        val s = a.repo.groups.value.first { it.group.id == g.id }
        assertThat(s.leaving).isFalse()
        assertThat(s.left).isTrue()
        assertThat(net.errors).isEmpty()
    }

    /** With another member the dissolve still waits until a friend holds it (unchanged). */
    @Test fun dissolvingWithAnotherMemberStillWaitsForAFriend() {
        val (net, a, b) = pair(63)
        val g = a.exec { a.repo.createGroup("G") }
        assertThat(Scenario.join(net, a, b, g.id, viaCode = true)).isTrue()
        net.cut(a, b)
        a.exec { a.repo.dissolve(g.id) }
        net.advance(2_000)
        assertThat(a.repo.groups.value.first { it.group.id == g.id }.leaving).isTrue()
        assertThat(net.errors).isEmpty()
    }

    /** G-11: a member who left before the outing ended must not see it "Running now" in Past groups for good. */
    @Test fun anOutingStillRunningWhenILeftIsEndedLocallyOnceTheLeaveIsHandedOn() {
        val (net, a, b) = pair(64)
        val g = a.exec { a.repo.createGroup("G") }
        assertThat(Scenario.join(net, a, b, g.id, viaCode = true)).isTrue()
        val o = Scenario.outing(net, a, g.id, listOf(b))
        net.advance(30_000)
        b.exec { b.repo.leaveGroup(g.id) }
        assertThat(net.until(120_000) { b.repo.groups.value.first { it.group.id == g.id }.left }).isTrue()
        val mine = b.exec { b.store.outings(g.id) }.first { it.id == o.id }
        assertThat(mine.state).isEqualTo(OutingState.ENDED)
        assertThat(mine.endMs).isNotNull()
        // the organizer's outing goes on
        assertThat(a.exec { a.store.outings(g.id) }.first { it.id == o.id }.state).isEqualTo(OutingState.ACTIVE)
        assertThat(net.errors).isEmpty()
    }

    /** G-2: an approved joiner whose phone never confirms the Welcome is reported on the inviter's screen (it used to just wait again). */
    @Test fun theInviterHearsWhenAnApprovedJoinIsNotConfirmed() {
        val (net, a, b) = pair(65)
        val g = a.exec { a.repo.createGroup("G") }
        val inv = a.exec { a.repo.beginInvite(g.id) }
        val js = b.exec { b.repo.joinFromCode(inv.code) }
        assertThat(net.until(120_000) { inv.state.value is InviteState.Request }).isTrue()
        assertThat(inv.joinNotCompleted.value).isNull()
        // the link goes right after the tap: the Welcome is never confirmed
        inv.approve(); net.cut(a, b)
        assertThat(net.until(120_000) { inv.joinNotCompleted.value != null }).isTrue()
        assertThat(inv.joinNotCompleted.value).isEqualTo("Jana")
        assertThat(inv.state.value).isEqualTo(InviteState.Waiting)
        assertThat(a.members(g.id).none { it.id == b.id && it.state == MemberState.ACTIVE }).isTrue()
        inv.close(); js.close()
        net.advance(2_000)
    }
}
