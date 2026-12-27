package app.fieldtick.group

import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import org.junit.Test
import java.util.Random
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Seeded property tests: random topologies and schedules of walking, finds, edits, deletes, alarms, coverage, cuts,
 * heals, crashes (with a lost tail), restarts, a late joiner, leaving and one removal; then everything heals and the
 * invariants of section 9.2 must hold.
 *
 * A second random stream per seed (so the first one's schedule stays what it always was) adds: multi-way partitions held for
 * minutes to hours, envelopes re-injected out of order and twice straight into the engine (below the link layer's replay window),
 * finds withdrawn (Private) and shared again, clean restarts, and phone clocks jumping 13 h and back.
 *
 * Invariants on top of convergence: a global ledger (no committed event is lost unless every holder lost it in a crash, and no
 * (stream, seq) ever carries two different envelopes anywhere), projections equal a rebuild from the stored events, nothing stays
 * parked, and a converged network sends no event batch at all in a quiet period (no re-offer loops).
 *
 * `-Dgroup.sim.seeds=N` (count), `-Dgroup.sim.from=K` (first seed), `-Dgroup.sim.threads=T` (seeds in parallel), `-Dgroup.sim.only=S[,S2...]`.
 * `-Dgroup.sim.mixedSeeds=N` sizes the mixed-version property.
 */
class RandomSimTest {
    private val seeds = System.getProperty("group.sim.seeds")?.toIntOrNull() ?: 40
    private val from = System.getProperty("group.sim.from")?.toIntOrNull() ?: 1
    private val threads = System.getProperty("group.sim.threads")?.toIntOrNull() ?: 1
    private val mixedSeeds = System.getProperty("group.sim.mixedSeeds")?.toIntOrNull() ?: 8
    private companion object { const val LIVENESS_MS = 20L * 60 * 1000 }

    @Test fun randomSchedulesConvergeAndKeepTheSafetyInvariants() {
        val only = System.getProperty("group.sim.only")?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.takeIf { it.isNotEmpty() }
        runAll(only ?: (from until from + seeds).toList()) { runSeed(it.toLong()) }
    }

    /**
     * Seeds that failed during round 2 (group-r2-protocol), always run: 91 (a member re-admitted while the organizer still had it as gone
     * holds outing keys 1 and 5 but not 2 to 4, and their events were re-offered for ever), 4 and 127 (a member cut off for two rekeys
     * on a full mesh of four links each, never recognised for link rotation), 3 and 15 (the group split into two parts at the link cap), 211, 274 and 396 (an organizer that rekeyed while away from
     * everyone could not be seen by a full mesh at the cap), 237 and 276 (test bookkeeping: a lost tail, a rejoin through an inviter
     * that had not heard of the leave).
     */
    @Test fun regressionSeedsOfRound2() {
        runAll(listOf(3, 4, 15, 20, 91, 127, 197, 211, 237, 274, 276, 396)) { runSeed(it.toLong()) }
    }

    /**
     * Seeds that failed during group-decisions, always run: 1954 (an organizer rotated while it was being demoted and removed elsewhere;
     * a member linked to it adopted the new generation and wrote under it, and the others, who drop that key update beyond the removal's
     * cutoff, were offered those events for ever: such a generation is now dead on every phone, GroupEngine.deadGen); 660 and 681 (a member
     * admitted after a rotation, by an inviter that had not heard that a member who left was invited back, kept that member gone; 681 then
     * rotated the key on every tick, about 2 500 times, because another organizer granted every new key to the member it counted as back);
     * 1814 and 1945 (the safety net against that took an inviter's own endorsement, prepared but not yet stored, for part of the past of a
     * key update it wrote meanwhile, and withheld the new key from the member it had just invited back).
     */
    @Test fun regressionSeedsOfGroupDecisions() {
        runAll(listOf(660, 681, 1814, 1945, 1954)) { runSeed(it.toLong()) }
    }

    @Test fun anOlderBuildInTheGroupLosesNothingItCanReadAndIsNotFlooded() {
        runAll((from until from + mixedSeeds).toList()) { runMixedSeed(it.toLong()) }
    }

    /** Runs every seed (in parallel when asked), then fails once with every failing seed. */
    private fun runAll(list: List<Int>, body: (Int) -> Unit) {
        println("RandomSimTest: ${list.size} seeds (${list.firstOrNull()}..${list.lastOrNull()}), ${maxOf(1, threads)} threads")
        val failures = ConcurrentLinkedQueue<Pair<Int, Throwable>>()
        val pool = Executors.newFixedThreadPool(maxOf(1, threads))
        for (s in list) pool.execute { try { body(s) } catch (t: Throwable) { failures += s to t } }
        pool.shutdown()
        check(pool.awaitTermination(6, TimeUnit.HOURS)) { "seeds did not finish" }
        if (failures.isNotEmpty()) {
            val sorted = failures.sortedBy { it.first }
            val first = sorted.first()
            val each = sorted.joinToString("\n") { (s, t) -> "seed $s: " + (t.message ?: t.toString()).take(1_500) }
            throw AssertionError("${sorted.size} of ${list.size} seeds failed: ${sorted.map { it.first }}\n$each", first.second)
        }
    }

    private fun <T> List<T>.pick(r: Random): T? = if (isEmpty()) null else this[r.nextInt(size)]

    private class FindRec(val node: SimNode, val uuid: String, var deleted: Boolean = false, var withdrawn: Boolean = false, val publishable: Boolean = false, var touched: Int = 0, val created: Int = touched) {
        val log = ArrayList<String>()
    }

    private fun uuid(seed: Long, i: Int) = "%08x-0000-0000-0000-%012d".format(seed, i)

    /**
     * Every (stream, seq) seen live on any node, with its content hash and the honest nodes that held it. A crash that loses a tail
     * removes the node as a holder of what it lost; an entry no honest node holds any more was lost legitimately (a crash before the
     * event left the phone).
     */
    private class Ledger {
        val hash = HashMap<Pair<StreamId, Long>, String>()
        val holders = HashMap<Pair<StreamId, Long>, HashSet<String>>()

        fun observe(nodes: List<SimNode>, honest: (SimNode) -> Boolean) {
            for (n in nodes) for ((k, h) in n.liveEvents()) {
                val prev = hash.putIfAbsent(k, h)
                if (prev != null && prev != h) throw AssertionError("two different envelopes for ${k.first} #${k.second}: seq reuse or a forged copy")
                if (honest(n)) holders.getOrPut(k) { HashSet() } += n.name
            }
        }

        fun lost(n: SimNode, before: Set<Pair<StreamId, Long>>) { for (k in before - n.liveEvents().keys) holders[k]?.remove(n.name) }
    }

    private fun crash(v: SimNode, loss: Int, ledger: Ledger) {
        val before = v.liveEvents().keys
        v.crash(loss)
        ledger.lost(v, before)
    }

    private fun runSeed(seed: Long) {
        val rnd = Random(seed * 7919 + 13)
        val rnd2 = Random(seed * 104_729 + 71)
        // a third stream (round 2) so the first two keep their schedules: bigger groups (up to the 8-member cap, so the late joiner is
        // sometimes refused), explicit rekeys while a member is cut off (it must find the group again on an old key), and a member who
        // left coming back with a new invitation
        val rnd3 = Random(seed * 1_000_003 + 17)
        // a fourth stream (group-orgs, GROUP_MODE.md 16): several organizers promoting, demoting and handing over, also two at once in
        // two parts of a split group; the late joiner gets a random history window. N0 stays an organizer throughout (the other streams
        // remove and rekey through it).
        val rnd4 = Random(seed * 2_000_029 + 29)
        // a fifth stream (group-decisions): the organizer rotates the keys, a new phone joins after the rotation (it holds the control log
        // from before it only as rows it cannot read) and is promoted; it then takes part in the fourth stream's organizer actions, and at
        // the end it must be able to change a role on every phone. It is checked on its own (like a member that came back): it lacks the
        // rows it cannot read, which the others hold live.
        val rnd5 = Random(seed * 3_000_017 + 37)
        var promoted: SimNode? = null
        var promotedTried = false
        // each split with two organizers acting apart may cost one more rotation (both rotate for what they saw, then once more after)
        var orgSplits = 0
        val net = SimNetwork(seed)
        val n = 2 + rnd.nextInt(4)
        val extra = if (rnd3.nextInt(5) == 0) 3 else 0
        val nodes = List(n) { net.node("N$it", skewMs = (rnd.nextInt(1_200_000) - 600_000).toLong()) } +
            List(extra) { net.node("X$it", skewMs = (rnd3.nextInt(1_200_000) - 600_000).toLong()) }
        val late = net.node("LATE")
        val everyone = nodes + late
        Scenario.linkAll(net, everyone)
        val g = Scenario.formGroup(net, nodes[0], nodes.drop(1))
        val o = Scenario.outing(net, nodes[0], g.id, nodes.drop(1))
        // degrade links after the (loss-free) join
        for (i in everyone.indices) for (j in i + 1 until everyone.size) {
            val r = rnd.nextInt(100)
            net.link(everyone[i], everyone[j], if (r < 60) LinkProfile.GOOD else if (r < 85) LinkProfile.BLE else LinkProfile.NASTY)
        }
        val finds = ArrayList<FindRec>()
        var findCounter = 0
        var crashed: SimNode? = null
        var removed: SimNode? = null
        var left: SimNode? = null
        var lateJoined = false
        var removalCutoffs: Map<StreamId, Long> = emptyMap()
        var removalGen = 1
        var rekeys = 0
        // a member who left and was invited back: it never gets the keys of the time it was away, so it is checked on its own
        var rejoined: SimNode? = null
        var rejoinedVia: Pair<SimNode, Int>? = null
        val members = nodes.toMutableList()
        val ledger = Ledger()
        val isHonest = { x: SimNode -> x in members && x !== removed && x !== left && x !== rejoined && x !== promoted }
        val jumped = ArrayList<SimNode>()
        // the last step at which a node crashed and lost the tail of its log (the user's last choices may be gone with it)
        val lossAt = HashMap<SimNode, Int>()
        // steps at which a node was killed (clean restart) right after the user acted: the feed call of that same step was still
        // queued, never ran, and is lost with the process like any choice made a moment before an app kill
        val killedAt = HashMap<SimNode, HashSet<Int>>()
        // walks run on by themselves: the quiet-period check starts only after the last one has ended
        var walksEndAt = 0L
        val steps = 18 + rnd.nextInt(12)
        repeat(steps) { step ->
            // a clock jumped 13 h is set right again one step later
            for (j in jumped) j.skewMs -= 13 * 3_600_000L
            jumped.clear()
            val live = members.filter { it.running && it !== removed && it !== left }
            if (live.isNotEmpty()) when (rnd.nextInt(17)) {
                0, 1 -> {
                    val w = live[rnd.nextInt(live.size)]
                    val lat = 50.0 + rnd.nextInt(100) * 0.0005; val lon = 14.0 + rnd.nextInt(100) * 0.0005   // draws in the original order
                    val pts = 4 + rnd.nextInt(10); val every = 10_000L + rnd.nextInt(50_000)
                    w.walk(Scenario.straight(net, lat, lon, pts), every)
                    walksEndAt = maxOf(walksEndAt, net.sched.currentTime + pts * every)
                }
                // Public (publishable) and Group finds alternate; edits flip the level now and then (no extra random draws, so seeds keep their schedule)
                2 -> { val w = live[rnd.nextInt(live.size)]; val u = uuid(seed, findCounter++); finds += FindRec(w, u, publishable = findCounter % 2 == 0, touched = step); w.feed.onFind(FindSnapshot(u, net.wallNow(), 50.0, 14.0, 5f, "F$findCounter", "n", 100, 20, null, 1, publishable = findCounter % 2 == 0)) }
                3 -> finds.filter { it.node.running && !it.deleted }.pick(rnd)?.let { f ->
                    val n = rnd.nextInt(99)
                    f.node.feed.onFindEdited(FindSnapshot(f.uuid, net.wallNow(), 50.0, 14.0, 5f, "Edited$n", "n2", 100, 20, null, 1, publishable = n % 3 == 0))
                }
                4 -> finds.filter { it.node.running && !it.deleted }.pick(rnd)?.let { f -> f.deleted = true; f.touched = step; f.log += "delete@$step"; f.node.feed.onFindDeleted(f.uuid) }
                5 -> live[rnd.nextInt(live.size)].feed.onAlarm(AlarmLevel.WARNING, "x", 3.0, null)
                6 -> live[rnd.nextInt(live.size)].feed.onCoverage("wm-z21", LongArray(1 + rnd.nextInt(6)) { CellCodec.encode(21, rnd.nextInt(40), rnd.nextInt(40)) })
                7 -> { val a = everyone[rnd.nextInt(everyone.size)]; val b = everyone[rnd.nextInt(everyone.size)]; if (a !== b) net.cut(a, b) }
                8 -> { val a = everyone[rnd.nextInt(everyone.size)]; val b = everyone[rnd.nextInt(everyone.size)]; if (a !== b) net.heal(a, b) }
                9 -> if (crashed == null && live.size > 1) { val v = live[rnd.nextInt(live.size)]; // a lost tail of key-material events (only the organizer writes them) can never be recovered; synchronous=FULL rules that out in production
                    val loss = if (v === nodes[0]) 0 else rnd.nextInt(4); crash(v, loss, ledger); if (loss > 0) lossAt[v] = step; crashed = v }
                10 -> crashed?.let { it.restart(); it.repo.setControlSyncWanted(true); crashed = null }
                // (not after an explicit rekey: a late joiner never gets earlier keys, so it could not show what the others show)
                11 -> if (!lateJoined && removed == null && left == null && crashed == null && rekeys == 0 && rejoined == null) {
                    lateJoined = true
                    for (x in everyone) if (x !== late) net.link(late, x, LinkProfile.GOOD)
                    Scenario.profile(late, "Late")
                    val history = listOf(HistoryShare.None, HistoryShare.Days(1), HistoryShare.Outings(1), HistoryShare.All)[rnd4.nextInt(4)]
                    if (Scenario.join(net, nodes[0], late, g.id, history = history)) { late.repo.setControlSyncWanted(true); late.exec { late.repo.joinOuting(o.id, null) }; members += late }
                }
                12 -> if (removed == null && left == null && rejoined == null && !lateJoined && crashed == null && nodes.size > 2) {
                    val victim = nodes[1 + rnd.nextInt(nodes.size - 1)]
                    nodes[0].exec { nodes[0].repo.removeMember(g.id, victim.id) }
                    // the cutoffs the organizer's Revoke carries (read from its roster: its vector may have grown while the call ran)
                    removalCutoffs = nodes[0].exec { nodes[0].engine.lock.withLock { nodes[0].engine.rts.getValue(g.id).roster.cutoffs.getValue(victim.id).mapKeys { (sc, _) -> StreamId(sc, victim.id) } } }
                    removalGen = nodes[0].exec { nodes[0].store.keyGens(g.id, g.id.hex).max() }
                    removed = victim
                }
                13 -> if (live.size > 1) { val l = live[rnd.nextInt(live.size)]; if (l !== nodes[0]) l.feed.onFind(FindSnapshot(uuid(seed, findCounter++), net.wallNow(), 50.1, 14.1, 5f, "P", "", 1, 1, null, 0).copy(isPrivate = true)) }
                14 -> net.advance(1_000)
                // a member leaves the group by itself (everyone must learn it and the organizer rotates the key once)
                15 -> if (removed == null && left == null && rejoined == null && !lateJoined && crashed == null && nodes.size > 2) {
                    val l = nodes[1 + rnd.nextInt(nodes.size - 1)]
                    if (l.running) { l.exec { l.repo.leaveGroup(g.id) }; left = l }
                }
                // the user (or a time sync) moves a phone clock by up to an hour either way
                16 -> { val v = live[rnd.nextInt(live.size)]; v.skewMs += rnd.nextInt(7_200_000) - 3_600_000 }
            }
            // ---- faults from the second stream ----
            val live2 = members.filter { it.running && it !== removed && it !== left }
            when (rnd2.nextInt(100)) {
                // a multi-way partition, held until random heals or the end
                in 0..7 -> {
                    val parts = 2 + rnd2.nextInt(2)
                    val groups = List(parts) { HashSet<SimNode>() }
                    for (x in everyone) groups[rnd2.nextInt(parts)] += x
                    net.partition(*groups.filter { it.isNotEmpty() }.toTypedArray())
                }
                // envelopes of one store re-injected into another, out of order and some twice (duplication and reordering below
                // the link layer, whose replay window would drop a duplicated frame)
                in 8..17 -> {
                    val src = (members + listOfNotNull(removed)).filter { it.running }.pick(rnd2); val dst = live2.pick(rnd2)
                    if (src != null && dst != null && src !== dst) {
                        val pool = src.store.allLive()
                        val picked = List(minOf(pool.size, 1 + rnd2.nextInt(30))) { pool[rnd2.nextInt(pool.size)] }
                        val batch = (picked + picked.filter { rnd2.nextBoolean() }).shuffled(rnd2)
                        for (env in batch) dst.exec { dst.engine.ingestForTest(env.bytes) }
                    }
                }
                // a find made Private (withdrawn), and later shared again by an explicit choice
                in 18..25 -> {
                    val back = finds.filter { it.withdrawn && it.node.running && it.node in live2 }.pick(rnd2)
                    if (back != null) {
                        back.withdrawn = false; back.deleted = false; back.touched = step; back.log += "reshare@$step"
                        back.node.feed.onFindEdited(FindSnapshot(back.uuid, net.wallNow(), 50.0, 14.0, 5f, "Again", "n3", 100, 20, null, 1, publishable = back.publishable, shareExplicitly = true))
                    } else finds.filter { !it.deleted && it.node.running && it.node in live2 }.pick(rnd2)?.let { f ->
                        f.withdrawn = true; f.deleted = true; f.touched = step; f.log += "private@$step"
                        f.node.feed.onFindEdited(FindSnapshot(f.uuid, net.wallNow(), 50.0, 14.0, 5f, "Private", "", 100, 20, null, 1, isPrivate = true, shareExplicitly = true))
                    }
                }
                // a clean restart (app update, OS kill): seq blocks reserved by the previous run leave a hole
                in 26..30 -> if (crashed == null) live2.filter { it !== nodes[0] || live2.size > 1 }.pick(rnd2)?.let { v -> killedAt.getOrPut(v) { HashSet() } += step; crash(v, 0, ledger); v.restart(); v.repo.setControlSyncWanted(true) }
                // a phone clock set 13 h ahead (more than the idle auto-close), set right one step later
                in 31..33 -> live2.pick(rnd2)?.let { v -> v.skewMs += 13 * 3_600_000L; jumped += v }
            }
            // ---- organizers from the fourth stream ----
            val live4 = members.filter { it.running && it !== removed && it !== left && it !== rejoined && it !== crashed }
            fun orgsOf(x: SimNode) = x.members(g.id).filter { it.role == Role.ORGANIZER && it.state == MemberState.ACTIVE }.map { it.id }.toSet()
            fun act(org: SimNode, block: suspend () -> Unit) { runCatching { org.exec(block) } }
            when (rnd4.nextInt(100)) {
                in 0..5 -> live4.filter { it.id in orgsOf(it) }.pick(rnd4)?.let { org ->
                    live4.filter { it !== org && it !== nodes[0] }.pick(rnd4)?.let { s -> act(org) { org.repo.promote(g.id, s.id) } }
                }
                in 6..8 -> live4.filter { it !== nodes[0] && it.id in orgsOf(it) }.pick(rnd4)?.let { org ->
                    live4.filter { it !== nodes[0] && it.id in orgsOf(org) }.pick(rnd4)?.let { t -> act(org) { org.repo.demote(g.id, t.id) } }
                }
                in 9..10 -> live4.filter { it !== nodes[0] && it.id in orgsOf(it) }.pick(rnd4)?.let { org ->
                    live4.filter { it !== org && it !== nodes[0] }.pick(rnd4)?.let { s -> act(org) { org.repo.handOver(g.id, s.id) } }
                }
                // two organizers act at the same time in two parts of a split group (the split lasts until something heals it)
                in 11..13 -> if (live4.size >= 4) {
                    val shuffled = live4.shuffled(rnd4); val half = shuffled.take(shuffled.size / 2).toSet(); val other = shuffled.drop(shuffled.size / 2).toSet()
                    net.partition(half, other); orgSplits++
                    for (part in listOf(half, other)) part.filter { it.id in orgsOf(it) }.pick(rnd4)?.let { org ->
                        part.filter { it !== org && it !== nodes[0] }.pick(rnd4)?.let { s ->
                            if (s.id in orgsOf(org) && org !== nodes[0] || rnd4.nextBoolean()) act(org) { org.repo.demote(g.id, s.id) } else act(org) { org.repo.promote(g.id, s.id) }
                        }
                    }
                }
            }
            // ---- a member admitted after a rotation and promoted, from the fifth stream ----
            if (!promotedTried && rnd5.nextInt(100) < 8 && removed == null && left == null && rejoined == null && crashed == null && nodes[0].running &&
                members.size < Limits.MAX_GROUP_MEMBERS) {
                promotedTried = true
                nodes[0].exec { nodes[0].repo.rekey(g.id) }; rekeys++
                val p = net.node("PROM", skewMs = (rnd5.nextInt(1_200_000) - 600_000).toLong())
                for (x in members) if (x.running) net.link(p, x, LinkProfile.GOOD)
                Scenario.profile(p, "Prom")
                if (Scenario.join(net, nodes[0], p, g.id)) {
                    p.repo.setControlSyncWanted(true); members += p; promoted = p
                    runCatching { nodes[0].exec { nodes[0].repo.promote(g.id, p.id) } }
                }
            }
            // ---- faults from the third stream ----
            val live3 = members.filter { it.running && it !== removed && it !== left && it !== rejoined }
            when (rnd3.nextInt(100)) {
                // a member is cut off from everyone and the organizer rotates the keys twice (it keeps the old key only)
                in 0..3 -> if (rekeys < 4 && nodes[0].running && crashed !== nodes[0]) live3.filter { it !== nodes[0] }.pick(rnd3)?.let { v ->
                    for (x in everyone) if (x !== v) net.cut(v, x)
                    repeat(2) { nodes[0].exec { nodes[0].repo.rekey(g.id) }; rekeys++ }
                }
                // the member who left is invited back by anyone still in
                in 4..11 -> left?.let { l ->
                    if (l.running && crashed == null && l.repo.groups.value.firstOrNull { it.group.id == g.id }?.left == true) {
                        // an inviter that already has the leave (it lifts its clock above it); a leave it has not heard of yet, written by a
                        // phone whose clock runs more than 5 min ahead, is the accepted limit of GROUP_MODE.md 2.7 (ProtocolR2Test covers 2 min)
                        val inviter = live3.filter { it !== l && it.members(g.id).firstOrNull { m -> m.id == l.id }?.state == MemberState.LEFT }.pick(rnd3)
                        if (inviter != null) {
                            net.heal(l, inviter)
                            if (Scenario.join(net, inviter, l, g.id)) { l.repo.setControlSyncWanted(true); rejoined = l; rejoinedVia = inviter to step; left = null }
                        }
                    }
                }
            }
            net.advance(5_000L + rnd.nextInt(295_000))
            ledger.observe(net.nodes.filter { it.running }, isHonest)
        }
        for (j in jumped) j.skewMs -= 13 * 3_600_000L
        // heal everything, bring the crashed node back, let the network settle
        net.healAll()
        crashed?.let { it.restart(); it.repo.setControlSyncWanted(true) }
        for (x in members) x.repo.setControlSyncWanted(true)
        // the removed member keeps trying to write after its removal
        removed?.let { r -> r.walk(Scenario.straight(net, 51.0, 15.0, 4), 10_000); r.feed.onFind(FindSnapshot(uuid(seed, 9999), net.wallNow(), 51.0, 15.0, 5f, "ghost", "", 1, 1, null, 0)) }
        net.advance(60_000 + maxOf(0L, walksEndAt - net.sched.currentTime))
        val honest = members.filter { it !== removed && it !== left && it !== rejoined && it !== promoted }
        val healedAt = net.sched.currentTime
        val settled = net.settle(g.id, maxMs = 7_200_000, nodesToCheck = honest)
        val settleMs = net.sched.currentTime - healedAt
        if (!settled) {
            val dump = "names: " + net.nodes.joinToString { "${it.name}=${it.id.hex.take(4)}" } + " rejoined=${rejoined?.name} promoted=${promoted?.name}\n" +
                (honest + listOfNotNull(promoted, rejoined)).distinct().joinToString("\n") { x -> "${x.name} states=" + x.members(g.id).map { it.id.hex.take(4) + ":" + it.state.name.take(3) + ":" + it.role.name.take(3) } } + "\n" +
                honest.joinToString("\n") { x -> "${x.name} diff+=${(x.liveEvents().keys - honest[0].liveEvents().keys).map { it.first.scope.take(4) + "/" + it.first.member.hex.take(4) + "#" + it.second }.take(6)} diff-=${(honest[0].liveEvents().keys - x.liveEvents().keys).map { it.first.scope.take(4) + "/" + it.first.member.hex.take(4) + "#" + it.second }.take(6)} ctl=${x.store.allLive().filter { it.scope == g.id.hex }.groupBy { it.writer.hex.take(4) }.mapValues { (_, v) -> v.map { "" + it.seq + ":" + it.type + "/" + it.gen } }} orgs=${x.exec { x.engine.lock.withLock { x.engine.rts[g.id]?.roster?.let { r -> r.organizers.map { it.hex.take(4) } + " chain=" + r.organizerChain.map { it.hex.take(4) } + " roles=" + x.engine.rts[g.id]!!.controlEvents.filter { it is GroupEvent.RoleChanged || it is GroupEvent.Revoked }.map { e -> e.writer.hex.take(4) + "#" + e.seq + "@" + (e.hlcMs % 10_000_000) + (if (e is GroupEvent.RoleChanged) (if (e.organizer) "+" else "-") + e.subject.hex.take(4) + e.seen.map { (m, q) -> m.hex.take(2) + q } else "R" + (e as GroupEvent.Revoked).subject.hex.take(4)) + (if (Authority.idOf(e) in r.authorized) "ok" else "X") } } } }} running=${x.running} removed=${x === removed} vv=${x.exec { x.store.versionVector(g.id) }} links=${x.repo.syncStatus.value.links.map { it.state + ":" + it.peer?.hex?.take(4) }} keys=${x.exec { x.store.keyGens(g.id, g.id.hex) }} id=${x.id.hex.take(4)} log=${x.engine.linkLog.takeLast(4)} unsent=${x.exec { x.engine.lock.withLock { x.engine.links?.unsentLive()?.take(8) } }} offers=${x.exec { x.engine.lock.withLock { x.engine.links?.offerDiagnostics() } }} pend=${x.exec { x.engine.lock.withLock { x.engine.rts[g.id]?.let { it.roster.pendingAuthority.toString() + " parked=" + it.parked.size + " orgs=" + it.roster.organizers.map { o -> o.hex.take(4) } + " okeys=" + it.keys.map { (k, v) -> k.take(4) + ":" + v.keys } + " ku=" + it.keyUpdateEvents.map { k -> k.scope.take(4) + "/" + k.writer.hex.take(4) + "#" + k.seq + ":" + k.newGen + " w=" + k.wraps.map { w -> w.member.hex.take(4) } + " auth=" + (Authority.idOf(k) in it.roster.authorized) } + " pku=" + it.pendingKeyUpdates.size + " outs=" + it.outings.values.map { o -> o.id.hex.take(4) + "/" + o.state } } } }}" }
            throw AssertionError("did not settle (removed=${removed?.name} late=$lateJoined crashed=${crashed?.name})\n$dump")
        }
        assertThat(net.errors).isEmpty()
        // 5. liveness (9.2 #5): once everything is healed, a few minutes of link setup and catch-up, not hours
        if (settleMs > LIVENESS_MS) throw AssertionError("settled only ${settleMs / 1000} s after healing (bound ${LIVENESS_MS / 1000} s)")
        ledger.observe(net.nodes.filter { it.running }, isHonest)

        // 1. convergence of everything the nodes display
        val views = honest.map { it.view(g.id, o.id) }
        for ((i, v) in views.withIndex()) {
            val r = views[0]
            val d = buildString {
                if (v.members != r.members) append(" members ${v.members} vs ${r.members};")
                if (v.tracks != r.tracks) {
                    append(" tracks ${v.tracks.mapValues { it.value.size }} vs ${r.tracks.mapValues { it.value.size }};")
                    for (m in v.tracks.keys + r.tracks.keys) if (v.tracks[m] != r.tracks[m]) {
                        val who = net.nodes.firstOrNull { it.id == m }?.name
                        append(" $who: ${v.tracks[m]?.map { "${it.seq}@${it.tMs % 100_000}" }} vs ${r.tracks[m]?.map { "${it.seq}@${it.tMs % 100_000}" }}")
                        val ev = honest[0].store.allLive().filter { it.writer == m && it.scope == o.id.hex }.map { "${it.seq}:${it.type}" }
                        append(" events $ev; lossAt=${lossAt.mapKeys { it.key.name }} left=${left?.name} removed=${removed?.name}")
                    }
                }
                if (v.finds != r.finds) append(" finds ${v.finds.map { it.findUuid.takeLast(2) + it.name + it.deleted + it.publishable }} vs ${r.finds.map { it.findUuid.takeLast(2) + it.name + it.deleted + it.publishable }};")
                if (v.coverage != r.coverage) append(" coverage;")
                if (v.sweep != r.sweep) append(" sweep ${v.sweep?.plan?.planId} vs ${r.sweep?.plan?.planId};")
            }
            if (d.isNotEmpty()) throw AssertionError("node $i differs from node 0:$d")
        }
        // the finds every node shows are what their owners last chose: withdrawn and deleted ones hidden, the rest visible
        // (a crash that lost the tail after the find was shared can take the phone's knowledge of having shared it: its later
        // deletion then reaches nobody; production stores with synchronous=FULL, the simulator's lost tail is the disaster case)
        for (f in finds) if (f.node in honest && (lossAt[f.node] ?: -1) < f.created && killedAt[f.node]?.contains(f.touched) != true) {
            val shown = views[0].finds.firstOrNull { it.findUuid == f.uuid }
            if (shown != null && !f.deleted && shown.deleted) throw AssertionError("find ${f.uuid} shared (again) by ${f.node.name} is shown as withdrawn")
            if (shown != null && f.deleted && !shown.deleted) throw AssertionError("find ${f.uuid} withdrawn by ${f.node.name} is still shown; touched=${f.touched} withdrawn=${f.withdrawn} lossAt=${lossAt.mapKeys { it.key.name }} " +
                "events=${honest[0].store.allLive().filter { it.writer == f.node.id && it.scope == o.id.hex && it.type in setOf(EventType.FIND, EventType.FIND_EDIT, EventType.FIND_DELETE) }.map { "${it.seq}:${it.type}" }} log=${f.log}")
        }
        // group-orgs: every honest phone shows the same organizers, at least one (16.2)
        val orgSets = honest.map { x -> x.members(g.id).filter { it.role == Role.ORGANIZER && it.state == MemberState.ACTIVE }.map { it.id }.toSet() }
        if (orgSets.any { it != orgSets[0] } || orgSets[0].isEmpty()) throw AssertionError("organizers differ: " + honest.zip(orgSets).joinToString { (x, s) -> x.name + "=" + s.map { it.hex.take(4) } })
        // 2. no loss / 7. identical event sets
        val ev0 = honest[0].liveEvents()
        for (x in honest) assertThat(x.liveEvents()).isEqualTo(ev0)
        // 2b. the ledger: anything an honest phone ever held is still on every honest phone that holds the scope's key, unless every
        // holder lost it in a crash, or it was written after its writer's removal
        val keyScopesOf = honest.associateWith { x -> x.exec { (listOf(g.id.hex) + x.store.outings(g.id).map { it.id.hex }).filter { s -> x.store.keyGens(g.id, s).isNotEmpty() }.toSet() } }
        // what only a member who left or was removed held never had to reach the others
        val gone = setOfNotNull(removed?.name, left?.name, rejoined?.name)
        for ((k, hs) in ledger.holders) {
            if ((hs - gone).isEmpty()) continue
            val r = removed
            if (r != null && k.first.member == r.id && k.second > (removalCutoffs[k.first] ?: 0L)) continue
            for (x in honest) if (k.first.scope in keyScopesOf.getValue(x) && k !in x.liveEvents())
                throw AssertionError("${x.name} lost ${k.first} #${k.second} that ${hs.sorted()} held")
        }
        // 4. safety: nothing of a scope without its key, nothing of the removed member beyond the cutoff, no phantom equivocation
        for (x in honest) {
            assertThat(x.scopesHeld() - keyScopesOf.getValue(x)).isEmpty()
            assertThat(x.exec { x.store.equivocations(g.id) }).isEmpty()
            assertThat(x.exec { x.engine.lock.withLock { x.engine.rts.getValue(g.id).parked.size } }).isEqualTo(0)
        }
        removed?.let { r ->
            for (x in honest) for ((k, _) in x.liveEvents()) {
                val (stream, seq) = k
                if (stream.member == r.id && seq > (removalCutoffs[stream] ?: 0L)) {
                    val env = x.store.allLive().first { it.stream == stream && it.seq == seq }
                    throw AssertionError("${x.name} holds ${stream.scope.take(4)}/${r.name}#$seq type=${env.type} gen=${env.gen} beyond the cutoff ${removalCutoffs[stream]}; " +
                        "engine cutoff there=${x.exec { x.engine.lock.withLock { x.engine.rts.getValue(g.id).roster.cutoff(r.id, stream.scope) } }} organizer's=${nodes[0].exec { nodes[0].engine.lock.withLock { nodes[0].engine.rts.getValue(g.id).roster.cutoffs[r.id] } }} scope is control=${stream.scope == g.id.hex}")
                }
            }
            val roster = honest[0].exec { honest[0].repo.members(g.id).first() }
            assertThat(roster.first { it.id == r.id }.state).isEqualTo(MemberState.REVOKED)
            assertThat(honest.all { x -> x.exec { x.store.keyGens(g.id, g.id.hex) }.contains(removalGen) }).isTrue()
            assertThat(r.exec { r.store.keyGens(g.id, g.id.hex) }).doesNotContain(removalGen)
        }
        // a departure costs one key rotation, not a rotation per tick (a leaver's clock can run ahead of the organizer's)
        // group-orgs: one rotation is one epoch (`gen ushr 16`, 16.3)
        left?.let { for (x in honest) assertWithMessage("${x.name} gens ${x.exec { x.store.keyGens(g.id, g.id.hex) }} rekeys=$rekeys splits=$orgSplits orgs=${x.members(g.id).filter { it.role == Role.ORGANIZER }.map { it.name }} log=" +
            honest[0].store.allLive().filter { it.type == EventType.KEY_UPDATE && it.scope == g.id.hex }.map { it.writer.hex.take(4) + "#" + it.seq + ":" + it.gen })
            .that(x.exec { x.store.keyGens(g.id, g.id.hex) }.max() ushr 16).isAtMost(2 + rekeys + orgSplits) }
        // a member who came back is a member again on every phone, its own included, and holds the current control key
        // (unless the inviter then lost its endorsement in a crash that lost the tail: the disaster case, see the ledger)
        rejoined?.takeIf { rejoinedVia.let { v -> v == null || (lossAt[v.first] ?: -1) < v.second } }?.let { b ->
            val wantGen = honest[0].exec { honest[0].store.keyGens(g.id, g.id.hex).max() }
            if (!net.until(30 * 60_000L) { (honest + b).all { x -> x.members(g.id).firstOrNull { it.id == b.id }?.state == MemberState.ACTIVE } && b.exec { b.store.keyGens(g.id, g.id.hex) }.contains(wantGen) })
                throw AssertionError("rejoined ${b.name} is not back everywhere: " + (honest + b).joinToString { x -> "${x.name}:${x.members(g.id).firstOrNull { it.id == b.id }?.state}" } + " gens=${b.exec { b.store.keyGens(g.id, g.id.hex) }} want $wantGen pend=${b.exec { b.engine.lock.withLock { b.engine.rts[g.id]?.let { rt -> rt.roster.pendingAuthority.toString() + " pku=" + rt.pendingKeyUpdates.map { it.newGen } + " ku=" + rt.keyUpdateEvents.map { k -> k.writer.hex.take(4) + "#" + k.seq + ":" + k.newGen + " w=" + k.wraps.map { w -> w.member.hex.take(4) } + " auth=" + (Authority.idOf(k) in rt.roster.authorized) + " seen=" + k.seen?.map { (m, q) -> m.hex.take(4) + ":" + q + "/" + b.engine.heldPrefix(rt, m) } } + " left=" + rt.left + " leaving=" + rt.leaving } } }}\n" +
                    (honest + b).joinToString("\n") { x -> "${x.name}: " + x.exec { x.engine.lock.withLock { x.engine.rts[g.id]?.controlEvents?.filter { e -> (e is GroupEvent.Endorsed && e.subject == b.id) || (e is GroupEvent.MemberLeft && e.writer == b.id) }?.map { e -> "${e.javaClass.simpleName}(w=${net.nodes.firstOrNull { it.id == e.writer }?.name} seq=${e.seq} hlc=${e.hlcMs})" } } } + " vv=${x.exec { x.engine.lock.withLock { x.engine.rts[g.id]?.vv?.toString() } }} links=${x.repo.syncStatus.value.links.map { it.state + ":" + it.peer?.hex?.take(4) }} log=${x.engine.linkLog.takeLast(6)} id=${x.id.hex.take(4)}" })
        }
        // 5. the projections are a pure fold of the stored events: rebuilding them from scratch changes nothing
        for (x in honest) {
            val before = x.view(g.id, o.id)
            x.exec { x.engine.lock.withLock { x.engine.rebuildOutingProjections(x.engine.rts.getValue(g.id), o.id) } }
            val after = x.view(g.id, o.id)
            if (after != before) throw AssertionError("${x.name}: incremental projections differ from a rebuild: tracks ${before.tracks.mapValues { it.value.size }} vs ${after.tracks.mapValues { it.value.size }}, finds ${before.finds.map { it.name + it.deleted }} vs ${after.finds.map { it.name + it.deleted }}")
        }
        // 6. a converged network sends no event batch at all: nothing is offered again and again (after a grace period in which a
        // batch whose acknowledgement was lost may be sent once more)
        net.advance(3 * 60_000)
        // 6a. after the grace period (a summary each way has been exchanged since convergence) every live link agrees nothing is
        // left to send (the re-offer back-off must not be what keeps a quiet period quiet)
        for (x in honest) {
            val unsent = x.exec { x.engine.lock.withLock { x.engine.links?.unsentLive() ?: emptyList() } }
            if (unsent.isNotEmpty()) throw AssertionError("${x.name} still has envelopes a converged peer lacks: ${unsent.take(10)}\n" +
                "names: " + net.nodes.joinToString { "${it.name}=${it.id.hex.take(4)}" } + " removed=${removed?.name} left=${left?.name} rejoined=${rejoined?.name} rekeys=$rekeys\n" +
                net.nodes.filter { it.running }.joinToString("\n") { y -> "${y.name}: vv=${y.exec { y.engine.lock.withLock { y.engine.rts[g.id]?.vv.toString() } }} keys=${y.exec { y.store.outings(g.id).map { o2 -> o2.id.hex.take(4) + ":" + y.store.keyGens(g.id, o2.id.hex) } }} offers=${y.exec { y.engine.lock.withLock { y.engine.links?.offerDiagnostics() } }} parked=${y.exec { y.engine.lock.withLock { y.engine.rts[g.id]?.parked?.size } }} log=${y.engine.linkLog.takeLast(4)}" })
        }
        var batches = 0
        val quietBefore = honest.associateWith { it.liveEvents().keys }
        net.inspect = { f -> if (f.isNotEmpty() && (f[0].toInt() and 0xFF) == FrameType.BATCH) batches++ }
        net.advance(10 * 60_000)
        net.inspect = null
        if (batches > 0) throw AssertionError("$batches event batches sent in a quiet period after convergence (a re-offer loop)\n" +
            "written meanwhile: " + honest.joinToString { x -> x.name + "=" + (x.liveEvents().keys - quietBefore.getValue(x)).map { k -> val env = x.store.allLive().first { it.stream == k.first && it.seq == k.second }
                "${k.first.scope.take(4)}/${net.nodes.firstOrNull { it.id == k.first.member }?.name}#${k.second} type=${env.type} gen=${env.gen} ${x.exec { x.engine.rts.values.first().let { rt -> rt.key(env.scope, env.gen)?.let { key -> EnvelopeCodec.parse(env.bytes)?.let { h -> EnvelopeCodec.open(x.engine.crypto, x.engine.kdf, h, key)?.let { pl -> EventCodec.decode(h.type, pl, h.writer, h.seq, h.hlcMs, h.version) } } } } }}" } } + "\n" +
            "skews: " + net.nodes.joinToString { "${it.name}=${it.skewMs / 60_000}min" } + "\n" +
            net.nodes.filter { it.running }.joinToString("\n") { x -> "${x.name}${if (x === removed) "(removed)" else if (x === left) "(left)" else ""}: " + x.exec { x.engine.lock.withLock { x.engine.links?.offerDiagnostics() ?: emptyList() } } })
        // 3. idempotence: replaying a whole store into another node changes nothing
        if (honest.size > 1) {
            val before = honest[1].view(g.id, o.id); val vvBefore = honest[1].exec { honest[1].store.versionVector(g.id) }
            for (env in honest[0].store.allLive()) honest[1].exec { honest[1].engine.ingestForTest(env.bytes) }
            assertThat(honest[1].view(g.id, o.id)).isEqualTo(before)
            assertThat(honest[1].exec { honest[1].store.versionVector(g.id) }).isEqualTo(vvBefore)
        }
        // the member admitted after a rotation (fifth stream): it folds the same roster and roles as the others, and it can act as an
        // organizer (promoted again if a role change took that away). Its role events used to be invalid on every phone.
        promoted?.let { p ->
            fun orgs(x: SimNode) = x.members(g.id).filter { it.role == Role.ORGANIZER && it.state == MemberState.ACTIVE }.map { it.id }.toSet()
            fun states(x: SimNode) = x.members(g.id).associate { it.id to it.state }
            fun diag() = (honest + p).joinToString("\n") { x -> x.name + " orgs=" + orgs(x).map { id -> net.nodes.first { it.id == id }.name } + " states=" + x.members(g.id).map { m -> (net.nodes.firstOrNull { it.id == m.id }?.name ?: m.id.hex.take(4)) + ":" + m.state.name.take(3) } + " " +
                x.exec { x.engine.lock.withLock { x.engine.rts[g.id]?.let { rt -> "pending=" + rt.roster.pendingAuthority + " unread=" + rt.unreadableHere.mapKeys { it.key.hex.take(4) } } } } }
            if (!p.running) { p.restart(); p.repo.setControlSyncWanted(true) }
            if (!net.until(30 * 60_000L) { orgs(p) == orgs(honest[0]) && states(p) == states(honest[0]) }) throw AssertionError("PROM folds other roles than the others\n" + diag())
            if (p.id !in orgs(honest[0])) {
                nodes[0].exec { nodes[0].repo.promote(g.id, p.id) }
                if (!net.until(30 * 60_000L) { (honest + p).all { x -> p.id in orgs(x) } }) throw AssertionError("PROM promoted again is not an organizer everywhere\n" + diag())
            }
            val cur = orgs(honest[0])
            val target = honest.firstOrNull { it !== nodes[0] && it.id !in cur && states(honest[0])[it.id] == MemberState.ACTIVE }
            if (target != null) {
                p.exec { p.repo.promote(g.id, target.id) }
                if (!net.until(30 * 60_000L) { (honest + p).all { x -> target.id in orgs(x) } }) throw AssertionError("PROM's promotion of ${target.name} did not take effect\n" + diag())
            } else honest.firstOrNull { it !== nodes[0] && it.id in cur }?.let { t ->
                p.exec { p.repo.demote(g.id, t.id) }
                if (!net.until(30 * 60_000L) { (honest + p).all { x -> t.id !in orgs(x) } }) throw AssertionError("PROM's demotion of ${t.name} did not take effect\n" + diag())
            }
        }
        // seqs are never reused: the store refuses a second use and the nonce audit throws; both would be in net.errors
        assertThat(net.errors).isEmpty()
    }

    /**
     * One phone runs an older build (writes and reads envelope v2 only) and organises the group; the others write v3. The older build
     * drops v3 envelopes (section 14.1), so it cannot see the newer ones' events; nothing it can read may be lost, the newer builds must
     * converge among themselves, and the older one must not be sent the same unreadable backlog with every summary.
     */
    private fun runMixedSeed(seed: Long) {
        val rnd = Random(seed * 31_337 + 5)
        val net = SimNetwork(seed + 1_000_000)
        val old = net.node("OLD", config = GroupConfig(writeVersion = 2, readMaxVersion = 2))
        val news = List(2 + rnd.nextInt(2)) { net.node("V3_$it") }
        val all = listOf(old) + news
        Scenario.linkAll(net, all)
        val g = Scenario.formGroup(net, old, news)
        val o = Scenario.outing(net, old, g.id, news)
        for (i in all.indices) for (j in i + 1 until all.size) net.link(all[i], all[j], if (rnd.nextInt(100) < 70) LinkProfile.GOOD else LinkProfile.NASTY)
        var counter = 0
        val finds = ArrayList<Pair<SimNode, String>>()
        repeat(12 + rnd.nextInt(8)) {
            val w = all[rnd.nextInt(all.size)]
            when (rnd.nextInt(8)) {
                0, 1 -> w.walk(Scenario.straight(net, 50.0 + rnd.nextInt(50) * 0.001, 14.0, 3 + rnd.nextInt(8)), 12_000)
                2 -> { val u = uuid(seed, counter++); finds += w to u; w.feed.onFind(FindSnapshot(u, net.wallNow(), 50.0, 14.0, 5f, "F$counter", "", 100, 20, null, 1, publishable = counter % 2 == 0)) }
                3 -> finds.pick(rnd)?.let { (n, u) -> n.feed.onFindEdited(FindSnapshot(u, net.wallNow(), 50.0, 14.0, 5f, "E${rnd.nextInt(9)}", "", 100, 20, null, 1)) }
                4 -> { val a = all.pick(rnd)!!; val b = all.pick(rnd)!!; if (a !== b) net.cut(a, b) }
                5 -> { val a = all.pick(rnd)!!; val b = all.pick(rnd)!!; if (a !== b) net.heal(a, b) }
                6 -> news.pick(rnd)?.let { v -> if (v.running) { v.crash(0); v.restart(); v.repo.setControlSyncWanted(true) } }
                7 -> w.feed.onCoverage("wm-z21", LongArray(1 + rnd.nextInt(4)) { CellCodec.encode(21, rnd.nextInt(30), rnd.nextInt(30)) })
            }
            net.advance(5_000L + rnd.nextInt(200_000))
        }
        net.healAll()
        net.advance(60_000)
        assertThat(net.settle(g.id, maxMs = 3_600_000, nodesToCheck = news)).isTrue()
        assertThat(net.errors).isEmpty()
        // the newer builds converge on everything, the older build's events included
        val ev0 = news[0].liveEvents()
        for (x in news) assertThat(x.liveEvents()).isEqualTo(ev0)
        val views = news.map { it.view(g.id, o.id) }
        for (v in views) { assertThat(v.tracks).isEqualTo(views[0].tracks); assertThat(v.finds).isEqualTo(views[0].finds); assertThat(v.coverage).isEqualTo(views[0].coverage) }
        // nothing the older build can read is missing on it: every v2 envelope anywhere is on every phone
        val v2 = all.flatMap { n -> n.store.allLive().filter { EnvelopeCodec.peekVersion(it.bytes) == 2 } }.map { it.stream to it.seq }.toSet()
        for (x in all) assertThat(x.liveEvents().keys).containsAtLeastElementsIn(v2)
        // the older build is not flooded: over 30 quiet minutes the newer ones offer it their unreadable backlog a few times at most
        val oldHas = old.liveEvents().keys
        val backlog = news[0].store.allLive().filter { (it.stream to it.seq) !in oldHas }.sumOf { it.bytes.size.toLong() }
        var batchBytes = 0L
        net.inspect = { f -> if (f.isNotEmpty() && (f[0].toInt() and 0xFF) == FrameType.BATCH) batchBytes += f.size }
        net.advance(30 * 60_000)
        net.inspect = null
        val bound = 3 * news.size * (backlog + 4_096)
        if (batchBytes > bound) throw AssertionError("older build re-offered its unreadable backlog: $batchBytes batch bytes in 30 min, backlog $backlog, bound $bound")
        assertThat(net.errors).isEmpty()
    }
}
