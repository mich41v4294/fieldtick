package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Random seeds 660 and 681 (group-decisions): B leaves and is invited back by C while the organizer A, cut off, rotates the control key
 * and adds P. A's Welcome lists B as gone (A had not heard of the re-admission), and the re-admission was written under a key P never
 * gets. P kept B gone for good while every other phone had it back; and when an organizer counted B gone while another phone granted it
 * every new key, the organizer rotated on every tick (681: about 2 500 key updates, never converging).
 */
class ReadmissionAfterRotationTest {
    private fun states(n: SimNode, g: GroupId) = n.members(g).associate { it.id to it.state }
    private fun controlGens(n: SimNode, g: GroupId) = n.exec { n.store.keyGens(g, g.hex) }
    private fun keyUpdates(n: SimNode, g: GroupId) = n.store.allLive().count { it.scope == g.hex && it.type == EventType.KEY_UPDATE }

    @Test fun aMemberInvitedBackWhileTheOrganizerRotatesAndAddsSomebodyIsBackEverywhereWithoutARotationStorm() {
        val net = SimNetwork(2301)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C"); val d = net.node("D")
        val all = listOf(a, b, c, d)
        Scenario.linkAll(net, all)
        val g = Scenario.formGroup(net, a, listOf(b, c, d)).id
        for (n in all) n.repo.setControlSyncWanted(true)
        check(net.settle(g))
        // B leaves; A rotates the control key away from it
        b.exec { b.repo.leaveGroup(g) }
        check(net.until(900_000) { listOf(a, c, d).all { x -> states(x, g)[b.id] == MemberState.LEFT } && controlGens(c, g).max() > 0 })
        net.advance(15 * 60_000)
        // A is cut off: C invites B back, A rotates again and adds P, neither knowing what the other part did
        net.partition(setOf(a), setOf(b, c, d))
        check(Scenario.join(net, c, b, g)) { "B's rejoin through C failed" }
        b.repo.setControlSyncWanted(true)
        check(net.until(300_000) { listOf(b, c, d).all { x -> states(x, g)[b.id] == MemberState.ACTIVE } })
        a.exec { a.repo.rekey(g) }
        val p = net.node("P"); net.link(p, a)
        Scenario.profile(p, "Pia")
        check(Scenario.join(net, a, p, g, history = HistoryShare.None)) { "P's join through A failed" }
        p.repo.setControlSyncWanted(true)
        assertThat(states(p, g)[b.id]).isEqualTo(MemberState.LEFT) // all its Welcome knew
        // the parts meet
        net.healAll(); for (x in all) net.link(p, x)
        val everyone = all + p
        check(net.until(30 * 60_000L) { everyone.all { x -> states(x, g)[b.id] == MemberState.ACTIVE } && everyone.all { x -> states(x, g) == states(a, g) } }) {
            everyone.joinToString("\n") { x -> x.name + " " + states(x, g).map { (id, s) -> (net.nodes.first { it.id == id }.name) + ":" + s.name.take(3) } }
        }
        // B ends on the newest control key like everybody, and the rotations stop
        check(net.until(30 * 60_000L) { val top = controlGens(a, g).max(); everyone.all { x -> controlGens(x, g).max() == top } }) {
            everyone.joinToString { x -> x.name + "=" + controlGens(x, g) }
        }
        val before = everyone.associateWith { keyUpdates(it, g) }
        net.advance(30 * 60_000)
        for (x in everyone) assertWithMessage("key updates by ${x.name}'s count").that(keyUpdates(x, g)).isEqualTo(before.getValue(x))
        for (x in everyone) assertWithMessage(x.name).that(controlGens(x, g).max()).isEqualTo(controlGens(a, g).max())
        assertThat(net.errors).isEmpty()
    }
}
