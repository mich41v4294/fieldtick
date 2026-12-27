package app.fieldtick.wear

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import java.net.Inet4Address
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A watch found on the local network through mDNS. */
data class WatchAdbEndpoint(val name: String, val host: String, val port: Int)

/**
 * mDNS discovery of Wireless debugging services on the Wi-Fi network: `_adb-tls-pairing._tcp` (the
 * pairing screen is open on the watch) or `_adb-tls-connect._tcp` (Wireless debugging is on; the port
 * changes every time it is toggled, which is why it is discovered instead of typed). Resolution runs
 * one service at a time (NsdManager refuses concurrent resolves). Manual host:port entry stays
 * available in the UI, since mDNS is blocked on some networks.
 */
internal class WatchAdbDiscovery(context: Context, private val serviceType: String) {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
    private val _found = MutableStateFlow<List<WatchAdbEndpoint>>(emptyList())
    val found: StateFlow<List<WatchAdbEndpoint>> = _found.asStateFlow()

    /** Discovery could not start (no mDNS, permission denied): the UI points at manual entry. */
    private val _failed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    private var listener: NsdManager.DiscoveryListener? = null
    private val pending = ConcurrentLinkedQueue<NsdServiceInfo>()
    private var resolving = false

    @Synchronized
    fun start() {
        if (listener != null || nsd == null) {
            if (nsd == null) _failed.value = true
            return
        }
        _failed.value = false
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit

            override fun onServiceFound(service: NsdServiceInfo) {
                pending.add(service)
                resolveNext()
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                _found.update { list -> list.filterNot { it.name == service.serviceName } }
            }

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "mDNS discovery of $serviceType failed to start ($errorCode)")
                _failed.value = true
                synchronized(this@WatchAdbDiscovery) { listener = null }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        listener = l
        runCatching { nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure {
            Log.w(TAG, "mDNS discovery refused", it)
            _failed.value = true
            listener = null
        }
    }

    @Synchronized
    fun stop() {
        val l = listener ?: return
        listener = null
        pending.clear()
        resolving = false
        runCatching { nsd?.stopServiceDiscovery(l) }
        _found.value = emptyList()
    }

    @Suppress("DEPRECATION")
    @Synchronized
    private fun resolveNext() {
        if (resolving) return
        val next = pending.poll() ?: return
        resolving = true
        // resolveService is deprecated from API 34 but is the one API available on every supported release (minSdk 31).
        runCatching {
            nsd?.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "resolve of ${serviceInfo.serviceName} failed ($errorCode)")
                    done()
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    @Suppress("DEPRECATION") val address = serviceInfo.host
                    // Prefer IPv4: link-local IPv6 needs a scope id the socket layer cannot always supply.
                    val host = (address as? Inet4Address)?.hostAddress ?: address?.hostAddress
                    if (host != null) {
                        val endpoint = WatchAdbEndpoint(serviceInfo.serviceName, host.substringBefore('%'), serviceInfo.port)
                        _found.update { list -> list.filterNot { it.name == endpoint.name } + endpoint }
                    }
                    done()
                }
            })
        }.onFailure {
            Log.w(TAG, "resolve refused", it)
            done()
        }
    }

    @Synchronized
    private fun done() {
        resolving = false
        resolveNext()
    }

    companion object {
        private const val TAG = "FieldTick"
        const val TYPE_PAIRING = "_adb-tls-pairing._tcp."
        const val TYPE_CONNECT = "_adb-tls-connect._tcp."
    }
}
