package app.fieldtick.group.transport.nearby

import app.fieldtick.group.BandwidthClass
import app.fieldtick.group.DutyMode
import app.fieldtick.group.GroupHint
import app.fieldtick.group.GroupTransport
import app.fieldtick.group.LinkId
import app.fieldtick.group.LocalAdvert
import app.fieldtick.group.PeerRef
import app.fieldtick.group.TransportCaps
import app.fieldtick.group.TransportEvent
import app.fieldtick.group.TransportId
import app.fieldtick.group.TransportStatus
import app.fieldtick.group.TransportStatus.Unavailable.Reason
import app.fieldtick.model.backoff.ExponentialBackoff
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** Tunables of the Nearby transport; defaults are the design 3.2 / 3.6 values. */
data class NearbyConfig(
    /** Nearby is reliable at about 3-4 simultaneous links in cluster mode. */
    val maxLinks: Int = 4,
    val discoverOnMs: Long = 8_000,
    val burstOffMs: Long = 7_000,
    val dutyOffMs: Long = 22_000,
    /** Alone for over 10 minutes (design 3.4): 8 s on, 52 s off. */
    val aloneOffMs: Long = 52_000,
    val sendTimeoutMs: Long = 5_000,
    /** A connection request that is not resolved by Nearby within this time is abandoned. */
    val connectTimeoutMs: Long = 30_000,
    /** A link that stayed up this long resets that endpoint's reconnect backoff. */
    val healthyMs: Long = 10_000,
    /** The same endpoint is not announced to the core more often than this (discovery restarts re-find everything). */
    val reannounceMs: Long = 5_000,
    /**
     * FULL mode (invite or join open) restarts discovery after this long, then backs off by half each time up to
     * [fullRediscoverMaxMs]. Nearby keeps reporting an endpoint it found with its old info: a joiner that re-advertises under its
     * cached endpoint id with a join hint was seen only at Play services' own discovery switch, minutes later (G-1).
     */
    val fullRediscoverMs: Long = 30_000,
    val fullRediscoverMaxMs: Long = 120_000,
)

/**
 * Group transport over Google Nearby Connections (design 3.2): Strategy.P2P_CLUSTER, every phone advertises and
 * discovers, BYTES payloads only.
 *
 * Privacy: the advertised endpoint info is [EndpointInfo] (rotating hint tags, no names, no group id). Incoming
 * connections are accepted only when the endpoint info carries a hint in `hints`; strangers are rejected. Nearby's own
 * authentication digits are surfaced in `LinkUp` for the join flow but otherwise ignored: authentication is ours (3.4).
 *
 * Failure surfaces through [status]: missing Play services (GrapheneOS without it), an unusable Nearby API, missing
 * permissions, Bluetooth or location switched off. The UI then offers the local-network transport.
 *
 * Duty cycle (3.6): advertising stays on in every mode except IDLE; discovery is off, 8 s on / 7 s off (burst), 8 s on /
 * 22 s off (duty) or continuous (FULL). The design's third cycle (8 s on / 52 s off when alone for over 10 minutes) has no
 * [DutyMode]; see GROUP_MODE.md implementation notes.
 */
class NearbyConnectionsTransport(
    private val backend: NearbyBackend,
    private val playServices: PlayServicesCheck,
    private val missingPermissions: () -> List<String>,
    private val config: NearbyConfig = NearbyConfig(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
) : GroupTransport, NearbyListener {

    override val id: TransportId = TransportId.NEARBY
    override val capabilities = TransportCaps(maxFrameBytes = MAX_FRAME, lowPowerCapable = true, bandwidthClass = BandwidthClass.LOW)

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 512)
    override val events: Flow<TransportEvent> = _events.asSharedFlow()

    private val _status = MutableStateFlow<TransportStatus>(TransportStatus.Stopped)
    override val status: StateFlow<TransportStatus> = _status.asStateFlow()

    private enum class Phase { FOUND, REQUESTING, ACCEPTING, CONNECTED }

    private class Endpoint(val id: String) {
        var info: EndpointInfo? = null
        /** The hint this endpoint advertised when discovered; presented in our connection request (the [GroupTransport.connect] contract). */
        var foundHint: ByteArray? = null
        /** Bumped on every phase change: a timer armed for one attempt must not act on a later one. */
        var epoch = 0L
        var phase = Phase.FOUND
            set(v) { field = v; epoch++ }
        var incoming = false
        var authDigits: String? = null
        var link: LinkId? = null
        var connectedAt = 0L
        var lastAnnouncedAt: Long? = null
        var requestedAt = 0L
        var notBefore = 0L
        val backoff = ExponentialBackoff()
    }

    private val startLock = Mutex()
    private var scope: CoroutineScope? = null
    private var dutyJob: Job? = null
    /** The mode [dutyJob] runs for: a FULL-mode rediscovery loop survives a repeated [start] in FULL mode. */
    private var dutyJobMode: DutyMode? = null
    private var local: LocalAdvert? = null
    @Volatile private var hints: Set<GroupHint> = emptySet()
    private var mode: DutyMode = DutyMode.IDLE
    private var advertisingKey: Pair<EndpointInfo, Boolean>? = null
    private var discovering = false

    private val endpoints = HashMap<String, Endpoint>() // guarded by itself
    private var linkCounter = 0L

    init { backend.listener = this }

    // --- lifecycle -----------------------------------------------------------------------------------------------

    override suspend fun start(local: LocalAdvert, hints: Set<GroupHint>, mode: DutyMode) = startLock.withLock {
        val newHints = hints != this.hints
        val wasDiscovering = discovering && this.mode == DutyMode.FULL
        this.local = local
        this.hints = hints
        this.mode = mode
        if (!preflight()) return@withLock
        if (scope == null) scope = CoroutineScope(SupervisorJob() + dispatcher)
        applyMode()
        // An endpoint found before its hint was accepted was dropped, and Nearby does not report it again while discovery runs:
        // with new hints (an invite or join just opened) continuous discovery starts over so it is judged again (G-1).
        if (newHints && wasDiscovering && mode == DutyMode.FULL && discovering) restartDiscovery()
    }

    /** Returns true when Nearby can be started; otherwise publishes why. Re-run on every [start], so granting a permission and calling start again recovers. */
    private fun preflight(): Boolean {
        playServices.problem()?.let {
            _status.value = TransportStatus.Unavailable(Reason.PLAY_SERVICES_MISSING, it)
            return false
        }
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            _status.value = TransportStatus.PermissionsMissing(missing)
            return false
        }
        return true
    }

    override suspend fun setDutyMode(mode: DutyMode) = startLock.withLock {
        this.mode = mode
        if (scope != null) applyMode()
    }

    private suspend fun applyMode() {
        val keepFullLoop = mode == DutyMode.FULL && dutyJobMode == DutyMode.FULL && dutyJob?.isActive == true
        if (!keepFullLoop) { dutyJob?.cancel(); dutyJob = null; dutyJobMode = null }
        val l = local ?: return
        val s = scope ?: return
        if (mode == DutyMode.IDLE) {
            stopRadios()
            _status.value = TransportStatus.Ready
            return
        }
        // Low-power (BLE) advertising unless a bulk phase asks for everything (FULL).
        val lowPowerAdv = mode != DutyMode.FULL
        val key = EndpointInfo(l.hint.bytes, l.memberHint) to lowPowerAdv
        if (advertisingKey != key) {
            if (advertisingKey != null) backend.stopAdvertising()
            advertisingKey = null
            val result = backend.startAdvertising(key.first.encode(), lowPowerAdv)
            if (!handleStart(result)) return
            advertisingKey = key
        }
        when (mode) {
            DutyMode.LOW_POWER_ADVERTISE -> stopDiscoveryNow()
            DutyMode.FULL -> {
                if (!discovering) { if (!handleStart(backend.startDiscovery(lowPower = false))) return; discovering = true }
                if (!keepFullLoop) { dutyJob = s.launch { fullRediscoverLoop() }; dutyJobMode = DutyMode.FULL }
            }
            DutyMode.DISCOVER_BURST -> dutyJob = s.launch { dutyLoop(config.burstOffMs) }
            DutyMode.DISCOVER_DUTY -> dutyJob = s.launch { dutyLoop(config.dutyOffMs) }
            DutyMode.ALONE -> dutyJob = s.launch { dutyLoop(config.aloneOffMs) }
            DutyMode.IDLE -> Unit
        }
        _status.value = TransportStatus.Ready // every failure above returned early with its own status
    }

    private suspend fun dutyLoop(offMs: Long) {
        while (currentCoroutineContextActive()) {
            if (!discovering) {
                if (!handleStart(backend.startDiscovery(lowPower = true))) return
                discovering = true
            }
            delay(config.discoverOnMs)
            stopDiscoveryNow()
            delay(offMs)
        }
    }

    /** FULL mode: discovery stays on, restarted now and then so changed endpoint infos are seen (see [NearbyConfig.fullRediscoverMs]). */
    private suspend fun fullRediscoverLoop() {
        var wait = config.fullRediscoverMs
        while (currentCoroutineContextActive()) {
            delay(wait)
            if (!restartDiscovery()) return
            wait = minOf(wait + wait / 2, config.fullRediscoverMaxMs)
        }
    }

    private suspend fun restartDiscovery(): Boolean {
        stopDiscoveryNow()
        if (!handleStart(backend.startDiscovery(lowPower = false))) return false
        discovering = true
        return true
    }

    private suspend fun currentCoroutineContextActive() = kotlin.coroutines.coroutineContext[Job]?.isActive != false

    private fun stopDiscoveryNow() {
        if (discovering) { runCatching { backend.stopDiscovery() }; discovering = false }
    }

    private fun stopRadios() {
        if (advertisingKey != null) { runCatching { backend.stopAdvertising() }; advertisingKey = null }
        stopDiscoveryNow()
    }

    /** Maps a start result to [status]; false when the radio did not start. ALREADY_ACTIVE counts as started. */
    private fun handleStart(r: NearbyResult): Boolean {
        if (r is NearbyResult.Ok) return true
        r as NearbyResult.Failed
        _status.value = when (r.failure) {
            NearbyFailure.ALREADY_ACTIVE -> return true
            NearbyFailure.MISSING_PERMISSION -> TransportStatus.PermissionsMissing(missingPermissions().ifEmpty { NearbyPermissions.required(sdkInt()) })
            NearbyFailure.API_UNAVAILABLE, NearbyFailure.TIMEOUT -> TransportStatus.Unavailable(Reason.NEARBY_API_UNAVAILABLE, r.message ?: "code ${r.code}")
            NearbyFailure.BLUETOOTH_OFF -> TransportStatus.Unavailable(Reason.BLUETOOTH_OFF)
            NearbyFailure.LOCATION_OFF -> TransportStatus.Unavailable(Reason.LOCATION_OFF)
            NearbyFailure.NO_NETWORK -> TransportStatus.Unavailable(Reason.NO_NETWORK)
            NearbyFailure.OTHER -> TransportStatus.Unavailable(Reason.FAILED, r.message ?: "code ${r.code}")
        }
        return false
    }

    private fun sdkInt(): Int = android.os.Build.VERSION.SDK_INT

    override suspend fun stop() = startLock.withLock {
        dutyJob?.cancel(); dutyJob = null; dutyJobMode = null
        stopRadios()
        runCatching { backend.stopAll() }
        val dropped = synchronized(endpoints) {
            val links = endpoints.values.mapNotNull { it.link }
            endpoints.clear()
            links
        }
        dropped.forEach { _events.tryEmit(TransportEvent.LinkDown(it, "stopped")) }
        scope?.cancel(); scope = null
        local = null
        _status.value = TransportStatus.Stopped
    }

    // --- dialing -------------------------------------------------------------------------------------------------

    override suspend fun connect(peer: PeerRef) {
        val s = scope ?: return
        val l = local ?: return
        val now = nowMs()
        val ep = synchronized(endpoints) {
            val e = endpoints.getOrPut(peer.id) { Endpoint(peer.id) }
            if (e.phase != Phase.FOUND || now < e.notBefore) return
            if (endpoints.values.count { it.phase != Phase.FOUND } >= config.maxLinks) return
            e.phase = Phase.REQUESTING
            e.requestedAt = now
            e
        }
        // Present the hint the peer was discovered with (it accepts that one: it advertises it), else the one it last presented
        // to us; our own advert only for an endpoint we know nothing about. A phone advertises one hint but links for several.
        val (epoch, dialHint) = synchronized(endpoints) { ep.epoch to (ep.foundHint ?: ep.info?.hint ?: l.hint.bytes) }
        val info = EndpointInfo(dialHint, l.memberHint).encode()
        val result = backend.requestConnection(info, ep.id)
        if (result is NearbyResult.Failed && result.failure != NearbyFailure.ALREADY_ACTIVE) {
            connectionFailed(ep.id)
            return
        }
        s.launch {
            delay(config.connectTimeoutMs)
            // only the attempt this timer was armed for: a link that came up and dropped meanwhile may be in REQUESTING again
            val stuck = synchronized(endpoints) { endpoints[ep.id]?.takeIf { it.epoch == epoch && (it.phase == Phase.REQUESTING || it.phase == Phase.ACCEPTING) } != null }
            if (stuck) { runCatching { backend.disconnect(ep.id) }; connectionFailed(ep.id) }
        }
    }

    private fun connectionFailed(endpointId: String) {
        val delayMs = synchronized(endpoints) {
            val e = endpoints[endpointId] ?: return
            e.phase = Phase.FOUND
            e.link = null
            val d = e.backoff.next()
            e.notBefore = nowMs() + d
            d
        }
        scheduleReannounce(endpointId, delayMs)
    }

    /** After a failure or drop, tell the core the peer is (still) there once the backoff has elapsed: it decides whether to redial. */
    private fun scheduleReannounce(endpointId: String, delayMs: Long) {
        val s = scope ?: return
        s.launch {
            delay(delayMs)
            announce(endpointId, force = true)
        }
    }

    private fun announce(endpointId: String, force: Boolean = false) {
        val now = nowMs()
        val (info, hint) = synchronized(endpoints) {
            val e = endpoints[endpointId] ?: return
            if (e.phase != Phase.FOUND) return
            val i = e.info ?: return
            if (!force && e.lastAnnouncedAt?.let { now - it < config.reannounceMs } == true) return
            e.lastAnnouncedAt = now
            i to GroupHint(i.hint)
        }
        _events.tryEmit(TransportEvent.PeerFound(PeerRef(TransportId.NEARBY, endpointId, null), hint, info.memberHint))
    }

    // --- Nearby callbacks ----------------------------------------------------------------------------------------

    override fun onEndpointFound(endpointId: String, endpointInfo: ByteArray?) {
        val info = EndpointInfo.parse(endpointInfo) ?: return // another app's endpoint, or a future format
        if (GroupHint(info.hint) !in hints) return // a stranger or another group: not even announced
        synchronized(endpoints) { endpoints.getOrPut(endpointId) { Endpoint(endpointId) }.also { it.info = info; it.foundHint = info.hint } }
        announce(endpointId)
    }

    override fun onEndpointLost(endpointId: String) {
        synchronized(endpoints) {
            val e = endpoints[endpointId] ?: return
            if (e.phase == Phase.FOUND) endpoints.remove(endpointId)
        }
    }

    override fun onConnectionInitiated(endpointId: String, init: NearbyConnectionInit) {
        val s = scope ?: return
        val info = EndpointInfo.parse(init.endpointInfo)
        val accept = info != null && GroupHint(info.hint) in hints && synchronized(endpoints) {
            val e = endpoints.getOrPut(endpointId) { Endpoint(endpointId) }
            val others = endpoints.values.count { it !== e && it.phase != Phase.FOUND }
            if (others >= config.maxLinks) {
                false
            } else {
                e.info = info
                e.incoming = init.incoming
                e.authDigits = init.authDigits
                e.phase = Phase.ACCEPTING
                e.requestedAt = nowMs()
                true
            }
        }
        s.launch {
            if (accept) {
                val r = backend.acceptConnection(endpointId)
                if (r is NearbyResult.Failed && r.failure != NearbyFailure.ALREADY_ACTIVE) connectionFailed(endpointId)
            } else {
                backend.rejectConnection(endpointId)
                synchronized(endpoints) { endpoints[endpointId]?.takeIf { it.phase != Phase.CONNECTED }?.phase = Phase.FOUND }
            }
        }
    }

    override fun onConnectionResult(endpointId: String, accepted: Boolean, statusCode: Int) {
        if (!accepted) { connectionFailed(endpointId); return }
        val up = synchronized(endpoints) {
            val e = endpoints[endpointId] ?: return
            val link = LinkId("nb:$endpointId:${++linkCounter}")
            e.phase = Phase.CONNECTED
            e.link = link
            e.connectedAt = nowMs()
            TransportEvent.LinkUp(link, PeerRef(TransportId.NEARBY, endpointId, null), e.incoming, e.authDigits)
        }
        _events.tryEmit(up)
    }

    override fun onDisconnected(endpointId: String) { linkEnded(endpointId, "disconnected") }

    override fun onBytes(endpointId: String, bytes: ByteArray) {
        val link = synchronized(endpoints) { endpoints[endpointId]?.takeIf { it.phase == Phase.CONNECTED }?.link } ?: return
        if (bytes.size > MAX_FRAME) return
        _events.tryEmit(TransportEvent.Frame(link, bytes))
    }

    /** Emits LinkDown exactly once per link (callback and [close] may both fire) and schedules the rediscovery announce. */
    private fun linkEnded(endpointId: String, reason: String) {
        val now = nowMs()
        val (link, delayMs) = synchronized(endpoints) {
            val e = endpoints[endpointId] ?: return
            val l = e.link
            if (e.phase != Phase.CONNECTED || l == null) {
                // never got up: treat as a failed attempt
                if (e.phase != Phase.FOUND) { e.phase = Phase.FOUND; e.link = null }
                return@synchronized null to 0L
            }
            if (now - e.connectedAt >= config.healthyMs) e.backoff.reset()
            e.phase = Phase.FOUND
            e.link = null
            val d = e.backoff.next()
            e.notBefore = now + d
            l to d
        }
        if (link != null) {
            _events.tryEmit(TransportEvent.LinkDown(link, reason))
            scheduleReannounce(endpointId, delayMs)
        }
    }

    // --- data ----------------------------------------------------------------------------------------------------

    override suspend fun send(link: LinkId, frame: ByteArray): Boolean {
        if (frame.size > MAX_FRAME) return false
        val endpointId = synchronized(endpoints) { endpoints.values.firstOrNull { it.link == link && it.phase == Phase.CONNECTED }?.id } ?: return false
        val r = withTimeoutOrNull(config.sendTimeoutMs) { backend.sendBytes(endpointId, frame) }
        return r is NearbyResult.Ok
    }

    override suspend fun close(link: LinkId) {
        val endpointId = synchronized(endpoints) { endpoints.values.firstOrNull { it.link == link }?.id } ?: return
        runCatching { backend.disconnect(endpointId) }
        linkEnded(endpointId, "closed")
    }

    /** Nearby has no public bandwidth-upgrade request (ConnectionsClient 19.5.1); the medium upgrade is automatic. */
    override suspend fun requestHighBandwidth(link: LinkId) {}

    companion object {
        /** Design 3.1: 32 000 byte frames (Nearby's MAX_BYTES_DATA_SIZE is 32 768). */
        const val MAX_FRAME = 32_000
    }
}
