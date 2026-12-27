package app.fieldtick.ui.map

import app.fieldtick.group.CoverageBridge
import app.fieldtick.group.Group
import app.fieldtick.group.GroupRepository
import app.fieldtick.group.GroupSummary
import app.fieldtick.group.GroupId
import app.fieldtick.group.Member
import app.fieldtick.group.MemberId
import app.fieldtick.group.MemberState
import app.fieldtick.group.Outing
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingState
import app.fieldtick.group.Presence
import app.fieldtick.group.Role
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.lang.reflect.Proxy

class GroupCoverageAdapterTest {
    private fun id(c: Char) = MemberId(c.toString().repeat(32))
    private val gid = GroupId("1".repeat(32))
    private val oid = OutingId("2".repeat(32))
    private val me = id('a')
    private val now = 10_000_000L

    private fun member(m: MemberId, name: String, state: MemberState = MemberState.ACTIVE) =
        Member(m, ByteArray(65), ByteArray(65), name, 0xFF112233.toInt(), Role.MEMBER, state)

    private fun presence(m: MemberId, heard: Long) = Presence(m, 1, heard, 50.0, 14.0, 5f, null, null, null, null, heard)

    @Suppress("UNCHECKED_CAST")
    private fun fake(outing: Outing?, presence: Map<MemberId, Presence>, roster: List<Member>): GroupRepository {
        val active = MutableStateFlow(outing)
        val pres = MutableStateFlow(presence)
        val groups = MutableStateFlow(listOf(GroupSummary(Group(gid, "G", me, me, 0, 0), roster, outing)))
        val members = MutableStateFlow(roster)
        // Only what the adapter reads is answered; everything else is a bug in the test.
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GroupRepository::class.java)) { _, m, _ ->
            when {
                m.name == "getActiveOuting" -> active
                m.name == "getPresence" -> pres
                m.name == "getGroups" -> groups
                // GroupId is an inline class: the JVM name is mangled ("members-<hash>")
                m.name == "members" || m.name.startsWith("members-") -> members
                m.name == "getSweep" -> MutableStateFlow(null)
                m.name == "getCoverage" -> app.fieldtick.group.NoCoverage as CoverageBridge
                else -> error("unexpected ${m.name}")
            }
        } as GroupRepository
    }

    private fun outing(participating: Boolean) = Outing(oid, gid, "Walk", 1, null, me, 0, OutingState.ACTIVE, participating = participating)

    private fun roster(vararg m: Member) = m.toList()

    @Test fun rosterIsMeAndTheMembersHeardRecentlyNotEveryGroupMember() = runBlocking<Unit> {
        val repo = fake(
            outing(true),
            mapOf(id('b') to presence(id('b'), now - 60_000), id('c') to presence(id('c'), now - 11 * 60_000)),
            roster(member(me, "Me"), member(id('b'), "Jana"), member(id('c'), "Petr"), member(id('d'), "Never joined")),
        )
        val a = GroupCoverageAdapter(repo, CoroutineScope(Dispatchers.Unconfined)) { now }
        val ms = withTimeout(5_000) { a.members.first { it.isNotEmpty() } }
        assertThat(ms.map { it.id }).containsExactly(me, id('b'))
        assertThat(ms.first { it.isMe }.id).isEqualTo(me)
        assertThat(ms.first { it.id == id('b') }.name).isEqualTo("Jana")
    }

    @Test fun aHeardMemberTheRosterDoesNotKnowYetStillCountsAndRevokedDoesNot() = runBlocking<Unit> {
        val repo = fake(
            outing(true),
            mapOf(id('b') to presence(id('b'), now), id('c') to presence(id('c'), now)),
            roster(member(me, "Me"), member(id('c'), "Out", MemberState.REVOKED)),
        )
        val a = GroupCoverageAdapter(repo, CoroutineScope(Dispatchers.Unconfined)) { now }
        val ms = withTimeout(5_000) { a.members.first { it.isNotEmpty() } }
        assertThat(ms.map { it.id }).containsExactly(me, id('b'))
    }

    @Test fun groupModeIsOffWithoutAParticipatingOuting() = runBlocking<Unit> {
        val a = GroupCoverageAdapter(fake(outing(false), emptyMap(), roster(member(me, "Me"))), CoroutineScope(Dispatchers.Unconfined)) { now }
        assertThat(a.active.value).isNull()
        assertThat(a.members.value).isEmpty()
        val b = GroupCoverageAdapter(fake(outing(true), emptyMap(), roster(member(me, "Me"))), CoroutineScope(Dispatchers.Unconfined)) { now }
        assertThat(withTimeout(5_000) { b.active.first { it != null } }).isSameInstanceAs(b)
    }
}
