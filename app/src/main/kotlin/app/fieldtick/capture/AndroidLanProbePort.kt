package app.fieldtick.capture

import app.fieldtick.detector.DiscoveredEndpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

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
        if (reachable.isSuccess && httpLike) probes += httpGet(addr, endpoint.port)
        base.copy(probes = probes)
    }

    /**
     * One `GET /` over a plain socket. Not HttpURLConnection: the app's network security config forbids cleartext HTTP
     * to everything but `*.local`, and discovered hosts are IP addresses, so that request would always fail. A raw
     * socket is not subject to the cleartext policy; the address was checked to be local above.
     */
    private fun httpGet(addr: InetAddress, port: Int): LanProbe {
        val target = "http://host:$port/"
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(addr, port), 3_000)
                s.soTimeout = 4_000
                val hostHeader = if (addr is Inet6Address) "[${addr.hostAddress?.substringBefore('%')}]" else addr.hostAddress
                s.getOutputStream().apply {
                    write("GET / HTTP/1.0\r\nHost: $hostHeader:$port\r\nAccept: */*\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    flush()
                }
                parseResponse(target, readAtMost(s.getInputStream(), MAX_HEAD + MAX_BODY))
            }
        } catch (e: Exception) {
            LanProbe("http_get", target, error = e.message?.take(80) ?: e::class.simpleName)
        }
    }

    private companion object {
        const val MAX_BODY = 4096
        const val MAX_HEAD = 8192

        fun readAtMost(input: InputStream, max: Int): ByteArray {
            val buf = ByteArray(max)
            var n = 0
            try {
                while (n < max) { val r = input.read(buf, n, max - n); if (r < 0) break; n += r }
            } catch (e: SocketTimeoutException) {
                if (n == 0) throw e // nothing at all; otherwise keep what came before the server went quiet
            }
            return buf.copyOf(n)
        }

        /** Status line, headers (values joined, 200 chars at most) and up to [MAX_BODY] bytes of body. */
        fun parseResponse(target: String, raw: ByteArray): LanProbe {
            val sep = indexOf(raw, "\r\n\r\n".toByteArray())
            val headEnd = if (sep >= 0) sep else minOf(raw.size, MAX_HEAD)
            val lines = String(raw, 0, headEnd, Charsets.ISO_8859_1).split("\r\n")
            val status = Regex("""^HTTP/\d(?:\.\d)?\s+(\d{3})""").find(lines.first())?.groupValues?.get(1)?.toInt()
                ?: return LanProbe("http_get", target, error = "not an HTTP response")
            val headers = LinkedHashMap<String, String>()
            for (line in lines.drop(1)) {
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val key = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                headers[key] = (headers[key]?.let { "$it, $value" } ?: value).take(200)
            }
            val bodyStart = if (sep >= 0) sep + 4 else raw.size
            val n = (raw.size - bodyStart).coerceIn(0, MAX_BODY)
            return LanProbe("http_get", target, status, headers, String(raw, bodyStart, n, Charsets.UTF_8), n)
        }

        private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
            outer@ for (i in 0..haystack.size - needle.size) {
                for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
                return i
            }
            return -1
        }
    }
}
