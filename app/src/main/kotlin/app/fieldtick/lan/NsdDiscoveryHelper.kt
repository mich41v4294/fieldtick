package app.fieldtick.lan

import android.content.Context
import android.net.nsd.DiscoveryRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import app.fieldtick.detector.DiscoveredEndpoint
import java.util.concurrent.Executor

/**
 * Mode chosen by [NsdDiscoveryHelper] depending on API level.
 */
enum class NsdDiscoveryMode {
    /** API ≥ 37: `DiscoveryRequest` with `FLAG_SHOW_PICKER` (avoids needing `ACCESS_LOCAL_NETWORK`). */
    PICKER_API_37,
    /** API ≤ 36: standard `NsdManager.discoverServices(serviceType, PROTOCOL_DNS_SD, listener)`. */
    LEGACY_DISCOVERY,
}

/** Injectable platform facade so API 36 vs 37 gating is unit-testable without real mDNS. */
interface NsdDiscoveryBackend {
    fun discoverWithPicker(serviceType: String, executor: Executor, listener: NsdManager.DiscoveryListener)
    fun discoverLegacy(serviceType: String, listener: NsdManager.DiscoveryListener)
    fun stop(listener: NsdManager.DiscoveryListener)
    /** Resolves a found service; simple fakes can resolve synchronously by default. */
    fun resolveService(serviceInfo: NsdServiceInfo, listener: NsdManager.ResolveListener) {
        listener.onServiceResolved(serviceInfo)
    }
}

/**
 * mDNS / NSD discovery helper that gates `DiscoveryRequest.FLAG_SHOW_PICKER` on `SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN`
 * and falls back to standard DNS-SD discovery on API ≤ 36.
 */
class NsdDiscoveryHelper(
    private val backend: NsdDiscoveryBackend,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    private val executor: Executor = Executor { it.run() },
) {
    /** The discovery mode selected for [sdkInt]. */
    val mode: NsdDiscoveryMode
        get() = if (LocalNetworkPermission.shouldUseNsdPicker(sdkInt)) {
            NsdDiscoveryMode.PICKER_API_37
        } else {
            NsdDiscoveryMode.LEGACY_DISCOVERY
        }

    /** Starts discovery for [serviceType] (e.g. `"_http._tcp"`) using the API-appropriate path. */
    fun startDiscovery(
        serviceType: String,
        listener: NsdManager.DiscoveryListener,
    ): NsdDiscoveryMode {
        val chosen = mode
        when (chosen) {
            NsdDiscoveryMode.PICKER_API_37 -> backend.discoverWithPicker(serviceType, executor, listener)
            NsdDiscoveryMode.LEGACY_DISCOVERY -> backend.discoverLegacy(serviceType, listener)
        }
        return chosen
    }

    /** Resolves a discovered service before its host and port are exposed to the UI. */
    fun resolveService(serviceInfo: NsdServiceInfo, listener: NsdManager.ResolveListener) {
        backend.resolveService(serviceInfo, listener)
    }

    /** Stops an active discovery session. */
    fun stopDiscovery(listener: NsdManager.DiscoveryListener) {
        runCatching { backend.stop(listener) }
    }

    companion object {
        /** Creates an [NsdDiscoveryHelper] backed by Android's [NsdManager]. */
        fun fromContext(context: Context): NsdDiscoveryHelper? {
            val nsd = context.getSystemService(NsdManager::class.java) ?: return null
            return NsdDiscoveryHelper(AndroidNsdBackend(nsd))
        }

        /** Builds an API 37 `DiscoveryRequest` with [DiscoveryRequest.FLAG_SHOW_PICKER]. */
        @RequiresApi(Build.VERSION_CODES.CINNAMON_BUN)
        fun buildPickerRequest(serviceType: String): DiscoveryRequest =
            DiscoveryRequest.Builder(serviceType)
                .setFlags(DiscoveryRequest.FLAG_SHOW_PICKER)
                .build()

        /** Converts a resolved [NsdServiceInfo] into a [DiscoveredEndpoint.Lan]. */
        @Suppress("DEPRECATION")
        fun toEndpoint(info: NsdServiceInfo): DiscoveredEndpoint.Lan? {
            val host = info.host?.hostAddress ?: return null
            val txt = info.attributes.mapValues { (_, bytes) ->
                bytes?.let { String(it, Charsets.UTF_8) }.orEmpty()
            }
            return DiscoveredEndpoint.Lan(
                host = host,
                port = info.port,
                serviceType = info.serviceType,
                serviceName = info.serviceName,
                txt = txt,
            )
        }
    }
}

private class AndroidNsdBackend(private val nsd: NsdManager) : NsdDiscoveryBackend {
    @RequiresApi(Build.VERSION_CODES.CINNAMON_BUN)
    override fun discoverWithPicker(
        serviceType: String,
        executor: Executor,
        listener: NsdManager.DiscoveryListener,
    ) {
        val request = NsdDiscoveryHelper.buildPickerRequest(serviceType)
        nsd.discoverServices(request, executor, listener)
    }

    override fun discoverLegacy(serviceType: String, listener: NsdManager.DiscoveryListener) {
        nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    override fun stop(listener: NsdManager.DiscoveryListener) {
        nsd.stopServiceDiscovery(listener)
    }

    override fun resolveService(serviceInfo: NsdServiceInfo, listener: NsdManager.ResolveListener) {
        nsd.resolveService(serviceInfo, listener)
    }
}
