package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** History sharing when somebody is added (GROUP_MODE.md 16.5, group-orgs): keys of the chosen window only, and nothing else synced. */
class HistorySharingTest {
    private class W(val net: SimNetwork, val a: SimNode, val b: SimNode, val g: GroupId, val old: Outing, val recent: Outing)

    private val day = 86_400_000L

    private fun find(net: SimNetwork, n: SimNode, uuid: String) =
        n.feed.onFind(FindSnapshot(uuid, net.wallNow(n.skewMs), 50.0, 14.0, 5f, "Rock", "", 500, 100, 2.0, 2))

    /** Two ended outings: one three days ago, one a few hours ago (the clocks are moved on in between, virtual time stays short). */
    private fun world(seed: Long): W {
        val net = SimNetwork(seed)
        val a = net.node("A"); val b = net.node("B")
        net.link(a, b)
        val g = Scenario.formGroup(net, a, listOf(b)).id
        val old = Scenario.outing(net, a, g, listOf(b))
        find(net, a, "0ld00000-0000-0000-0000-000000000001".replace('l', '1'))
        net.advance(60_000)
        for (n in listOf(a, b)) n.exec { n.repo.leaveOuting(old.id) }
        net.advance(60_000)
        for (n in listOf(a, b)) n.skewMs += 3 * day
        net.advance(60_000)
        val recent = Scenario.outing(net, a, g, listOf(b))
        find(net, b, "e0000000-0000-0000-0000-000000000002")
        net.advance(60_000)
        for (n in listOf(a, b)) n.exec { n.repo.leaveOuting(recent.id) }
        for (n in listOf(a, b)) n.repo.setControlSyncWanted(true)
        check(net.settle(g))
        return W(net, a, b, g, old, recent)
    }

    private fun join(w: W, history: HistoryShare, inviter: SimNode = w.a): SimNode {
        val j = w.net.node("J${w.net.nodes.size}", skewMs = w.a.skewMs)
        w.net.link(j, w.a); w.net.link(j, w.b)
        Scenario.profile(j, "Jo")
        val inv = inviter.exec { inviter.repo.beginInvite(w.g) }
        val js = j.exec { j.repo.joinFromQr(inv.payload) }
        check(w.net.until(120_000) { inv.state.value is InviteState.Request })
        inv.approve(history)
        check(w.net.until(60_000) { js.state.value is JoinState.Joined })
        inv.close(); js.close()
        j.repo.setControlSyncWanted(true)
        check(w.net.settle(w.g, maxMs = 1_200_000))
        return j
    }

    private fun outings(n: SimNode, g: GroupId) = n.exec { n.store.outings(g) }.map { it.id }.toSet()
    private fun scopeRows(n: SimNode, o: Outing) = n.store.allLive().count { it.scope == o.id.hex }

    @Test fun onlyFromNowOnGivesNoEndedOuting() {
        val w = world(1701)
        val j = join(w, HistoryShare.None)
        assertThat(outings(j, w.g)).isEmpty()
        assertThat(scopeRows(j, w.old)).isEqualTo(0)
        assertThat(scopeRows(j, w.recent)).isEqualTo(0)
        // nothing shows as missing for outings it was not given
        assertThat(j.repo.syncStatus.value.members.all { it.complete }).isTrue()
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun lastDayGivesOnlyTheRecentOutingWithItsData() {
        val w = world(1702)
        val j = join(w, HistoryShare.Days(1))
        assertThat(outings(j, w.g)).containsExactly(w.recent.id)
        assertThat(scopeRows(j, w.old)).isEqualTo(0)
        // the recent outing's data arrived and reads like on the others' phones
        assertThat(j.exec { j.store.finds(w.recent.id) }.map { it.findUuid }).isEqualTo(w.a.exec { w.a.store.finds(w.recent.id) }.map { it.findUuid })
        assertThat(j.exec { j.store.finds(w.recent.id) }).isNotEmpty()
        assertThat(j.exec { j.store.outings(w.g) }.single().state).isEqualTo(OutingState.ENDED)
        assertThat(j.repo.syncStatus.value.members.all { it.complete }).isTrue()
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun lastOutingCountsOutingsNotDays() {
        val w = world(1703)
        val j = join(w, HistoryShare.Outings(1))
        assertThat(outings(j, w.g)).containsExactly(w.recent.id)
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun everythingGivesBothOutingsAndEveryKeyGeneration() {
        val w = world(1704)
        val j = join(w, HistoryShare.All)
        assertThat(outings(j, w.g)).containsExactly(w.old.id, w.recent.id)
        for (o in listOf(w.old, w.recent)) {
            assertWithMessage(o.name).that(j.exec { j.store.keyGens(w.g, o.id.hex) }).isEqualTo(w.a.exec { w.a.store.keyGens(w.g, o.id.hex) })
            assertWithMessage(o.name).that(j.exec { j.store.finds(o.id) }.map { it.findUuid }).isEqualTo(w.a.exec { w.a.store.finds(o.id) }.map { it.findUuid })
        }
        assertThat(w.net.errors).isEmpty()
    }

    @Test fun anotherMembersGrantsStayInsideTheWindow() {
        // B is an organizer too: its automatic grants of ended outings' first keys must respect the window A chose
        val w = world(1705)
        w.a.exec { w.a.repo.promote(w.g, w.b.id) }
        check(w.net.settle(w.g))
        val j = join(w, HistoryShare.Days(1))
        w.net.advance(300_000)
        assertThat(outings(j, w.g)).containsExactly(w.recent.id)
        assertThat(j.exec { j.store.keyGens(w.g, w.old.id.hex) }).isEmpty()
        assertThat(w.net.errors).isEmpty()
    }
}
