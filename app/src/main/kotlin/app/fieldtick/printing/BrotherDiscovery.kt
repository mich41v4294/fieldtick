package app.fieldtick.printing

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import app.fieldtick.brother.BrotherModel
import app.fieldtick.lan.LocalNetworkPermission
import app.fieldtick.lan.NsdDiscoveryHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A Brother printer seen on the network by mDNS. [model] is a guess from its name (null = pick it by hand). */
data class BrotherCandidate(val name: String, val host: String, val port: Int, val model: BrotherModel?)

/**
 * Finds Brother printers on the local network with mDNS / NSD. Brother label printers advertise the raw print service
 * `_pdl-datastream._tcp` (port 9100) and usually `_printer._tcp` / `_ipp._tcp` as well; all three are browsed, and
 * every answer is filtered to Brother devices (by name or TXT record). On Android 17 the system picker is used where
 * the permission is not granted, so scanning needs no extra permission (see [NsdDiscoveryHelper]).
 *
 * Discovery runs only while [start] is active (the "Find on Wi-Fi" button), never in the background.
 */
class BrotherDiscovery(context: Context, private val helper: NsdDiscoveryHelper? = NsdDiscoveryHelper.fromContext(context)) {
    private val _found = MutableStateFlow<List<BrotherCandidate>>(emptyList())
    val found: StateFlow<List<BrotherCandidate>> = _found
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning
    private val listeners = HashMap<String, NsdManager.DiscoveryListener>()

    val available: Boolean get() = helper != null

    @Synchronized
    fun start() {
        val nsd = helper ?: return
        if (_scanning.value) return
        _found.value = emptyList()
        _scanning.value = true
        // On Android 17 every browse request shows the system picker: ask once (the raw print service), not three times.
        for (type in if (needsPicker()) SERVICE_TYPES.take(1) else SERVICE_TYPES) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
                override fun onDiscoveryStarted(serviceType: String?) = Unit
                override fun onDiscoveryStopped(serviceType: String?) = Unit
                override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                    serviceInfo?.let { resolve(nsd, it, type) }
                }
                override fun onServiceLost(serviceInfo: NsdServiceInfo?) = Unit
            }
            listeners[type] = listener
            runCatching { nsd.startDiscovery(type, listener) }
        }
    }

    @Synchronized
    fun stop() {
        val nsd = helper
        if (nsd != null) for ((_, l) in listeners) nsd.stopDiscovery(l)
        listeners.clear()
        _scanning.value = false
    }

    private fun resolve(nsd: NsdDiscoveryHelper, info: NsdServiceInfo, type: String) {
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) { serviceInfo?.let { add(it) } }
            override fun onServiceResolved(serviceInfo: NsdServiceInfo?) { serviceInfo?.let { add(it) } }
        })
    }

    private fun add(info: NsdServiceInfo) {
        val ep = NsdDiscoveryHelper.toEndpoint(info) ?: return
        val c = candidateOf(ep.serviceName, ep.host, ep.serviceType, ep.port, ep.txt) ?: return
        synchronized(this) {
            if (_found.value.none { it.host == c.host }) _found.value = _found.value + c
        }
    }

    companion object {
        val SERVICE_TYPES = listOf("_pdl-datastream._tcp", "_printer._tcp", "_ipp._tcp")

        /**
         * Turns a resolved mDNS answer into a candidate, or null when it is not a Brother device. The print port is
         * always 9100 (the advertised port of `_printer` is the LPD one and of `_ipp` the IPP one).
         */
        fun candidateOf(serviceName: String?, host: String, serviceType: String?, port: Int, txt: Map<String, String>): BrotherCandidate? {
            val name = serviceName.orEmpty()
            val txtText = txt.values.joinToString(" ")
            val brother = name.contains("brother", ignoreCase = true) || txtText.contains("brother", ignoreCase = true) ||
                BrotherModel.fromName(name) != null || BrotherModel.fromName(txt["ty"] ?: txt["product"]) != null
            if (!brother || host.isBlank()) return null
            val model = BrotherModel.fromName(name) ?: BrotherModel.fromName(txt["ty"]) ?: BrotherModel.fromName(txt["product"]?.trim('(', ')'))
            val rawPort = if (serviceType?.startsWith("_pdl-datastream") == true && port > 0) port else BrotherModel.RAW_PORT
            return BrotherCandidate(name.ifBlank { host }, host, rawPort, model)
        }

        /** True when scanning would need the user to see the system picker first (Android 17 without the permission). */
        fun needsPicker(sdkInt: Int = android.os.Build.VERSION.SDK_INT): Boolean = LocalNetworkPermission.shouldUseNsdPicker(sdkInt)
    }
}
