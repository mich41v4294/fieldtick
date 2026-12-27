package app.fieldtick.capture

import app.fieldtick.detector.DiscoveredEndpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * LAN probe: the mDNS record already learned plus at most one TCP connect and one HTTP GET of `/` (HTTP-looking
 * services only). Private/link-local addresses only, 4 KiB of body at most, nothing is sent except the GET line.
 */
class AndroidLanProbePort(private val endpoint: DiscoveredEndpoint.Lan) : LanProbePort {
    override suspend fun probe(): LanCapture = withContext(Dispatchers.IO) {
        val base = LanCapture(endpoint.host, endpoint.port, endpoint.serviceType, endpoint.serviceName, endpoint.txt)
        val addr = runCatching { InetAddress.getByName(endpoint.host) }.getOrNull()
        if (addr == null || !(addr.isSiteLocalAddress || addr.isLinkLocalAddress || addr.isLoopbackAddress)) {
            return@withContext base.copy(probes = listOf(LanProbe("tcp_connect", "host:${endpoint.port}", error = "not a local-network address")))
        }
        val probes = ArrayList<LanProbe>()
        val reachable = runCatching { Socket().use { it.connect(InetSocketAddress(addr, endpoint.port), 3_000) } }
        probes += LanProbe("tcp_connect", "host:${endpoint.port}", status = if (reachable.isSuccess) 1 else 0, error = reachable.exceptionOrNull()?.message?.take(80))
        val httpLike = endpoint.serviceType?.contains("http", ignoreCase = true) == true || endpoint.port in setOf(80, 8080, 8000, 8888)
        if (reachable.isSuccess && httpLike) probes += httpGet(endpoint.host, endpoint.port)
        base.copy(probes = probes)
    }

    private fun httpGet(host: String, port: Int): LanProbe {
        val target = "http://host:$port/"
        return try {
            val c = URL("http://$host:$port/").openConnection() as HttpURLConnection
            c.connectTimeout = 3_000; c.readTimeout = 4_000; c.instanceFollowRedirects = false
            c.requestMethod = "GET"
            val status = c.responseCode
            val headers = c.headerFields.filterKeys { it != null }.mapValues { it.value.joinToString(", ").take(200) }
            val stream = (if (status >= 400) c.errorStream else c.inputStream)
            val buf = ByteArray(MAX_BODY)
            var n = 0
            stream?.use { s -> while (n < MAX_BODY) { val r = s.read(buf, n, MAX_BODY - n); if (r < 0) break; n += r } }
            c.disconnect()
            LanProbe("http_get", target, status, headers, String(buf, 0, n, Charsets.UTF_8), n)
        } catch (e: Exception) {
            LanProbe("http_get", target, error = e.message?.take(80) ?: e::class.simpleName)
        }
    }

    private companion object { const val MAX_BODY = 4096 }
}
