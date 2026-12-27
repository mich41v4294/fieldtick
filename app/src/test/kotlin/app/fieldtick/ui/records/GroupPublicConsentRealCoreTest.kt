package app.fieldtick.ui.records

import app.fieldtick.data.db.Find
import app.fieldtick.data.db.FindVisibility
import app.fieldtick.data.db.withVisibility
import app.fieldtick.group.Group
import app.fieldtick.group.Outing
import app.fieldtick.group.Scenario
import app.fieldtick.group.SimNetwork
import app.fieldtick.group.SimNode
import app.fieldtick.ui.group.GroupFeedSink
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import org.junit.Before
import org.junit.Test

/**
 * End to end with the REAL group engine (GROUP_MODE.md section 15): a friend's find reaches a public destination only when the
 * friend allows public sharing AND set the find itself to Public. The finds start as rows of the app's own `finds` table and go
 * through the app's mapping ([GroupFeedSink.snapshot]), the signed events, sync, the store and the share sources.
 */
class GroupPublicConsentRealCoreTest {
    private lateinit var net: SimNetwork
    private lateinit var a: SimNode
    private lateinit var jana: SimNode
    private lateinit var petr: SimNode
    private lateinit var group: Group
    private lateinit var outing: Outing

    private fun row(uuid: String, name: String, visibility: FindVisibility) =
        Find(uuid = uuid, wallMs = net.wallNow(), lat = 50.01, lon = 14.0, accuracyM = 4f, name = name, peakDoseRate = 2.0, peakCps = 300.0)
            .withVisibility(visibility)

    @Before fun setUp() {
        net = SimNetwork(77)
        a = net.node("a"); jana = net.node("b"); petr = net.node("c")
        Scenario.linkAll(net, listOf(a, jana, petr))
        group = Scenario.formGroup(net, a, listOf(jana, petr))
        outing = Scenario.outing(net, a, group.id, listOf(jana, petr))
        jana.exec { jana.repo.setAllowsPublicSharing(true) } // Petr leaves the default (off)
        jana.walk(Scenario.straight(net, 50.01, 14.0, 6), 10_000)
        petr.walk(Scenario.straight(net, 50.02, 14.0, 6), 10_000)
        net.advance(90_000)
        jana.feed.onFind(GroupFeedSink.snapshot(row(JANA_PUBLIC, "Fluorite", FindVisibility.PUBLIC)))
        jana.feed.onFind(GroupFeedSink.snapshot(row(JANA_GROUP, "Autunite", FindVisibility.GROUP)))
        jana.feed.onFind(GroupFeedSink.snapshot(row(JANA_PRIVATE, "Secret", FindVisibility.PRIVATE)))
        petr.feed.onFind(GroupFeedSink.snapshot(row(PETR_PUBLIC, "Pitchblende", FindVisibility.PUBLIC)))
        net.advance(30_000)
        assertThat(net.settle(group.id)).isTrue()
    }

    private fun shareSnapshot(): GroupShareSnapshot = a.exec { CoreGroupShareSource({ a.repo }).snapshot(outing.id.hex)!! }

    @Test fun onlyAConsentingFriendsPublicFindReachesThePublicExport() {
        val s = shareSnapshot()
        // private: everything that was shared with the group (never the Private find)
        val priv = GroupShare.export(s, publish = false, blurMeters = 0).finds.map { it.name }
        assertThat(priv).containsExactly("Jana: Fluorite", "Jana: Autunite", "Petr: Pitchblende")
        // public (Žhavá místa export): Jana's Public find only
        assertThat(GroupShare.export(s, publish = true, blurMeters = 500).finds.map { it.name }).containsExactly("Jana: Fluorite")
        // a rounded trip file (public)
        val trip = GroupShare.tripForDestination(GroupRecordsMapper.trip(a.exec { a.repo.outing(outing.id).first() }, a.repo.groups.value), publicOnly = true)
        assertThat(trip.finds.map { it.name }).containsExactly("Fluorite")
        assertThat(trip.members.single { it.name == "Jana" }.points).isNotEmpty()
        assertThat(trip.members.single { it.name == "Petr" }.points).isEmpty() // no consent: no track either
    }

    @Test fun aKeptCopyIsPublishableExactlyWhenTheFriendsFindIs() {
        val source = CoreGroupShareSource({ a.repo })
        val members = a.exec { a.repo.outing(outing.id).first() }.members
        fun key(name: String) = GroupShare.keptOrigin(outing.id.hex, members.single { it.name == name }.id.hex)
        fun allowed(label: String, uuid: String) = a.exec { GroupShare.findNotice(source, key(label), label, uuid)!!.publicAllowed }
        assertThat(allowed("Jana", JANA_PUBLIC)).isTrue()
        assertThat(allowed("Jana", JANA_GROUP)).isFalse()
        assertThat(allowed("Petr", PETR_PUBLIC)).isFalse()
        assertThat(allowed("Jana", JANA_PRIVATE)).isFalse() // never reached this phone
    }

    @Test fun turningAFindBackToGroupWithdrawsItFromPublicExportsAndPrivateWithdrawsItEverywhere() {
        jana.feed.onFindEdited(GroupFeedSink.snapshot(row(JANA_PUBLIC, "Fluorite", FindVisibility.GROUP)))
        assertThat(net.settle(group.id)).isTrue()
        assertThat(GroupShare.export(shareSnapshot(), publish = true, blurMeters = 500).finds).isEmpty()
        jana.feed.onFindEdited(GroupFeedSink.snapshot(row(JANA_GROUP, "Autunite", FindVisibility.PUBLIC)))
        jana.feed.onFindEdited(GroupFeedSink.snapshot(row(JANA_PUBLIC, "Fluorite", FindVisibility.PRIVATE)))
        assertThat(net.settle(group.id)).isTrue()
        val s = shareSnapshot()
        assertThat(GroupShare.export(s, publish = true, blurMeters = 500).finds.map { it.name }).containsExactly("Jana: Autunite")
        assertThat(GroupShare.export(s, publish = false, blurMeters = 0).finds.map { it.name }).doesNotContain("Jana: Fluorite")
        // the consent of the member still counts: Jana switches public sharing off
        jana.exec { jana.repo.setAllowsPublicSharing(false) }
        assertThat(net.settle(group.id)).isTrue()
        assertThat(GroupShare.export(shareSnapshot(), publish = true, blurMeters = 500).finds).isEmpty()
        assertThat(net.errors).isEmpty()
    }

    private companion object {
        const val JANA_PUBLIC = "11111111-1111-4111-8111-111111111111"
        const val JANA_GROUP = "22222222-2222-4222-8222-222222222222"
        const val JANA_PRIVATE = "33333333-3333-4333-8333-333333333333"
        const val PETR_PUBLIC = "44444444-4444-4444-8444-444444444444"
    }
}
