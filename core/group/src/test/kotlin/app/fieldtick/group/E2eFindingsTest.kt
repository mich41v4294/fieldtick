package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Behaviour seen in the two-emulator end-to-end run (group-r1-e2e), reproduced on the simulator with the real
 * transports' hello gate (`SimNetwork.strictHello`).
 */
class E2eFindingsTest {
    private fun pair(seed: Long): Triple<SimNetwork, SimNode, SimNode> {
        val net = SimNetwork(seed).apply { strictHello = true }
        val a = net.node("A"); val b = net.node("B")
        net.link(a, b)
        Scenario.profile(a, "Alex"); Scenario.profile(b, "Jana")
        return Triple(net, a, b)
    }

    /**
     * On the emulators the organizer removed a member while both Group screens were open and linked: the organizer's
     * phone listed the member under "Former members", but the removed phone kept showing itself as a member of a
     * two-person group with no hint that it had been removed (it can never sync again).
     */
    @Test fun aMemberRemovedWhileLinkedLearnsThatItWasRemoved() {
        val (net, a, b) = pair(51)
        val g = a.exec { a.repo.createGroup("G") }
        assertThat(Scenario.join(net, a, b, g.id, viaCode = true)).isTrue()
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        net.advance(60_000)
        a.exec { a.repo.removeMember(g.id, b.id) }
        net.advance(120_000)
        assertThat(a.members(g.id).first { it.id == b.id }.state).isEqualTo(MemberState.REVOKED)
        assertThat(b.members(g.id).first { it.id == b.id }.state).isEqualTo(MemberState.REVOKED)
        assertThat(net.errors).isEmpty()
    }

    /** Leaving says "To return you need a new invitation", but on the emulators the joiner then showed "Joining did not work". */
    @Test fun aMemberWhoLeftCanRejoinWithANewInvitation() {
        val (net, a, b) = pair(52)
        val g = a.exec { a.repo.createGroup("G") }
        assertThat(Scenario.join(net, a, b, g.id, viaCode = true)).isTrue()
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        net.advance(30_000)
        b.exec { b.repo.leaveGroup(g.id) }
        net.advance(120_000)
        assertThat(Scenario.join(net, a, b, g.id, viaCode = true)).isTrue()
        net.advance(60_000)
        assertThat(a.members(g.id).first { it.id == b.id }.state).isEqualTo(MemberState.ACTIVE)
        assertThat(net.errors).isEmpty()
    }

    /**
     * Re-inviting a removed member: the inviter's screen said "Ben joined the group." while its roster kept Ben under
     * "Former members" (a revocation wins over a later endorsement) and Ben's phone said "Joining did not work".
     * The inviter must not report a successful join that the roster does not honour.
     */
    @Test fun reInvitingARemovedMemberIsNotReportedAsAJoin() {
        val (net, a, b) = pair(53)
        val g = a.exec { a.repo.createGroup("G") }
        assertThat(Scenario.join(net, a, b, g.id, viaCode = true)).isTrue()
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        net.advance(30_000)
        a.exec { a.repo.removeMember(g.id, b.id) }
        net.advance(60_000)
        val inv = a.exec { a.repo.beginInvite(g.id) }
        val js = b.exec { b.repo.joinFromCode(inv.code) }
        net.until(120_000) { inv.state.value is InviteState.Request || js.state.value is JoinState.Failed }
        (inv.state.value as? InviteState.Request)?.let { inv.approve(); net.advance(30_000) }
        val reportedJoined = inv.state.value is InviteState.Approved
        val active = a.members(g.id).first { it.id == b.id }.state == MemberState.ACTIVE
        assertThat(reportedJoined && !active).isFalse()
        assertThat(net.errors).isEmpty()
    }

    /** A phone that joins after a removal must not list the removed member as active (seen: "Ben · Not heard from yet"). */
    @Test fun aLateJoinerSeesARemovedMemberAsRemoved() {
        val net = SimNetwork(54).apply { strictHello = true }
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        Scenario.profile(a, "Alex"); Scenario.profile(b, "Jana"); Scenario.profile(c, "Petr")
        val g = a.exec { a.repo.createGroup("G") }
        assertThat(Scenario.join(net, a, b, g.id, viaCode = true)).isTrue()
        a.repo.setControlSyncWanted(true)
        a.exec { a.repo.removeMember(g.id, b.id) }
        net.advance(30_000)
        assertThat(Scenario.join(net, a, c, g.id, viaCode = true)).isTrue()
        c.repo.setControlSyncWanted(true)
        net.advance(120_000)
        assertThat(c.members(g.id).firstOrNull { it.id == b.id }?.state).isNotEqualTo(MemberState.ACTIVE)
        assertThat(net.errors).isEmpty()
    }

    /**
     * Seen on the emulators: the joiner waited for approval, and two minutes after its link came up the link was closed
     * as a "join timeout" and the handshake restarted with a new confirmation code, under the inviter's eyes.
     */
    @Test fun waitingForApprovalForThreeMinutesKeepsTheSameConfirmationCode() {
        val (net, a, b) = pair(55)
        val g = a.exec { a.repo.createGroup("G") }
        val inv = a.exec { a.repo.beginInvite(g.id) }
        val js = b.exec { b.repo.joinFromCode(inv.code) }
        assertThat(net.until(120_000) { inv.state.value is InviteState.Request }).isTrue()
        val code = (inv.state.value as InviteState.Request).confirmationCode
        net.advance(180_000)
        assertThat((inv.state.value as? InviteState.Request)?.confirmationCode).isEqualTo(code)
        assertThat((js.state.value as? JoinState.WaitingForApproval)?.confirmationCode).isEqualTo(code)
        inv.approve()
        assertThat(net.until(60_000) { js.state.value is JoinState.Joined }).isTrue()
    }

    /**
     * Seen on the emulators with both transports up (Nearby works there through the emulator's virtual Bluetooth): the
     * second link to the same member was dropped as a duplicate and redialled again and again (every few seconds).
     * Over ten minutes of a settled two-transport pair, duplicate links must not keep being opened.
     */
    @Test fun twoTransportsDoNotChurnDuplicateLinks() {
        val net = SimNetwork(56).apply { strictHello = true }
        val a = net.node("A", planes = 2); val b = net.node("B", planes = 2)
        net.link(a, b)
        val g = Scenario.formGroup(net, a, listOf(b))
        Scenario.outing(net, a, g.id, listOf(b))
        net.advance(120_000)
        val since = net.wallNow()
        net.advance(600_000)
        // entries are "<engine time ms> <peer> <reason>" (the log keeps the newest 50)
        val churn = (a.engine.linkLog + b.engine.linkLog).count { "duplicate" in it && (it.substringBefore(' ').toLongOrNull() ?: 0L) >= since }
        assertThat(churn).isAtMost(2)
        assertThat(net.errors).isEmpty()
    }

    /**
     * What the emulators actually did before the late joiner came: the organizer approved the removed member's
     * re-join twice (writing new endorsements after the revocation). The late joiner then listed the removed member
     * as an active member ("Not heard from yet"), while the organizer listed them under "Former members".
     */
    @Test fun aLateJoinerAgreesWithTheOrganizerAfterARemovedMemberWasReinvited() {
        val net = SimNetwork(57).apply { strictHello = true }
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        Scenario.profile(a, "Alex"); Scenario.profile(b, "Jana"); Scenario.profile(c, "Petr")
        val g = a.exec { a.repo.createGroup("G") }
        assertThat(Scenario.join(net, a, b, g.id, viaCode = true)).isTrue()
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        net.advance(30_000)
        a.exec { a.repo.removeMember(g.id, b.id) }
        net.advance(60_000)
        Scenario.join(net, a, b, g.id, viaCode = true) // the organizer taps Add again
        net.advance(30_000)
        assertThat(Scenario.join(net, a, c, g.id, viaCode = true)).isTrue()
        c.repo.setControlSyncWanted(true)
        net.advance(120_000)
        val atOrganizer = a.members(g.id).first { it.id == b.id }.state
        // the removed member must never obtain a key generated after its removal (a member that thinks it is valid could grant one)
        val gensAtB = b.exec { b.store.keyGens(g.id, g.id.hex) }
        val gensAtA = a.exec { a.store.keyGens(g.id, g.id.hex) }
        assertThat(gensAtB.maxOrNull() ?: -1).isLessThan(gensAtA.max()) // the re-join is refused: B holds no key of the group at all
        assertThat(c.members(g.id).firstOrNull { it.id == b.id }?.state).isEqualTo(atOrganizer)
        assertThat(net.errors).isEmpty()
    }

    /**
     * The real transports carry ONE advertised hint per phone. While an invitation is open (and, with the joiner fix,
     * while a join runs) that hint is the join hint, which the other members do not accept. A link between two members
     * that drops in that window must still come back.
     */
    @Test fun membersRelinkWhileAnInvitationIsOpen() {
        val net = SimNetwork(58).apply { strictHello = true }
        val a = net.node("A"); val b = net.node("B")
        net.link(a, b)
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        net.advance(60_000)
        val inv = a.exec { a.repo.beginInvite(g.id) } // A shows the invitation (nobody comes)
        net.advance(10_000)
        net.cut(a, b); net.advance(30_000); net.heal(a, b)
        a.feed.onFind(FindSnapshot("33333333-3333-3333-3333-333333333333", net.wallNow(), 50.0, 14.0, 5f, "Autunite", "yellow", 900, 400, 2.5, 2))
        net.advance(180_000) // well inside the 10-minute invitation
        assertThat(b.exec { b.store.finds(o.id) }.map { it.name }).contains("Autunite")
        inv.close()
        assertThat(net.errors).isEmpty()
    }

    /** Removal is organizer-only; a regular member must not be able to undo it by inviting the removed person back. */
    @Test fun aRegularMemberCannotReadmitARemovedMember() {
        val net = SimNetwork(59).apply { strictHello = true }
        val org = net.node("ORG"); val b = net.node("B"); val d = net.node("D")
        Scenario.linkAll(net, listOf(org, b, d))
        val g = Scenario.formGroup(net, org, listOf(b, d))
        org.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true); d.repo.setControlSyncWanted(true)
        net.advance(30_000)
        org.exec { org.repo.removeMember(g.id, d.id) }
        net.advance(120_000)
        val inv = b.exec { b.repo.beginInvite(g.id) }
        val js = d.exec { d.repo.joinFromCode(inv.code) }
        net.until(120_000) { inv.state.value is InviteState.Request || js.state.value is JoinState.Failed }
        (inv.state.value as? InviteState.Request)?.let { inv.approve(); net.advance(60_000) }
        val newest = org.exec { org.store.keyGens(g.id, g.id.hex) }.max()
        val atD = d.exec { d.store.keyGens(g.id, g.id.hex) }
        assertThat(atD.maxOrNull() ?: -1).isLessThan(newest)
        assertThat(net.errors).isEmpty()
    }
}
