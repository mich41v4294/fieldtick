package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Protocol and sync regressions found by the round-1 verification (each test failed before its fix): withdrawn and re-shared finds,
 * re-offer loops (older envelope versions, members a late joiner never knew), parked envelopes, summaries that must stay readable and
 * fit a frame, arrival-order independence of outing starts, track summaries of several outings, and phone clocks that jump.
 */
class ProtocolVerifyTest {
    private fun find(net: SimNetwork, uuid: String, name: String) =
        FindSnapshot(uuid, net.wallNow(), 50.0, 14.0, 5f, name, "", 900, 400, 2.0, 1)

    private fun uuid(i: Int) = "00000000-0000-0000-0000-" + i.toString().padStart(12, '0')

    private fun noErrors(net: SimNetwork) { if (net.errors.isNotEmpty()) throw AssertionError("sim errors: " + net.errors.take(3).joinToString("\n") { it.stackTraceToString().lines().take(14).joinToString("\n") }) }

    private fun quietBytes(net: SimNetwork, ms: Long): Long {
        var bytes = 0L
        net.inspect = { bytes += it.size }
        net.advance(ms)
        net.inspect = null
        return bytes
    }

    @Test fun aFindMadePrivateAndThenSharedAgainReappearsForFriendsAndTakesLaterEdits() {
        val net = SimNetwork(201)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        val f = find(net, uuid(1), "Pitchblende")
        fun onB() = b.exec { b.store.finds(o.id) }.singleOrNull { it.findUuid == f.uuid }
        a.feed.onFind(f)
        assertThat(net.until(60_000) { onB()?.deleted == false }).isTrue()
        a.feed.onFindEdited(f.copy(isPrivate = true, shareExplicitly = true))      // withdrawn
        assertThat(net.until(60_000) { onB()?.deleted == true }).isTrue()
        a.feed.onFindEdited(f.copy(shareExplicitly = true, publishable = true))    // the user picks Public: shared again
        assertThat(net.until(60_000) { onB()?.let { !it.deleted && it.publishable } == true }).isTrue()
        a.feed.onFindEdited(f.copy(name = "Uraninite", publishable = true))        // and later edits reach the friends too
        assertThat(net.until(60_000) { onB()?.name == "Uraninite" }).isTrue()
        net.advance(30_000)
        assertThat(a.view(g.id, o.id).finds).isEqualTo(b.view(g.id, o.id).finds)
        // one `Find` per share (two), edits stay edits
        val finds = a.store.allLive().filter { it.scope == o.id.hex && it.writer == a.id && it.type == EventType.FIND }
        assertThat(finds).hasSize(2)
        noErrors(net)
    }

    @Test fun eventsOfAMemberRemovedBeforeALateJoinerJoinedAreNotResentToItForever() {
        val net = SimNetwork(202)
        val org = net.node("ORG"); val b = net.node("B"); val d = net.node("D"); val late = net.node("L")
        Scenario.linkAll(net, listOf(org, b, d, late))
        val g = Scenario.formGroup(net, org, listOf(b, d))
        Scenario.outing(net, org, g.id, listOf(b, d))
        d.walk(Scenario.straight(net, 50.0, 14.0, 60), 12_000)     // the member who is removed later walked a long track
        net.advance(15 * 60_000)
        org.exec { org.repo.removeMember(g.id, d.id) }
        net.advance(60_000)
        Scenario.profile(late, "Late")
        assertThat(Scenario.join(net, org, late, g.id)).isTrue()
        late.repo.setControlSyncWanted(true)
        net.advance(5 * 60_000)
        // the late joiner never knew D: D's events are unreadable for it (older key), not parked and offered again every minute
        assertThat(quietBytes(net, 10 * 60_000)).isLessThan(60_000L)
        // and its sync status is not "incomplete" forever because of them
        assertThat(late.repo.syncStatus.value.members.filter { it.linked }.all { it.complete }).isTrue()
        noErrors(net)
    }

    @Test fun aPeerOnAnOlderEnvelopeVersionIsNotSentEnvelopesItCannotReadAgainAndAgain() {
        val net = SimNetwork(203)
        val old = net.node("OLD", config = GroupConfig(writeVersion = 2, readMaxVersion = 2)); val a = net.node("A")
        Scenario.linkAll(net, listOf(old, a))
        val g = Scenario.formGroup(net, old, listOf(a))
        val o = Scenario.outing(net, old, g.id, listOf(a))
        a.walk(Scenario.straight(net, 50.0, 14.0, 40), 12_000)
        old.walk(Scenario.straight(net, 50.2, 14.0, 10), 12_000)
        a.feed.onFind(find(net, uuid(3), "new build find"))
        net.advance(15 * 60_000)
        // the newer build reads the older one's (v2) events
        assertThat(a.exec { a.store.trackPoints(o.id, old.id) }).hasSize(10)
        // the older build drops v3 envelopes, as designed (14.1) ...
        assertThat(old.exec { old.store.trackPoints(o.id, a.id) }).isEmpty()
        // ... and is not sent the same backlog with every summary for as long as the link lives
        assertThat(quietBytes(net, 10 * 60_000)).isLessThan(30_000L)
        noErrors(net)
    }

    @Test fun parkedEnvelopesAreNotVerifiedAgainOnEveryTickButApplyOnceTheKeyArrives() {
        val net = SimNetwork(204)
        val org = net.node("ORG"); val b = net.node("B")
        Scenario.linkAll(net, listOf(org, b))
        val g = Scenario.formGroup(net, org, listOf(b))
        org.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        net.advance(30_000)
        net.cut(org, b)
        org.exec { org.repo.rekey(g.id) }
        org.exec { org.repo.setProfile("Alexander", 7) }                   // written under generation 1, which B does not hold yet
        val gen1 = org.store.allLive().filter { it.scope == g.id.hex && it.writer == org.id && it.type == EventType.PROFILE }.maxBy { it.seq }
        assertThat(gen1.gen ushr 16).isEqualTo(1)
        assertThat(b.exec { b.engine.ingestForTest(gen1.bytes) }).isEqualTo(GroupEngine.Ing.PARKED)
        val v0 = b.engine.power.verifies.get()
        net.advance(10 * 60_000)
        assertThat(b.engine.power.verifies.get() - v0).isLessThan(10L)
        net.heal(org, b)
        assertThat(net.until(180_000) { b.members(g.id).first { it.id == org.id }.name == "Alexander" }).isTrue()
        noErrors(net)
    }

    @Test fun summariesStayReadableWithManyWritersAndFitOneFrame() {
        val members = List(80) { i -> MemberId("%032x".format(i + 1)) }
        val many = ScopeSummary("%032x".format(1), 0, members.map { StreamSummary(it, RangeSet.of(1L..10L), 0L) })
        // more writers than a reader takes would make the whole summary unreadable, and stop all sync
        assertThat(Bodies.readSummary(Bodies.summary(listOf(many)))).isNotNull()
        // fragmented logs: 48 scopes of 64 writers with 64 ranges each are far beyond a frame; the leading scopes that fit are sent
        val frag = RangeSet.of(*Array(64) { (it * 10L + 1)..(it * 10L + 5) })
        val scopes = List(48) { s -> ScopeSummary("%032x".format(s + 1), 0, members.take(64).map { StreamSummary(it, frag, 0L) }) }
        val fitted = Bodies.fitSummary(scopes, 24_000)
        assertThat(fitted).isNotEmpty()
        assertThat(fitted.first().scope).isEqualTo(scopes.first().scope)
        val bytes = Bodies.summary(fitted)
        assertThat(bytes.size).isAtMost(if (fitted.size == 1) Int.MAX_VALUE else 24_000)
        assertThat(Bodies.readSummary(bytes)).isNotNull()
        // a normal group is not cut at all
        val normal = List(48) { s -> ScopeSummary("%032x".format(s + 1), 0, members.take(8).map { StreamSummary(it, RangeSet.of(1L..5_000L), 0L) }) }
        assertThat(Bodies.fitSummary(normal, 24_000)).hasSize(48)
    }

    @Test fun anOutingStartedByAMemberWhoLeftLaterIsKeptWhateverArrivesFirst() {
        val net = SimNetwork(205)
        val org = net.node("ORG"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(org, b, c))
        val g = Scenario.formGroup(net, org, listOf(b, c))
        for (n in listOf(org, b, c)) n.repo.setControlSyncWanted(true)
        net.advance(30_000)
        net.cut(c, org); net.cut(c, b)
        val o = b.exec { b.repo.startOuting(g.id, "B walk") }
        net.advance(10_000)
        b.exec { b.repo.leaveGroup(g.id) }
        net.advance(60_000)
        val bCtl = org.store.allLive().filter { it.scope == g.id.hex && it.writer == b.id }
        val start = bCtl.single { it.type == EventType.OUTING_START }
        val left = bCtl.filter { it.type == EventType.MEMBERSHIP }.maxBy { it.seq }
        // C hears of the leave first (relays and reordering make this ordinary), then of the outing B started before leaving
        assertThat(c.exec { c.engine.ingestForTest(left.bytes) }).isEqualTo(GroupEngine.Ing.APPLIED)
        assertThat(c.exec { c.engine.ingestForTest(start.bytes) }).isEqualTo(GroupEngine.Ing.APPLIED)
        assertThat(c.exec { c.store.outings(g.id) }.map { it.id }).contains(o.id)
        assertThat(org.exec { org.store.outings(g.id) }.map { it.id }).contains(o.id)
        noErrors(net)
    }

    @Test fun trackSummariesOfTwoOutingsAreBothShownAndRealFixesReplaceThemAfterARestart() {
        val net = SimNetwork(206)
        val a = net.node("A"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, c))
        val g = Scenario.formGroup(net, a, listOf(c))
        val o1 = Scenario.outing(net, a, g.id, listOf(c))
        net.advance(10_000)
        net.cut(a, c)
        a.walk(Scenario.straight(net, 50.0, 14.0, 6), 12_000); net.advance(90_000)
        a.exec { a.repo.leaveOuting(o1.id) }
        val o2 = a.exec { a.repo.startOuting(g.id, "Second") }
        a.walk(Scenario.straight(net, 50.1, 14.0, 6), 12_000); net.advance(90_000)
        a.exec { a.repo.leaveOuting(o2.id) }
        val mine = a.store.allLive().filter { it.writer == a.id }
        val s1 = mine.single { it.scope == o1.id.hex && it.type == EventType.TRACK_SUMMARY }
        val s2 = mine.single { it.scope == o2.id.hex && it.type == EventType.TRACK_SUMMARY }
        assertThat(s2.seq).isEqualTo(s1.seq)   // the same seq in two streams of one writer: the case that collided
        val start2 = mine.filter { it.scope == g.id.hex && it.type == EventType.OUTING_START }.maxBy { it.seq }
        val leave1 = mine.single { it.scope == o1.id.hex && it.type == EventType.OUTING_LEAVE }
        for (env in listOf(start2, s1, s2, leave1)) assertThat(c.exec { c.engine.ingestForTest(env.bytes) }).isEqualTo(GroupEngine.Ing.APPLIED)
        fun synthetic(o: OutingId) = c.exec { c.store.trackPoints(o, a.id) }.filter { it.seq < 0 }
        assertThat(synthetic(o1.id)).isNotEmpty()
        assertThat(synthetic(o2.id)).isNotEmpty()
        // C leaves the first outing too: it has ended on C. Then C restarts, and the real fixes arrive afterwards.
        c.exec { c.repo.leaveOuting(o1.id) }
        assertThat(c.exec { c.store.outings(g.id) }.single { it.id == o1.id }.state).isEqualTo(OutingState.ENDED)
        c.crash(); c.restart(); c.repo.setControlSyncWanted(true)
        net.heal(a, c)
        assertThat(net.settle(g.id, maxMs = 1_800_000)).isTrue()
        assertThat(c.exec { c.store.trackPoints(o1.id, a.id) }).isEqualTo(a.exec { a.store.trackPoints(o1.id, a.id) })
        assertThat(c.exec { c.store.trackPoints(o2.id, a.id) }).isEqualTo(a.exec { a.store.trackPoints(o2.id, a.id) })
        noErrors(net)
    }

    @Test fun aPhoneClockJumpingHoursAheadOrBackNeitherEndsTheOutingNorSilencesItsLinks() {
        val net = SimNetwork(207)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        net.advance(60_000)
        fun lost() = (a.engine.linkLog + b.engine.linkLog).count { "heartbeat lost" in it }
        val before = lost()
        b.walk(Scenario.straight(net, 50.0, 14.0, 3), 12_000)
        b.feed.onCoverage("wm-z21", longArrayOf(CellCodec.encode(21, 1, 1)))
        net.advance(60_000)
        b.skewMs += 13 * 3_600_000L        // set 13 h ahead (more than the 12 h idle auto-close)
        net.advance(3 * 60_000)
        val onB = b.exec { b.store.outings(g.id) }.single { it.id == o.id }
        assertThat(onB.state).isEqualTo(OutingState.ACTIVE)
        assertThat(onB.participating).isTrue()
        a.feed.onFind(find(net, uuid(7), "after the jump"))
        assertThat(net.until(60_000) { b.exec { b.store.finds(o.id) }.any { it.name == "after the jump" } }).isTrue()
        b.skewMs -= 26 * 3_600_000L        // and then 13 h behind
        net.advance(5 * 60_000)
        // its positions and coverage keep flowing: rate limits must not wait for the clock to catch up
        b.walk(Scenario.straight(net, 50.01, 14.0, 4), 12_000)
        b.feed.onCoverage("wm-z21", longArrayOf(CellCodec.encode(21, 2, 2)))
        assertThat(net.until(120_000) { a.exec { a.store.trackPoints(o.id, b.id) }.size >= 7 && a.exec { a.store.coverage(o.id, "wm-z21") }.size >= 2 }).isTrue()
        a.feed.onFind(find(net, uuid(8), "after the jump back"))
        assertThat(net.until(60_000) { b.exec { b.store.finds(o.id) }.any { it.name == "after the jump back" } }).isTrue()
        // the links kept their heartbeats: no session was dropped for silence
        assertThat(lost()).isEqualTo(before)
        noErrors(net)
    }

    /**
     * One phone, two groups that both want links: it can advertise only one hint. The real transports gate every link on the
     * dialer's hello / endpoint info, so the phone must present the hint it discovered the peer with (the [GroupTransport.connect]
     * contract); presenting its own advertised hint, as the transports do today, never links the second group.
     */
    @Test fun aMemberOfTwoGroupsSyncsBothWhenTheDialerPresentsThePeersHint() {
        val net = SimNetwork(208)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g1 = Scenario.formGroup(net, a, listOf(b), "First")
        val g2 = c.exec { c.repo.createGroup("Second") }
        assertThat(Scenario.join(net, c, a, g2.id)).isTrue()
        for (n in listOf(a, b, c)) n.repo.setControlSyncWanted(true)
        net.advance(60_000)
        c.exec { c.repo.setProfile("Cyril", 5) }
        b.exec { b.repo.setProfile("Bara", 6) }
        assertThat(net.until(300_000) { a.members(g2.id).any { it.name == "Cyril" } && a.members(g1.id).any { it.name == "Bara" } }).isTrue()
        noErrors(net)
    }

    /** An open invite makes the inviter advertise the join hint for up to 10 minutes; its group must keep linking meanwhile. */
    @Test fun anInviterKeepsLinkingWithItsGroupWhileTheInviteIsOpen() {
        val net = SimNetwork(209)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        net.cut(a, b)
        val inv = a.exec { a.repo.beginInvite(g.id) }
        net.advance(30_000)
        net.heal(a, b)
        b.feed.onFind(find(net, uuid(9), "during the invite"))
        assertThat(net.until(180_000) { a.exec { a.store.finds(o.id) }.any { it.name == "during the invite" } }).isTrue()
        inv.close()
        noErrors(net)
    }

    /** A catch-up batch carries the newest first: a track summary arrives in the same batch as the real fixes it stands for. */
    @Test fun aSummaryAndItsFixesInOneCatchUpBatchLeaveOnlyTheRealTrack() {
        val net = SimNetwork(210)
        val a = net.node("A"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, c))
        val g = Scenario.formGroup(net, a, listOf(c))
        val o = Scenario.outing(net, a, g.id, listOf(c))
        net.advance(10_000)
        net.cut(a, c)
        a.walk(Scenario.straight(net, 50.0, 14.0, 6), 12_000); net.advance(90_000)
        a.exec { a.repo.leaveOuting(o.id) }
        net.heal(a, c)
        assertThat(net.settle(g.id)).isTrue()
        val track = c.exec { c.store.trackPoints(o.id, a.id) }
        assertThat(track.none { it.seq < 0 }).isTrue()
        assertThat(track).isEqualTo(a.exec { a.store.trackPoints(o.id, a.id) })
        noErrors(net)
    }

    /** Dial timers (redial, blocked, the larger id's wait) must not hold a peer off for as long as a clock was set back. */
    @Test fun aClockSetBackWhileAPeerIsAwayDoesNotDelayRelinking() {
        val net = SimNetwork(211)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        net.cut(a, b)
        net.advance(30_000)
        a.skewMs -= 3_600_000L; b.skewMs -= 3_600_000L
        net.heal(a, b)
        b.feed.onFind(find(net, uuid(11), "after the heal"))
        assertThat(net.until(90_000) { a.exec { a.store.finds(o.id) }.any { it.name == "after the heal" } }).isTrue()
        noErrors(net)
    }
}
