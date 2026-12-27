package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Random

class RosterFoldTest {
    private val cryptos = List(6) { JdkGroupCrypto(100L + it) }
    private val ids = cryptos.map { it.identity() }
    private val scope = "00000000000000000000000000000001"
    private fun member(i: Int, name: String = "M$i", role: Role = Role.MEMBER) =
        Member(ids[i].memberId, ids[i].signPub, ids[i].agreePub, name, 0xFF000000.toInt() + i, role, MemberState.ACTIVE)
    private fun endorse(by: Int, subj: Int, seq: Long, hlc: Long = seq) = GroupEvent.Endorsed(ids[by].memberId, seq, hlc, ids[subj].memberId, ids[subj].signPub, ids[subj].agreePub, "M$subj", 0, Role.MEMBER)
    private fun fold(events: List<GroupEvent>) = RosterFold.fold(listOf(member(0, role = Role.ORGANIZER)), ids[0].memberId, scope, events)

    @Test fun chainOfEndorsementsFromOrganizer() {
        val r = fold(listOf(endorse(0, 1, 1), endorse(1, 2, 1), endorse(2, 3, 1)))
        assertThat(r.members.keys).containsExactly(ids[0].memberId, ids[1].memberId, ids[2].memberId, ids[3].memberId)
        assertThat(r.members.getValue(ids[0].memberId).role).isEqualTo(Role.ORGANIZER)
        assertThat(r.endorsedBy[ids[3].memberId]).isEqualTo(ids[2].memberId)
    }

    @Test fun strangerEndorsementsAreIgnored() {
        val r = fold(listOf(endorse(4, 5, 1), endorse(0, 1, 1)))
        assertThat(r.members.keys).containsExactly(ids[0].memberId, ids[1].memberId)
    }

    @Test fun endorsementWithMismatchedKeysIsIgnored() {
        val e = GroupEvent.Endorsed(ids[0].memberId, 1, 1, ids[2].memberId, ids[1].signPub, ids[1].agreePub, "x", 0, Role.MEMBER)
        assertThat(fold(listOf(e)).members.keys).containsExactly(ids[0].memberId)
    }

    @Test fun revocationWinsAndCutoffLimitsTheRevokedWritersEndorsements() {
        val events = listOf(
            endorse(0, 1, 1), endorse(1, 2, 1), endorse(1, 3, 9),
            GroupEvent.Revoked(ids[0].memberId, 2, 2, ids[1].memberId, 0, mapOf(scope to 5L)),
            endorse(0, 1, 3), // re-endorsing never resurrects
        )
        val r = fold(events)
        assertThat(r.members.getValue(ids[1].memberId).state).isEqualTo(MemberState.REVOKED)
        assertThat(r.members.getValue(ids[2].memberId).state).isEqualTo(MemberState.ACTIVE) // endorsed before the cutoff
        assertThat(r.members.containsKey(ids[3].memberId)).isFalse() // after the cutoff
        assertThat(r.cutoff(ids[1].memberId, scope)).isEqualTo(5L)
        assertThat(r.cutoff(ids[1].memberId, "00000000000000000000000000000002")).isEqualTo(0L)
        assertThat(r.cutoff(ids[2].memberId, scope)).isNull()
    }

    @Test fun onlyTheOrganizerCanRevokeAndTheOrganizerCannotBeRevoked() {
        val r = fold(listOf(endorse(0, 1, 1), endorse(0, 2, 2),
            GroupEvent.Revoked(ids[1].memberId, 1, 3, ids[2].memberId, 0, emptyMap()),
            GroupEvent.Revoked(ids[0].memberId, 3, 4, ids[0].memberId, 0, emptyMap())))
        assertThat(r.members.getValue(ids[2].memberId).state).isEqualTo(MemberState.ACTIVE)
        assertThat(r.members.getValue(ids[0].memberId).state).isEqualTo(MemberState.ACTIVE)
    }

    @Test fun organizerTransferChainAndLeaveAndProfile() {
        // group-orgs: the legacy `OrganizerTransfer` (never written by any build) is ignored; roles change by `Role` events (16.2)
        val r = fold(listOf(endorse(0, 1, 1), endorse(0, 2, 2),
            GroupEvent.OrganizerTransferred(ids[0].memberId, 3, 3, ids[1].memberId),
            GroupEvent.RoleChanged(ids[0].memberId, 4, 4, ids[1].memberId, true, mapOf(ids[0].memberId to 3L)),
            GroupEvent.RoleChanged(ids[0].memberId, 5, 5, ids[0].memberId, false, mapOf(ids[0].memberId to 4L)), // hand over
            GroupEvent.RoleChanged(ids[0].memberId, 6, 6, ids[2].memberId, true, mapOf(ids[0].memberId to 5L)), // 0 is no longer organizer: invalid
            GroupEvent.MemberLeft(ids[2].memberId, 1, 7),
            GroupEvent.ProfileChanged(ids[1].memberId, 1, 8, "Renamed", 7, "v", 0),
            GroupEvent.ProfileChanged(ids[2].memberId, 2, 9, "Old", 7, "v", 0),
            GroupEvent.ProfileChanged(ids[2].memberId, 1, 10, "Older", 7, "v", 0)))
        assertThat(r.organizer).isEqualTo(ids[1].memberId)
        assertThat(r.organizers).containsExactly(ids[1].memberId)
        assertThat(r.members.getValue(ids[1].memberId).role).isEqualTo(Role.ORGANIZER)
        assertThat(r.members.getValue(ids[0].memberId).role).isEqualTo(Role.MEMBER)
        assertThat(r.members.getValue(ids[2].memberId).state).isEqualTo(MemberState.LEFT)
        assertThat(r.members.getValue(ids[1].memberId).name).isEqualTo("Renamed")
        assertThat(r.members.getValue(ids[2].memberId).name).isEqualTo("Old") // highest seq wins
    }

    @Test fun capOfEightPicksTheSameMembersForEveryArrivalOrder() {
        val many = List(10) { JdkGroupCrypto(500L + it).identity() }
        val evs = many.mapIndexed { i, id -> GroupEvent.Endorsed(ids[0].memberId, i + 1L, 100L + i, id.memberId, id.signPub, id.agreePub, "n$i", 0, Role.MEMBER) }
        val rnd = Random(5)
        val first = fold(evs).members.keys
        assertThat(first).hasSize(Limits.MAX_GROUP_MEMBERS)
        repeat(20) { assertThat(fold(evs.shuffled(rnd)).members.keys).isEqualTo(first) }
    }

    @Test fun foldIsIndependentOfArrivalOrder() {
        val events = listOf(endorse(0, 1, 1), endorse(1, 2, 1), endorse(2, 3, 1), endorse(0, 4, 2), GroupEvent.MemberLeft(ids[3].memberId, 1, 1),
            GroupEvent.Revoked(ids[0].memberId, 3, 9, ids[4].memberId, 0, mapOf(scope to 0L)), GroupEvent.ProfileChanged(ids[2].memberId, 2, 5, "P", 1, "v", 0))
        val ref = fold(events).members
        val rnd = Random(9)
        repeat(100) {
            val r = fold(events.shuffled(rnd)).members
            assertThat(r.keys).isEqualTo(ref.keys)
            for ((k, v) in ref) assertThat(r.getValue(k)).isEqualTo(v)
        }
    }
}
