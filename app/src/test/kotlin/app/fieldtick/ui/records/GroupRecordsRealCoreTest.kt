package app.fieldtick.ui.records

import app.fieldtick.group.FindSnapshot
import app.fieldtick.group.Group
import app.fieldtick.group.Outing
import app.fieldtick.group.Scenario
import app.fieldtick.group.SimNetwork
import app.fieldtick.group.SimNode
import app.fieldtick.importer.trip.TripGroup
import app.fieldtick.model.GeoFix
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import org.junit.Before
import org.junit.Test

/**
 * What Records shows and what a trip file carries of a group outing, with the REAL group engine on a simulated network:
 * three phones walk and mark finds, then the mapper reads a snapshot from the first phone.
 */
class GroupRecordsRealCoreTest {
    private lateinit var net: SimNetwork
    private lateinit var a: SimNode
    private lateinit var b: SimNode
    private lateinit var c: SimNode
    private lateinit var group: Group
    private lateinit var outing: Outing
    private val janaFind = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"

    /** 12 fixes 20 m apart, 10 s apart (Scenario.straight stamps every fix with the same time). */
    private fun path(lat: Double) = List(12) { i ->
        GeoFix(net.wallNow() + i * 10_000L, net.sched.currentTime + i * 10_000L, lat + i * 20.0 / 111_195.0, 14.0, 5f, speedMps = 2f)
    }

    @Before fun setUp() {
        net = SimNetwork(21)
        a = net.node("a"); b = net.node("b"); c = net.node("c")
        Scenario.linkAll(net, listOf(a, b, c))
        group = Scenario.formGroup(net, a, listOf(b, c))
        outing = Scenario.outing(net, a, group.id, listOf(b, c))
        a.walk(path(50.0), 10_000)
        b.walk(path(50.01), 10_000)
        net.advance(150_000)
        b.feed.onFind(FindSnapshot(janaFind, net.wallNow(), 50.0102, 14.0001, 5f, "Fluorite", "yellow", 12_500, 400, 3.0, 2))
        net.advance(30_000)
        net.settle(group.id)
    }

    private fun snapshot() = a.exec { a.repo.outing(outing.id).first() }

    @Test fun sessionDetailShowsPeopleTheirNumbersAndTheirFinds() {
        val ui = GroupRecordsMapper.outing(snapshot(), a.repo.groups.value)
        assertThat(ui.outingName).isEqualTo("Walk")
        assertThat(ui.groupName).isEqualTo("Test group")
        val me = ui.members.first()
        assertThat(me.isMe).isTrue()
        assertThat(me.name).isEqualTo("Alex")
        val jana = ui.members.single { it.name == "Jana" }
        assertThat(jana.isMe).isFalse()
        assertThat(jana.points).isGreaterThan(3)
        assertThat(jana.distanceM).isGreaterThan(50.0)
        assertThat(jana.maxDoseRateMicroSvH).isWithin(0.01).of(0.12)
        assertThat(jana.complete).isTrue()
        // Petr (c) walked nothing and found nothing: not listed
        assertThat(ui.members.map { it.name }).doesNotContain("Petr")
        val find = ui.finds.single()
        assertThat(find.memberName).isEqualTo("Jana")
        assertThat(find.name).isEqualTo("Fluorite")
        assertThat(find.doseRateMicroSvH).isWithin(1e-9).of(12.5)
        assertThat(find.kept).isFalse()
        assertThat(ui.incompleteMembers).isEqualTo(0)
    }

    /**
     * Out of range is not "incomplete": with every link down this phone cannot know whether a friend's track is complete, so the
     * session detail must not say "Tracks still incomplete" for a friend whose data all arrived before the links dropped.
     */
    @Test fun aFriendOutOfRangeIsNotReportedIncomplete() {
        net.cut(a, b); net.cut(a, c)
        net.advance(120_000)
        val ui = GroupRecordsMapper.outing(snapshot(), a.repo.groups.value)
        assertThat(ui.members.single { it.name == "Jana" }.complete).isTrue()
        assertThat(ui.incompleteMembers).isEqualTo(0)
        // ...and not "All tracks are complete" either: it was not checked
        assertThat(ui.syncChecked).isFalse()
    }

    /** The sync status describes the outing this phone takes part in now; an ended outing's record does not take it over. */
    @Test fun anEndedOutingDoesNotBorrowTheRunningOutingsSyncStatus() {
        for (n in listOf(a, b, c)) n.exec { n.repo.leaveOuting(outing.id) }
        net.advance(120_000)
        val next = a.exec { a.repo.startOuting(group.id, "Second") }
        net.advance(5_000)
        net.cut(a, b); net.cut(a, c)
        net.advance(120_000)
        assertThat(a.repo.syncStatus.value.members.any { !it.complete }).isTrue() // the running outing: nobody linked
        val ui = GroupRecordsMapper.outing(snapshot(), a.repo.groups.value)
        assertThat(ui.incompleteMembers).isEqualTo(0)
        assertThat(ui.syncChecked).isFalse()
        next.hashCode()
    }

    @Test fun chipCountsPeopleOfTheGroupForTheOuting() {
        val chips = GroupRecordsMapper.chips(a.repo.groups.value)
        val chip = chips.getValue(outing.id.hex)
        assertThat(chip.outingName).isEqualTo("Walk")
        assertThat(chip.people).isEqualTo(3)
    }

    @Test fun tripExportCarriesFriendsByNameWithStableSessionIds() {
        val export = GroupRecordsMapper.trip(snapshot(), a.repo.groups.value)
        assertThat(export.members.filter { it.isMe }.map { it.name }).containsExactly("Alex")
        val jana = export.members.single { it.name == "Jana" }
        assertThat(jana.points).isNotEmpty()
        assertThat(export.finds.single().uuid).isEqualTo(janaFind)
        val uuid1 = TripGroup.memberSessionUuid(export.outingId, jana.id)
        // another phone of the same outing derives the same id for the same member: a re-import dedupes
        val other = GroupRecordsMapper.trip(b.exec { b.repo.outing(outing.id).first() }, b.repo.groups.value)
        val janaOnB = other.members.single { it.name == "Jana" }
        assertThat(TripGroup.memberSessionUuid(other.outingId, janaOnB.id)).isEqualTo(uuid1)
    }
}
