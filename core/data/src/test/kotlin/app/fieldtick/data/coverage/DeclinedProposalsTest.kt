package app.fieldtick.data.coverage

import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Declined sweep proposals survive a restart (process death): the list still shows them with the original time, the one that is
 * still the outing's plan can be accepted, replaced ones are shown but cannot be accepted, and old or surplus details expire.
 */
class DeclinedProposalsTest {
    private val me = "a".repeat(32)
    private val petr = "b".repeat(32)
    private var now = 1_700_000_000_000L

    private val square = GeoPolygon(
        listOf(GeoPoint(50.0, 14.0), GeoPoint(50.001, 14.0), GeoPoint(50.001, 14.001), GeoPoint(50.0, 14.001)),
        holes = listOf(listOf(GeoPoint(50.0004, 14.0004), GeoPoint(50.0006, 14.0004), GeoPoint(50.0006, 14.0006))),
    )

    private fun plan(id: String, proposer: String? = petr) =
        GroupSweepPlan(id, square, 4, 90, 10, PlanParams("Halda $id", 40, "STRAIGHT", extra = mapOf("p" to "x".repeat(5_000))).encode(), proposer)

    /** What survives process death: the ids (preferences) and the details (a file), here as encoded bytes like the app keeps them. */
    private class Disk : ProposalMemory {
        var declined = emptyList<String>(); var stopped = emptyList<String>()
        var details: ByteArray? = null
        var detailSaves = 0
        override fun load() = declined to stopped
        override fun save(declined: List<String>, stopped: List<String>) { this.declined = declined; this.stopped = stopped }
        override fun loadDeclinedDetails() = details?.let { DeclinedProposalCodec.decode(it) } ?: emptyList()
        override fun saveDeclinedDetails(details: List<DeclinedRecord>) { this.details = DeclinedProposalCodec.encode(details); detailSaves++ }
    }

    private fun tracker(disk: Disk) = SweepProposalTracker(disk) { now }

    @Test fun aDeclinedProposalSurvivesARestartAndCanStillBeAccepted() {
        val disk = Disk()
        val t = tracker(disk)
        t.onPlan(plan("p1"), me, null)
        val declinedAt = now
        t.decline()
        now += 3_600_000

        val after = tracker(disk) // the process died; the outing's plan has not come in yet
        val listed = after.declinedList().single()
        assertThat(listed.plan).isEqualTo(plan("p1"))
        assertThat(listed.declinedAtMs).isEqualTo(declinedAt)
        // the restart does not ask again
        assertThat(after.onPlan(plan("p1"), me, null)).isEqualTo(ProposalEffect.Nothing)
        assertThat(after.declinedList().single().replaced).isFalse()
        assertThat(after.declinedList().single().declinedAtMs).isEqualTo(declinedAt) // the original time, not the restart's
        val r = after.acceptDeclined("p1", null)
        assertThat((r as AcceptResult.Adopt).plan.planId).isEqualTo("p1")
        assertThat(after.declinedList()).isEmpty()
        // accepted: gone from the disk too
        assertThat(tracker(disk).declinedList()).isEmpty()
        assertThat(disk.declined).doesNotContain("p1")
    }

    @Test fun aProposalReplacedWhileTheAppWasDeadIsListedButCannotBeAccepted() {
        val disk = Disk()
        tracker(disk).apply { onPlan(plan("p1"), me, null); decline() }
        val after = tracker(disk)
        assertThat(after.onPlan(plan("p2"), me, null)).isInstanceOf(ProposalEffect.Prompt::class.java)
        val listed = after.declinedList().single()
        assertThat(listed.plan.planId).isEqualTo("p1")
        assertThat(listed.replaced).isTrue()
        assertThat(after.acceptDeclined("p1", null)).isEqualTo(AcceptResult.NoProposal)
        assertThat(after.declinedList()).hasSize(1)
    }

    @Test fun acceptingAfterARestartWhileASweepRunsStillAsksFirst() {
        val disk = Disk()
        tracker(disk).apply { onPlan(plan("p1"), me, RunningSweep("Mine", null)); decline() }
        val after = tracker(disk)
        after.onPlan(plan("p1"), me, RunningSweep("Mine", null))
        val r = after.acceptDeclined("p1", RunningSweep("Mine", null)) as AcceptResult.NeedsConfirmation
        assertThat(r.runningName).isEqualTo("Mine")
        assertThat((after.confirmAccept() as AcceptResult.Adopt).plan.planId).isEqualTo("p1")
    }

    @Test fun detailsExpireButTheAnswerIsKept() {
        val disk = Disk()
        tracker(disk).apply { onPlan(plan("p1"), me, null); decline() }
        now += SweepProposalTracker.DETAILS_TTL_MS + 1
        val after = tracker(disk)
        assertThat(after.declinedList()).isEmpty()
        assertThat(DeclinedProposalCodec.decode(disk.details!!)).isEmpty() // cleaned up on disk
        assertThat(disk.declined).contains("p1") // still never asked again
        assertThat(after.onPlan(plan("p2"), me, null)).isInstanceOf(ProposalEffect.Prompt::class.java)
        // expiry also applies while the app keeps running
        after.decline()
        now += SweepProposalTracker.DETAILS_TTL_MS + 1
        assertThat(after.declinedList()).isEmpty()
        assertThat(DeclinedProposalCodec.decode(disk.details!!)).isEmpty()
    }

    @Test fun onlyTheNewestDetailsAreKept() {
        val disk = Disk()
        val t = tracker(disk)
        val n = SweepProposalTracker.MAX_DETAILS + 3
        for (i in 1..n) { t.onPlan(plan("p$i"), me, null); t.decline(); now += 1_000 }
        assertThat(t.declinedList().map { it.plan.planId }).containsExactlyElementsIn((n downTo 4).map { "p$it" }).inOrder()
        val after = tracker(disk)
        assertThat(after.declinedList()).hasSize(SweepProposalTracker.MAX_DETAILS)
        // the oldest are not asked again either
        assertThat(after.onPlan(plan("p1"), me, null)).isEqualTo(ProposalEffect.Nothing)
    }

    @Test fun undoRemovesTheStoredDetails() {
        val disk = Disk()
        val t = tracker(disk)
        t.onPlan(plan("p1"), me, null); t.decline()
        assertThat(DeclinedProposalCodec.decode(disk.details!!)).hasSize(1)
        assertThat(t.reopen("p1")).isTrue()
        assertThat(DeclinedProposalCodec.decode(disk.details!!)).isEmpty()
    }

    @Test fun forgettingTheDetailsEmptiesTheListAndTheDiskButKeepsTheAnswers() {
        val disk = Disk()
        val t = tracker(disk)
        t.onPlan(plan("p1"), me, null); t.decline()
        t.forgetDeclinedDetails()
        assertThat(t.declinedList()).isEmpty()
        assertThat(DeclinedProposalCodec.decode(disk.details!!)).isEmpty()
        assertThat(tracker(disk).declinedList()).isEmpty()
        // the answer stays: the plan is not offered again, and it is listed again only when the outing still shows it
        val after = tracker(disk)
        assertThat(after.onPlan(plan("p1"), me, null)).isEqualTo(ProposalEffect.Nothing)
    }

    @Test fun aMemoryWithoutDetailsKeepsTheOldBehaviour() {
        val ids = object : ProposalMemory {
            var d = emptyList<String>()
            override fun load() = d to emptyList<String>()
            override fun save(declined: List<String>, stopped: List<String>) { d = declined }
        }
        SweepProposalTracker(ids) { now }.apply { onPlan(plan("p1"), me, null); decline() }
        val after = SweepProposalTracker(ids) { now }
        assertThat(after.declinedList()).isEmpty()
        after.onPlan(plan("p1"), me, null)
        assertThat(after.declinedList().single().replaced).isFalse()
    }

    @Test fun codecRoundTripsAndRejectsJunk() {
        val list = listOf(DeclinedRecord(plan("p1"), 5), DeclinedRecord(plan("p2", proposer = null).copy(params = "n=Ž\u00e1r"), 6))
        assertThat(DeclinedProposalCodec.decode(DeclinedProposalCodec.encode(list))).isEqualTo(list)
        assertThat(DeclinedProposalCodec.decode(DeclinedProposalCodec.encode(emptyList()))).isEmpty()
        val bytes = DeclinedProposalCodec.encode(list)
        for (cut in listOf(0, 1, 5, bytes.size / 2, bytes.size - 1)) assertThat(DeclinedProposalCodec.decode(bytes.copyOf(cut))).isEmpty()
        assertThat(DeclinedProposalCodec.decode(bytes + byteArrayOf(0))).isEmpty()
        assertThat(DeclinedProposalCodec.decode(byteArrayOf(9, 0, 0, 0, 0))).isEmpty()
        assertThat(DeclinedProposalCodec.decode(byteArrayOf(1, 0x7F, 0, 0, 0))).isEmpty()
    }

    @Test fun aBrokenMemoryNeverBreaksTheTracker() {
        val broken = object : ProposalMemory {
            override fun load() = listOf("p1") to emptyList<String>()
            override fun save(declined: List<String>, stopped: List<String>) {}
            override fun loadDeclinedDetails(): List<DeclinedRecord> = throw java.io.IOException("disk")
            override fun saveDeclinedDetails(details: List<DeclinedRecord>) = throw java.io.IOException("disk")
        }
        val t = SweepProposalTracker(broken) { now }
        assertThat(t.onPlan(plan("p1"), me, null)).isEqualTo(ProposalEffect.Nothing)
        assertThat(t.declinedList()).hasSize(1)
    }
}
