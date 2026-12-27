package app.fieldtick.ui.map

import app.fieldtick.group.GroupId
import app.fieldtick.group.MemberId
import app.fieldtick.group.Outing
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingSnapshot
import app.fieldtick.group.OutingState
import app.fieldtick.group.Scenario
import app.fieldtick.group.SimNetwork
import app.fieldtick.group.SyncStatus
import app.fieldtick.group.TrackPoint
import app.fieldtick.map.GroupMapState
import app.fieldtick.ui.group.mapState
import app.fieldtick.ui.group.memberOutings
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Test

/**
 * A split group runs two outings at once (round 2, the owner's question). Presence belongs to the group, so the map of a phone on one
 * outing also shows the members on the other: they must be marked with their outing, and they must not count as sweepers of mine.
 */
class GroupMapConcurrentOutingsTest {
    private fun id(c: Char) = c.toString().repeat(32)
    private fun outing(o: Char, starter: Char, startMs: Long) = Outing(OutingId(id(o)), GroupId(id('9')), "O$o", startMs, null, MemberId(id(starter)), 0, OutingState.ACTIVE)
    private fun snap(o: Outing, tracks: Map<Char, List<Long>>) = OutingSnapshot(
        o, emptyList(), emptyMap(),
        tracks.entries.associate { (m, ts) -> MemberId(id(m)) to ts.mapIndexed { i, t -> TrackPoint(MemberId(id(m)), i.toLong(), t, 500_000_000, 140_000_000, 50) } },
        emptyList(), SyncStatus(),
    )

    @Test fun eachMemberIsOnTheOutingOfTheirNewestPointAndAStarterOnTheirOwn() {
        val north = outing('1', 'a', 1_000)
        val south = outing('2', 'd', 1_500)
        val on = memberOutings(listOf(
            snap(north, mapOf('a' to listOf(2_000L), 'b' to listOf(2_100L), 'c' to listOf(1_200L))),
            // C walked over to the south part later; E has not walked yet on either
            snap(south, mapOf('c' to listOf(3_000L))),
        ))
        assertThat(on[MemberId(id('a'))]).isEqualTo(north.id)
        assertThat(on[MemberId(id('b'))]).isEqualTo(north.id)
        assertThat(on[MemberId(id('c'))]).isEqualTo(south.id)
        assertThat(on[MemberId(id('d'))]).isEqualTo(south.id) // the starter, without a point yet
        assertThat(on).doesNotContainKey(MemberId(id('e')))
    }

    @Test fun aSplitGroupsOtherOutingIsMarkedOnTheMapAndKeptOutOfMySweep() {
        val net = SimNetwork(21)
        val a = net.node("a"); val b = net.node("b"); val d = net.node("d"); val e = net.node("e")
        Scenario.linkAll(net, listOf(a, b, d, e))
        val g = Scenario.formGroup(net, a, listOf(b, d, e))
        for (n in listOf(a, b, d, e)) n.repo.setControlSyncWanted(true)
        net.settle(g.id)
        Scenario.outing(net, a, g.id, listOf(b))
        // D starts a second outing of the same group (another place, other people); E joins that one
        val south = d.exec { d.repo.startOuting(g.id, "South") }
        check(net.until(600_000) { e.exec { e.store.outings(g.id) }.any { it.id == south.id } })
        e.exec { e.repo.joinOuting(south.id, null) }
        for ((i, n) in listOf(a, b, d, e).withIndex()) n.walk(Scenario.straight(net, 50.0 + i * 0.002, 14.0, 12), 10_000)
        net.advance(30_000)

        val state = MutableStateFlow(GroupMapState.EMPTY)
        net.scopeFor().launch { b.repo.mapState({ net.wallNow() }, { 0 }, hideAfterMin = 0).collect { state.value = it } }
        val want = setOf(a.id.hex, d.id.hex, e.id.hex)
        assertThat(net.until(180_000) { state.value.members.map { it.id }.toSet().containsAll(want) && state.value.members.count { it.outingName != null } == 2 }).isTrue()
        val byId = state.value.members.associateBy { it.id }
        assertThat(byId.getValue(a.id.hex).outingName).isNull()
        assertThat(byId.getValue(d.id.hex).outingName).isEqualTo("South")
        assertThat(byId.getValue(e.id.hex).outingName).isEqualTo("South")
        // the group's display colours: never two members in one colour
        assertThat(state.value.members.map { it.colourArgb }.toSet()).hasSize(state.value.members.size)

        // the sweep helper on B counts A and B, never D and E, who are heard but on the other outing
        val adapter = GroupCoverageAdapter(b.repo, net.scopeFor()) { net.wallNow() }
        assertThat(net.until(120_000) { adapter.members.value.map { it.id }.toSet() == setOf(a.id, b.id) }).isTrue()
    }
}
