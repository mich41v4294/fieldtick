package app.fieldtick.ui.group

import app.fieldtick.group.GroupFind
import app.fieldtick.group.MemberId
import app.fieldtick.group.OutingId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FriendFindPolicyTest {
    private val me = MemberId("a".repeat(32))
    private val jana = MemberId("b".repeat(32))
    private val outing = OutingId("c".repeat(32))
    private val now = 10_000_000_000L

    private fun find(uuid: String, member: MemberId = jana, ageMs: Long = 30_000, deleted: Boolean = false, offset: Long = 0) =
        GroupFind(uuid, outing, member, now - ageMs + offset, 500_000_000, 140_000_000, 50, "Rock", "", 230_000, 90, null, 1, deleted = deleted)

    private fun plan(finds: List<GroupFind>, seen: Set<String> = emptySet(), seeding: Boolean = false, offset: Long = 0) =
        FriendFindPolicy.plan(finds, me, { offset }, seen, seeding, now)

    @Test fun aFreshFriendFindGetsItsOwnNotification() {
        val p = plan(listOf(find("1")))
        assertThat(p.individual.map { it.findUuid }).containsExactly("1")
        assertThat(p.summaryCount).isEqualTo(0)
        assertThat(p.seen).containsExactly("1")
    }

    @Test fun myOwnFindsAreNeverAnnounced() {
        val p = plan(listOf(find("1", member = me)))
        assertThat(p.individual).isEmpty()
        assertThat(p.summaryCount).isEqualTo(0)
    }

    @Test fun deletedFindsAreNotAnnouncedAndAnnouncedOnesAreWithdrawn() {
        assertThat(plan(listOf(find("1", deleted = true))).individual).isEmpty()
        val p = plan(listOf(find("1", deleted = true)), seen = setOf("1"))
        assertThat(p.withdrawn).containsExactly("1")
    }

    @Test fun aWithdrawnFindIsWithdrawnOnceNotOnEverySnapshot() {
        // Every fix of every member produces a new snapshot; a deleted find must not cause work (prefs write, cancel) each time.
        val first = plan(listOf(find("1", deleted = true), find("2")), seen = setOf("1", "2"))
        assertThat(first.withdrawn).containsExactly("1")
        val second = plan(listOf(find("1", deleted = true), find("2")), seen = first.seen)
        assertThat(second.isEmpty).isTrue()
        assertThat(second.seen).isEqualTo(first.seen)
    }

    @Test fun anAnnouncedFindThatLeftTheSnapshotIsWithdrawn() {
        // Both group stores drop deleted finds from the outing snapshot (observeFinds: deleted = 0), and a find made Private is a delete.
        val p = plan(listOf(find("2")), seen = setOf("1", "2"))
        assertThat(p.withdrawn).containsExactly("1")
        assertThat(p.seen).containsExactly("2")
        assertThat(p.individual).isEmpty()
    }

    @Test fun anEditedFindIsNotAnnouncedAgain() {
        val p = plan(listOf(find("1")), seen = setOf("1"))
        assertThat(p.isEmpty).isTrue()
    }

    @Test fun firstLookAtAnOutingOnlyRemembers() {
        val p = plan(listOf(find("1"), find("2", ageMs = 3_600_000)), seeding = true)
        assertThat(p.individual).isEmpty()
        assertThat(p.summaryCount).isEqualTo(0)
        assertThat(p.seen).containsExactly("1", "2")
    }

    @Test fun oldFindsArrivingAfterReconnectBecomeOneSummary() {
        val p = plan((1..5).map { find("$it", ageMs = 3_600_000L + it) }, seen = setOf("0"))
        assertThat(p.individual).isEmpty()
        assertThat(p.summaryCount).isEqualTo(5)
    }

    @Test fun aBurstIsCappedAndTheRestIsSummarised() {
        val p = plan((1..7).map { find("$it", ageMs = 1_000L * it) })
        assertThat(p.individual).hasSize(FriendFindPolicy.MAX_INDIVIDUAL)
        assertThat(p.summaryCount).isEqualTo(7 - FriendFindPolicy.MAX_INDIVIDUAL)
    }

    @Test fun theFriendsClockOffsetIsCorrectedBeforeJudgingAge() {
        // The friend's clock runs one hour behind mine (offset = peer minus mine): a find stamped an hour ago on their clock just happened.
        val behind = find("1", ageMs = 10_000, offset = -3_600_000)
        assertThat(plan(listOf(behind), offset = -3_600_000).individual).hasSize(1)
        val uncorrected = plan(listOf(behind), offset = 0)
        assertThat(uncorrected.individual).isEmpty()
        assertThat(uncorrected.summaryCount).isEqualTo(1)
    }

    @Test fun alertBudgetLimitsAudibleAlertsPerWindow() {
        val b = AlertBudget(max = 2, windowMs = 60_000)
        assertThat(b.tryAlert(0)).isTrue()
        assertThat(b.tryAlert(1_000)).isTrue()
        assertThat(b.tryAlert(2_000)).isFalse()
        assertThat(b.tryAlert(61_000)).isTrue()
    }
}
