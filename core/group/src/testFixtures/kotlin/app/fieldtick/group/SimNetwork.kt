package app.fieldtick.group

import app.fieldtick.model.Clock
import app.fieldtick.model.GeoFix
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList

data class LinkProfile(
    val latencyMs: LongRange, val lossPct: Double = 0.0, val dupPct: Double = 0.0, val reorderPct: Double = 0.0,
    val bytesPerSec: Int = 200_000, val maxFrame: Int = 32_000,
) {
    companion object {
        val GOOD = LinkProfile(5L..30L)
        val BLE = LinkProfile(30L..120L, bytesPerSec = 12_000)
        val NASTY = LinkProfile(5L..800L, lossPct = 8.0, dupPct = 10.0, reorderPct = 25.0, bytesPerSec = 60_000)
    }
}

/** Deterministic network of nodes on virtual time: partitions, latency, loss, duplication, reordering, crashes. */
class SimNetwork(val seed: Long) {
    val rnd = Random(seed)
    val sched = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(sched)
    val errors = CopyOnWriteArrayList<Throwable>()
    private val handler = CoroutineExceptionHandler { _, t -> errors += t }
    private val netScope = CoroutineScope(dispatcher + SupervisorJob() + handler)
    val nonceSeen: MutableSet<String> = HashSet()
    val nodes = ArrayList<SimNode>()
    private class Edge(val profile: LinkProfile, var up: Boolean = true)
    private val edges = HashMap<Set<String>, Edge>()
    private var linkCounter = 0
    val framesSent = java.util.concurrent.atomic.AtomicLong()
    val plaintextLeaks = CopyOnWriteArrayList<String>()
    var inspect: ((ByteArray) -> Unit)? = null
    /**
     * A link comes up only when the hint the dialer presents is one the acceptor accepts and the acceptor's advertised hint is one
     * the dialer accepts, as `LanTransport`'s mutual `LanHello` check does (`NearbyConnectionsTransport` checks the dialer's endpoint
     * info against its hints the same way, and discovery filters on the advertised hint). On by default since the e2e run showed an
     * ungated simulator hiding a join that could never work over the real transports; tests of the bare engine may switch it off.
     */
    var strictHello = true

    /**
     * How the dialer fills its hello / endpoint info. true (the contract of `GroupTransport.connect`): the hint it discovered the peer
     * with, so a phone advertising for one purpose (an invite, a join, its first group, a newer key generation) can still link for
     * another (a second group, its group while an invite is open, a member that missed a rekey). false: its own [LocalAdvert.hint], what
     * `LanTransport` and `NearbyConnectionsTransport` did when this was written (see `ProtocolVerifyTest`, round-1 report).
     */
    var dialerPresentsPeerHint = System.getProperty("group.sim.ownHintDial") == null // -Dgroup.sim.ownHintDial=1: today's transports

    /**
     * Two limits of the real transports, on by default (`-Dgroup.sim.lenient=1` switches both off): a phone holds at most 4 links on
     * Nearby (plane 0, `NearbyConfig.maxLinks`) and 12 on LAN (`LanConfig.maxLinks`), and refuses or never completes a link beyond that;
     * and a failed or dropped connection is not retried before a back-off of 2 s doubling to 60 s (reset by a link that lived 10 s),
     * like `ExponentialBackoff`.
     */
    var linkCaps = System.getProperty("group.sim.lenient") == null
    var connectBackoff = System.getProperty("group.sim.lenient") == null

    /**
     * Round 2, also on by default and off with `-Dgroup.sim.lenient=1`:
     * - [dutyCycles]: discovery follows the duty mode as the transports run it (`FULL` continuous, `DISCOVER_BURST` 8 s on / 7 s off,
     *   `DISCOVER_DUTY` 8 s on / 22 s off, `ALONE` 8 s on / 52 s off, `LOW_POWER_ADVERTISE` none); it used to be every 5 s in any
     *   discovering mode.
     * - [halfOpen]: a link lost to the radio (a cut) or to a crashed peer is noticed by each side on its own, up to [halfOpenMaxMs] later
     *   (a Bluetooth supervision timeout, a TCP connection nobody resets); until then that side's sends "succeed" and are lost.
     * - [backPressure]: at most 64 frames wait per link and direction (`LanTransport`'s queue); a sender that cannot queue for 5 s
     *   closes the link (`sendTimeoutMs`).
     * - [setupLatency]: a Nearby connection takes 0.5 to 3 s to come up (request, accept, connected), LAN 50 to 300 ms; the
     *   connection counts against the link cap from the request on.
     */
    var dutyCycles = System.getProperty("group.sim.lenient") == null
    var halfOpen = System.getProperty("group.sim.lenient") == null
    var halfOpenMaxMs = 30_000L
    var backPressure = System.getProperty("group.sim.lenient") == null
    var setupLatency = System.getProperty("group.sim.lenient") == null
    private fun capOf(t: SimTransport) = if (t.id == TransportId.LAN) 12 else 4
    private val notBefore = HashMap<Pair<String, String>, Long>()
    private val backoffMs = HashMap<Pair<String, String>, Long>()
    private fun backOff(from: String, to: String) {
        if (!connectBackoff) return
        val k = from to to
        val b = backoffMs[k]?.let { minOf(it * 2, 60_000L) } ?: 2_000L
        backoffMs[k] = b; notBefore[k] = sched.currentTime + b
    }

    val wall0 = 1_700_000_000_000L
    fun wallNow(skewMs: Long = 0) = wall0 + sched.currentTime + skewMs

    init {
        netScope.launch { while (true) { delay(5_000); scan() } }
    }

    fun node(name: String, skewMs: Long = 0, config: GroupConfig = GroupConfig(), nodeSeed: Long = seed * 31 + nodes.size + 1, audit: Boolean = true, planes: Int = 1,
             failFast: Boolean = true, wrapCrypto: ((GroupCrypto) -> GroupCrypto)? = null): SimNode {
        val n = SimNode(this, name, skewMs, config, nodeSeed, audit, planes, failFast, wrapCrypto)
        nodes += n
        return n
    }

    fun scopeFor(): CoroutineScope = CoroutineScope(dispatcher + SupervisorJob() + handler)

    /** Links every transport plane both nodes have (plane 0 is `SIM`, plane 1 is a second transport of id `LAN`). */
    fun link(a: SimNode, b: SimNode, profile: LinkProfile = LinkProfile.GOOD) {
        for (i in 0 until minOf(a.planeNames.size, b.planeNames.size)) edges[setOf(a.planeNames[i], b.planeNames[i])] = Edge(profile, true)
    }
    fun cut(a: SimNode, b: SimNode) { for (i in 0 until minOf(a.planeNames.size, b.planeNames.size)) cutPlane(a, b, i) }
    fun heal(a: SimNode, b: SimNode) { for (i in 0 until minOf(a.planeNames.size, b.planeNames.size)) healPlane(a, b, i) }
    fun cutPlane(a: SimNode, b: SimNode, plane: Int) { edges[setOf(a.planeNames[plane], b.planeNames[plane])]?.up = false; dropLinks(a.planeNames[plane], b.planeNames[plane]) }
    fun healPlane(a: SimNode, b: SimNode, plane: Int) { edges[setOf(a.planeNames[plane], b.planeNames[plane])]?.up = true }
    fun partition(vararg groups: Set<SimNode>) {
        for (a in nodes) for (b in nodes) {
            if (a === b) continue
            val ga = groups.indexOfFirst { a in it }; val gb = groups.indexOfFirst { b in it }
            if (ga >= 0 && gb >= 0 && ga != gb) cut(a, b)
        }
    }
    /** Advances in 1 s steps until [cond] holds or [maxMs] passes. */
    fun until(maxMs: Long, cond: () -> Boolean): Boolean { var w = 0L; while (w < maxMs) { if (cond()) return true; advance(1_000); w += 1_000 }; return cond() }

    fun healAll() { for (e in edges.values) e.up = true }

    fun advance(ms: Long) { var left = ms; while (left > 0) { val step = minOf(left, 1_000L); sched.advanceTimeBy(step); sched.runCurrent(); left -= step } }

    /** Runs [block] on the node's engine scope to completion (virtual time advances while it waits). */
    fun <T> exec(node: SimNode, block: suspend () -> T): T {
        val d = CompletableDeferred<T>()
        node.scope.launch { try { d.complete(block()) } catch (t: Throwable) { d.completeExceptionally(t) } }
        var i = 0
        while (!d.isCompleted && i++ < 200_000) { sched.advanceTimeBy(1); sched.runCurrent() }
        check(d.isCompleted) { "exec did not finish" }
        @Suppress("OPT_IN_USAGE") return d.getCompleted()
    }

    /** Advances until every connected key-holding node has the same version vector for [group] (and stays so), or [maxMs] passes. */
    fun settle(group: GroupId, maxMs: Long = 600_000, nodesToCheck: List<SimNode> = nodes): Boolean {
        var stable = 0; var waited = 0L
        while (waited < maxMs) {
            advance(5_000); waited += 5_000
            val live = nodesToCheck.filter { it.running }
            val scopeSets = live.map { n -> exec(n) { (listOf(group.hex) + n.store.outings(group).map { it.id.hex }).filter { sc -> n.store.keyGens(group, sc).isNotEmpty() }.toSet() } }
            val common = scopeSets.reduceOrNull { a, b -> a intersect b } ?: emptySet()
            // live rows, not the vector: rows a revocation purged stay in a node's vector but are never re-sent
            val vvs = live.map { n -> n.store.allLive().filter { it.scope in common }.map { it.stream to it.seq }.toSet() }
            if (live.isNotEmpty() && vvs.all { it == vvs[0] } && vvs[0].isNotEmpty() && nodesToCheck.all { it.idle() }) { if (++stable >= 3) return true } else stable = 0
        }
        return false
    }

    // ---- transport plumbing ----
    internal val transports = HashMap<String, SimTransport>()
    internal class SimLink(val id: LinkId, val a: String, val b: String, var up: Boolean = true, val createdAt: Long = 0) {
        /** Sides of a dead link not told yet (half-open): their sends are accepted and lost. */
        val unaware = HashSet<String>()
    }
    private val links = HashMap<String, SimLink>()
    private val busyUntil = HashMap<String, Long>()

    private fun edge(a: String, b: String) = edges[setOf(a, b)]
    private fun dropLinks(a: String, b: String) {
        for (l in links.values.toList()) if (l.up && setOf(l.a, l.b) == setOf(a, b)) killLink(l, "cut")
    }

    internal fun killLink(l: SimLink, reason: String) {
        if (!l.up) return
        l.up = false
        // the real transports back off before redialling a dropped peer; a link that was healthy for 10 s starts the back-off afresh
        val healthy = sched.currentTime - l.createdAt >= 10_000
        for ((x, y) in listOf(l.a to l.b, l.b to l.a)) { if (healthy) backoffMs.remove(x to y); backOff(x, y) }
        if (halfOpen && (reason == "cut" || reason == "crash")) {
            for (side in listOf(l.a, l.b)) {
                val d = (rnd.nextDouble() * halfOpenMaxMs).toLong()
                l.unaware += side
                netScope.launch { delay(d); l.unaware -= side; transports[side]?.emit(TransportEvent.LinkDown(l.id, reason)) }
            }
            return
        }
        transports[l.a]?.emit(TransportEvent.LinkDown(l.id, reason)); transports[l.b]?.emit(TransportEvent.LinkDown(l.id, reason))
    }

    /** Frames of [from] on [link] still waiting to be serialized (back-pressure). */
    internal fun queued(from: SimTransport, link: LinkId): Int {
        val q = pendingEnds["${link.value}:${from.name}"] ?: return 0
        while (q.isNotEmpty() && q.first() <= sched.currentTime) q.removeFirst()
        return q.size
    }
    private val pendingEnds = HashMap<String, ArrayDeque<Long>>()

    internal fun closeLink(id: LinkId) { links[id.value]?.let { killLink(it, "closed") } }

    internal fun killNodeLinks(name: String, reason: String) {
        for (l in links.values.toList()) if (l.up && (l.a == name || l.b == name)) killLink(l, reason)
    }

    private fun scan() {
        for (x in transports.values.toList()) {
            if (!x.started || !x.discovering) continue
            if (dutyCycles && !x.inDiscoveryWindow(sched.currentTime)) continue
            for (y in transports.values.toList()) {
                if (x === y || !y.started) continue
                val e = edge(x.name, y.name) ?: continue
                if (!e.up) continue
                val adv = y.local ?: continue
                if (adv.hint !in x.accept) continue
                x.discovered[y.name] = adv.hint
                x.emit(TransportEvent.PeerFound(PeerRef(y.id, y.name), adv.hint, adv.memberHint))
            }
        }
    }

    internal fun connect(from: SimTransport, peerName: String) {
        val e = edge(from.name, peerName) ?: return
        val to = transports[peerName] ?: return
        if (connectBackoff && sched.currentTime < (notBefore[from.name to peerName] ?: Long.MIN_VALUE)) return
        if (!e.up || !to.started) { backOff(from.name, peerName); return }
        // the real transports' hello gate: LAN checks both hellos, Nearby the dialer's endpoint info against the acceptor's hints
        val presented = (if (dialerPresentsPeerHint) from.discovered[peerName] else null) ?: from.local?.hint
        if (strictHello && (presented !in to.accept || to.local?.hint !in from.accept)) { backOff(from.name, peerName); return }
        if (links.values.any { it.up && setOf(it.a, it.b) == setOf(from.name, peerName) }) return
        if (linkCaps && (upLinks(from.name) >= capOf(from) || upLinks(peerName) >= capOf(to))) { backOff(from.name, peerName); return }
        val l = SimLink(LinkId("L${linkCounter++}"), from.name, peerName, createdAt = sched.currentTime)
        links[l.id.value] = l
        val setup = if (!setupLatency) 0L else if (from.id == TransportId.LAN) 50L + rnd.nextInt(250) else 500L + rnd.nextInt(2_500)
        netScope.launch {
            delay(e.profile.latencyMs.first + setup)
            if (!l.up || !e.up) return@launch
            from.emit(TransportEvent.LinkUp(l.id, PeerRef(to.id, peerName), incoming = false, authDigits = null))
            to.emit(TransportEvent.LinkUp(l.id, PeerRef(from.id, from.name), incoming = true, authDigits = null))
        }
    }

    /** A transport link to [node] from somebody who then never says anything (no hello): only the engine's own timers end it. */
    fun injectLinkUp(node: SimNode, peerName: String): LinkId {
        val l = SimLink(LinkId("X${linkCounter++}"), peerName, node.planeNames[0], createdAt = sched.currentTime)
        links[l.id.value] = l
        transports[node.planeNames[0]]?.emit(TransportEvent.LinkUp(l.id, PeerRef(TransportId.SIM, peerName), incoming = true, authDigits = null))
        return l.id
    }

    fun isUp(link: LinkId): Boolean = links[link.value]?.up == true

    private fun upLinks(name: String) = links.values.count { it.up && (it.a == name || it.b == name) }

    internal fun send(from: SimTransport, link: LinkId, frame: ByteArray): Boolean {
        val l = links[link.value] ?: return false
        if (!l.up) return from.name in l.unaware
        val e = edge(l.a, l.b) ?: return false
        if (!e.up) return false
        if (frame.size > e.profile.maxFrame) { errors += IllegalStateException("oversized frame ${frame.size}"); return false }
        framesSent.incrementAndGet(); inspect?.invoke(frame)
        val to = if (l.a == from.name) l.b else l.a
        val p = e.profile
        if (rnd.nextDouble() * 100 < p.lossPct) return true
        val copies = if (rnd.nextDouble() * 100 < p.dupPct) 2 else 1
        repeat(copies) {
            val key = "${l.id.value}:${from.name}"
            val serialize = frame.size * 1000L / maxOf(1, p.bytesPerSec)
            val start = maxOf(sched.currentTime, busyUntil[key] ?: 0L)
            busyUntil[key] = start + serialize
            pendingEnds.getOrPut(key) { ArrayDeque() }.addLast(start + serialize)
            var d = (start - sched.currentTime) + serialize + p.latencyMs.first + (if (p.latencyMs.last > p.latencyMs.first) (rnd.nextDouble() * (p.latencyMs.last - p.latencyMs.first)).toLong() else 0L)
            if (rnd.nextDouble() * 100 < p.reorderPct) d += (rnd.nextDouble() * 1_000).toLong()
            netScope.launch { delay(d); if (l.up) transports[to]?.emit(TransportEvent.Frame(l.id, frame)) }
        }
        return true
    }
}

class SimTransport(private val net: SimNetwork, val name: String, override val id: TransportId = TransportId.SIM) : GroupTransport {
    override val capabilities = TransportCaps(32_000, true, if (id == TransportId.LAN) BandwidthClass.HIGH else BandwidthClass.MEDIUM)
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 100_000)
    override val events: Flow<TransportEvent> = _events.asSharedFlow()
    @Volatile var started = false
    @Volatile var local: LocalAdvert? = null
    @Volatile var accept: Set<GroupHint> = emptySet()
    /** The hint each peer was last discovered with (what a dialer presents when [SimNetwork.dialerPresentsPeerHint] is on). */
    internal val discovered = java.util.concurrent.ConcurrentHashMap<String, GroupHint>()
    @Volatile var mode = DutyMode.IDLE
    val discovering: Boolean get() = mode == DutyMode.DISCOVER_BURST || mode == DutyMode.DISCOVER_DUTY || mode == DutyMode.ALONE || mode == DutyMode.FULL

    internal fun emit(ev: TransportEvent) { _events.tryEmit(ev) }

    /** Adversarial tests: hands [ev] to the engine as if this transport produced it (a stranger's link and frames, no simulated peer). */
    fun injectForTest(ev: TransportEvent) = emit(ev)

    /** Virtual time the current duty mode began: the discovery windows of [inDiscoveryWindow] count from it. */
    private var modeSince = 0L
    private fun applyMode(m: DutyMode) { if (m != mode) { mode = m; modeSince = net.sched.currentTime } }
    fun inDiscoveryWindow(now: Long): Boolean {
        val period = when (mode) { DutyMode.DISCOVER_BURST -> 15_000L; DutyMode.DISCOVER_DUTY -> 30_000L; DutyMode.ALONE -> 60_000L; else -> return true }
        return (now - modeSince) % period < 8_000L
    }

    override suspend fun start(local: LocalAdvert, hints: Set<GroupHint>, mode: DutyMode) { this.local = local; accept = hints; applyMode(mode); started = mode != DutyMode.IDLE }
    override suspend fun setDutyMode(mode: DutyMode) { applyMode(mode) }
    /** Peers this transport was asked to dial (adversarial tests: whom does the engine send a sealed hello to). */
    val dialled = CopyOnWriteArrayList<String>()
    override suspend fun connect(peer: PeerRef) { dialled += peer.id; net.connect(this, peer.id) }
    override suspend fun send(link: LinkId, frame: ByteArray): Boolean {
        if (net.backPressure) {
            var waited = 0L
            while (net.queued(this, link) >= 64) {
                if (waited >= 5_000L) { net.closeLink(link); return false } // a peer that does not drain for 5 s is dropped
                delay(50); waited += 50
            }
        }
        return net.send(this, link, frame)
    }
    override suspend fun close(link: LinkId) { net.closeLink(link) }
    override suspend fun stop() { started = false; mode = DutyMode.IDLE; net.killNodeLinks(name, "stopped") } // real transports drop their links when stopped
}


class SimNode(val net: SimNetwork, val name: String, var skewMs: Long, val config: GroupConfig, nodeSeed: Long, audit: Boolean = true, planes: Int = 1, val failFast: Boolean = true, wrapCrypto: ((GroupCrypto) -> GroupCrypto)? = null) {
    /** Transport names: plane 0 is `name` (id SIM), plane 1 is `name~lan` (id LAN). Two planes model Nearby + LAN to the same peer. */
    val planeNames: List<String> = List(planes) { if (it == 0) name else "$name~lan" }
    val store = InMemoryGroupStore()
    val crypto: GroupCrypto = (if (audit) NonceAuditCrypto(JdkGroupCrypto(nodeSeed), net.nonceSeen) else JdkGroupCrypto(nodeSeed)).let { c -> wrapCrypto?.invoke(c) ?: c }
    lateinit var engine: GroupEngine
    lateinit var scope: CoroutineScope
    lateinit var transport: SimTransport
    lateinit var transports: List<SimTransport>
    var running = false
        private set
    val clock = Clock { net.wallNow(skewMs) }
    val repo: GroupRepository get() = engine
    val feed: GroupFeed get() = engine
    val id: MemberId get() = crypto.identity().memberId

    init { boot() }

    private fun boot() {
        scope = net.scopeFor()
        engine = GroupEngine(store, crypto, config.copy(failFast = failFast), clock) // the simulator fails fast; production isolates handler errors
        transports = planeNames.mapIndexed { i, n -> SimTransport(net, n, if (i == 0) TransportId.SIM else TransportId.LAN) }
        transport = transports[0]
        for (t in transports) net.transports[t.name] = t
        engine.attach(scope, transports, clock)
        running = true
        net.advance(10)
    }

    fun <T> exec(block: suspend () -> T): T = net.exec(this, block)

    /** Process death: coroutines stop, links drop, the unsynced tail of the event table is lost; keys, reservations and the identity survive. */
    fun crash(loseTail: Int = 0) {
        for (n in planeNames) net.killNodeLinks(n, "crash")
        scope.coroutineContext[Job]?.cancel()
        for (n in planeNames) net.transports.remove(n)
        store.dropTail(loseTail)
        running = false
    }

    fun restart() { check(!running); boot() }

    fun idle(): Boolean = running

    fun walk(path: List<GeoFix>, everyMs: Long) {
        scope.launch { for (p in path) { engine.onFix(p, 0.12, 25.0); delay(everyMs) } }
    }

    fun fix(lat: Double, lon: Double) = GeoFix(net.wallNow(skewMs), net.sched.currentTime, lat, lon, 5f)

    fun members(g: GroupId): List<Member> = exec { store.members(g) }
}
