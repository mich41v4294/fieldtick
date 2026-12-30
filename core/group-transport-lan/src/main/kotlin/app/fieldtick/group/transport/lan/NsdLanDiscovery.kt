package app.fieldtick.group.transport.lan

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import app.fieldtick.codec.Hex
import app.fieldtick.group.GroupHint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * mDNS discovery through [NsdManager]: service type `_fieldtick-grp._tcp`, instance name `ft-<hint16hex>` (the rotating
 * hint only, no names), the member tag in the TXT attribute `mh=<hex8>`.
 *
 * `NsdManager.resolveService` is single-flight and returns FAILURE_ALREADY_ACTIVE when two resolves overlap (flaky before
 * API 34), so resolves go through one queue and are retried. Android appends " (2)" to a clashing instance name; only the
 * `ft-<16 hex>` prefix is read.
 */
class NsdLanDiscovery(
    private val nsd: NsdManager,
    private val io: CoroutineDispatcher = Dispatchers.Default,
    private val diagnostics: LanDiagnostics? = null,
) : LanDiscovery {
    private val scope = CoroutineScope(SupervisorJob() + io)
    private val _peers = MutableSharedFlow<LanPeerAd>(extraBufferCapacity = 128)
    override val peers: Flow<LanPeerAd> = _peers.asSharedFlow()

    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val resolveQueue = Channel<NsdServiceInfo>(capacity = 64)

    init {
        scope.launch { for (info in resolveQueue) resolveWithRetry(info) }
    }

    @Synchronized
    override fun startAdvertising(ad: LanBeacon) {
        stopAdvertising()
        val info = NsdServiceInfo().apply {
            serviceName = SERVICE_PREFIX + Hex.encode(ad.hint.bytes)
            serviceType = SERVICE_TYPE
            port = ad.port
            setAttribute("mh", Hex.encode(ad.memberHint))
            setAttribute("v", "1")
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                diagnostics?.log("NSD registration failed (code $errorCode)")
            }
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                diagnostics?.throttled("nsd-reg", 5 * 60_000) { "NSD service registered on port ${serviceInfo.port}" }
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
        }
        registration = l
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { diagnostics?.log("NSD registration refused: ${LanDiagnostics.describe(it)}") }
    }

    @Synchronized
    override fun stopAdvertising() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
    }

    @Synchronized
    override fun startDiscovery() {
        if (discovery != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                synchronized(this@NsdLanDiscovery) { discovery = null }
                diagnostics?.throttled("nsd-disc-fail") { "NSD discovery failed (code $errorCode)" }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceName.startsWith(SERVICE_PREFIX)) resolveQueue.trySend(serviceInfo)
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
        }
        discovery = l
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure {
            discovery = null
            diagnostics?.throttled("nsd-disc-refused") { "NSD discovery refused: ${LanDiagnostics.describe(it)}" }
        }
    }

    @Synchronized
    override fun stopDiscovery() {
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discovery = null
    }

    override fun close() {
        stopAdvertising(); stopDiscovery(); resolveQueue.close(); scope.cancel()
    }

    private suspend fun resolveWithRetry(found: NsdServiceInfo) {
        repeat(MAX_RESOLVE_ATTEMPTS) { attempt ->
            val done = CompletableDeferred<Int>() // RESOLVED, else the error code
            val listener = object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { done.complete(errorCode) }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    publish(serviceInfo)
                    done.complete(RESOLVED)
                }
            }
            @Suppress("DEPRECATION")
            val started = runCatching { nsd.resolveService(found, listener) }.isSuccess
            if (!started) return
            // null = timed out (retried). It used to be "?: -1" with null also meaning "resolved", so a resolved service was resolved
            // and published again up to three times
            val code = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { done.await() }
            if (code == RESOLVED) return
            if (code != null && code != NsdManager.FAILURE_ALREADY_ACTIVE) return
            delay(RESOLVE_RETRY_MS * (attempt + 1))
        }
    }

    private fun publish(info: NsdServiceInfo) {
        val ad = toAd(info) ?: return
        _peers.tryEmit(ad)
    }

    private fun toAd(info: NsdServiceInfo): LanPeerAd? {
        val hint = parseInstanceName(info.serviceName) ?: return null
        val mh = info.attributes["mh"]?.let { runCatching { Hex.decode(String(it, Charsets.US_ASCII)) }.getOrNull() } ?: return null
        if (mh.size != 4) return null
        @Suppress("DEPRECATION")
        val addresses = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) info.hostAddresses.orEmpty() else listOfNotNull(info.host)
        // private IPv4 first; an IPv6 link-local keeps its scope (it used to be stripped, which made it undialable)
        val host = LanInterfaces.preferredHost(addresses) ?: return null
        if (info.port !in 1..65_535) return null
        diagnostics?.throttled("nsd-heard:$host") { "NSD found $host:${info.port} group ${LanDiagnostics.shortHint(hint.bytes)}" }
        return LanPeerAd(host, info.port, hint, mh)
    }

    companion object {
        const val SERVICE_TYPE = "_fieldtick-grp._tcp."
        const val SERVICE_PREFIX = "ft-"
        private const val MAX_RESOLVE_ATTEMPTS = 3
        private const val RESOLVED = Int.MIN_VALUE
        private const val RESOLVE_TIMEOUT_MS = 6_000L
        private const val RESOLVE_RETRY_MS = 400L
        private val NAME = Regex("^ft-([0-9a-f]{16})(?: \\(\\d+\\))?$")

        /** Hint from an NSD instance name; tolerates Android's " (2)" de-duplication suffix. Null for anything else. */
        fun parseInstanceName(name: String): GroupHint? =
            NAME.matchEntire(name)?.let { GroupHint(Hex.decode(it.groupValues[1])) }
    }
}
