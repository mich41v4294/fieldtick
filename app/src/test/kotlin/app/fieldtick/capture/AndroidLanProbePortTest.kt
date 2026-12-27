package app.fieldtick.capture

import app.fieldtick.detector.DiscoveredEndpoint
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * The detector-request LAN probe reads `GET /` over a plain socket: discovered hosts are IP addresses, and the app's
 * network security config refuses cleartext HttpURLConnection requests to them.
 */
class AndroidLanProbePortTest {

    @Test fun `reads status, headers and a capped body from a local HTTP service`() = runBlocking {
        val body = "{\"cpm\":17}" + "x".repeat(10_000)
        val request = AtomicReference("")
        // The probe's TCP-connect check takes the first connection; the GET comes on the second.
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            server.accept().close()
            server.accept().use { c ->
                val req = StringBuilder()
                val input = c.getInputStream()
                while (!req.endsWith("\r\n\r\n")) { val b = input.read(); if (b < 0) break; req.append(b.toChar()) }
                request.set(req.toString())
                c.getOutputStream().write("HTTP/1.1 200 OK\r\nServer: tiny\r\nContent-Type: application/json\r\n\r\n$body".toByteArray())
            }
        }
        server.use {
            val capture = AndroidLanProbePort(DiscoveredEndpoint.Lan("127.0.0.1", it.localPort, "_http._tcp", "geiger")).probe()
            val get = capture.probes.single { p -> p.kind == "http_get" }
            assertThat(get.error).isNull()
            assertThat(get.status).isEqualTo(200)
            assertThat(get.headers).containsEntry("Server", "tiny")
            assertThat(get.bodySample).startsWith("{\"cpm\":17}")
            assertThat(get.bodyBytes).isEqualTo(4096)
            assertThat(request.get()).startsWith("GET / HTTP/1.0\r\n")
            assertThat(request.get()).contains("Host: 127.0.0.1:${it.localPort}\r\n")
        }
    }

    @Test fun `a service that is not HTTP is reported, not misread`() = runBlocking {
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            server.accept().close()
            server.accept().use { c ->
                val req = StringBuilder()
                val input = c.getInputStream()
                while (!req.endsWith("\r\n\r\n")) { val b = input.read(); if (b < 0) break; req.append(b.toChar()) }
                c.getOutputStream().write("SSH-2.0-OpenSSH\r\n\r\n".toByteArray())
            }
        }
        server.use {
            val capture = AndroidLanProbePort(DiscoveredEndpoint.Lan("127.0.0.1", it.localPort, "_http._tcp", "x")).probe()
            val get = capture.probes.single { p -> p.kind == "http_get" }
            assertThat(get.status).isNull()
            assertThat(get.error).isEqualTo("not an HTTP response")
        }
    }

    @Test fun `addresses outside the local network are not contacted`() = runBlocking {
        val capture = AndroidLanProbePort(DiscoveredEndpoint.Lan("8.8.8.8", 80, "_http._tcp", "x")).probe()
        assertThat(capture.probes.single().error).isEqualTo("not a local-network address")
    }
}
