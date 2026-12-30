package app.fieldtick.brother

import app.fieldtick.model.FakeClock
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import kotlin.concurrent.thread

class BrotherPrinterClientTest {
    private val model = BrotherModel.QL_820NWB
    private val m62 = BrotherMedias.byId("ql-c62")!!
    private val page = RasterPage(BitImage.blank(696, 150))

    private fun frame(type: Int = 0, e1: Int = 0, e2: Int = 0, w: Int = 62, t: Int = 0x4A, l: Int = 0) =
        statusFrame(model, e1 = e1, e2 = e2, widthMm = w, typeCode = t, lengthMm = l, statusType = type)

    /** A printer that answers the status request and, once the Control-Z arrives, reports completion. */
    private fun printer(clock: FakeClock, reply: ByteArray = frame(), completion: List<ByteArray> = listOf(frame(type = 0x01), frame(type = 0x06))) =
        FakeLink(clock) { w, _ ->
            when {
                w.size == 3 && w[2].toInt() == 'S'.code -> listOf(reply)
                w.last().toInt() == 0x1A -> completion
                else -> emptyList()
            }
        }

    private fun client(link: PrinterLink, clock: FakeClock, requireStatus: Boolean = false) =
        BrotherPrinterClient(model, { link }, ClientTimeouts(statusMs = 1000, completionMs = 5000, pollMs = 250), requireStatus, nowMs = { clock.nowMs() })

    @Test fun happyPathChecksStatusSendsTheJobAndConfirmsCompletion() {
        val clock = FakeClock(wallMs = 1_000L)
        val link = printer(clock)
        val r = client(link, clock).print(m62, listOf(page), PrintOptions(compress = false))
        assertThat(r.confirmed).isTrue()
        assertThat(r.statusBefore!!.mediaWidthMm).isEqualTo(62)
        // Wire framing: reset (invalidate + init), then the status request, then the job (reset again + commands).
        val all = link.all()
        assertThat(all.copyOfRange(0, 402).all { it.toInt() == 0 || it.toInt() == 0x1B || it.toInt() == 0x40 }).isTrue()
        assertThat(link.writes[1].hex()).isEqualTo("1B 69 53")
        assertThat(link.writes.last().last().toInt()).isEqualTo(0x1A)
        assertThat(link.closed).isTrue()
    }

    @Test fun errorStatusStopsBeforeAnyDataIsSent() {
        for ((e2, expected) in listOf(0x10 to BrotherError.COVER_OPEN, 0x80 to BrotherError.SYSTEM_ERROR)) {
            val clock = FakeClock(wallMs = 1_000L)
            val link = printer(clock, reply = frame(e2 = e2))
            val ex = assertThrows(BrotherException::class.java) { client(link, clock).print(m62, listOf(page)) }
            val f = ex.failure as BrotherFailure.PrinterReported
            assertThat(f.errors).containsExactly(expected)
            assertThat(link.writes.size).isEqualTo(2) // reset + status request only
            assertThat(link.closed).isTrue()
        }
    }

    @Test fun wrongRollIsReportedWithWhatIsLoaded() {
        val clock = FakeClock(wallMs = 1_000L)
        val link = printer(clock, reply = frame(w = 29))
        val ex = assertThrows(BrotherException::class.java) { client(link, clock).print(m62, listOf(page)) }
        val f = ex.failure as BrotherFailure.WrongMedia
        assertThat(f.needed).isEqualTo(m62)
        assertThat((f.loaded as LoadedMedia.Known).media.id).isEqualTo("ql-c29")
        assertThat(link.writes.size).isEqualTo(2)
    }

    @Test fun noMediaIsAnErrorNotAWrongRoll() {
        val clock = FakeClock(wallMs = 1_000L)
        val link = printer(clock, reply = frame(w = 0, t = 0))
        val ex = assertThrows(BrotherException::class.java) { client(link, clock).print(m62, listOf(page)) }
        assertThat((ex.failure as BrotherFailure.PrinterReported).errors).containsExactly(BrotherError.NO_MEDIA)
    }

    @Test fun mediaCheckCanBeSkipped() {
        val clock = FakeClock(wallMs = 1_000L)
        val link = printer(clock, reply = frame(w = 29))
        val r = client(link, clock).print(m62, listOf(page), checkMedia = false)
        assertThat(r.confirmed).isTrue()
    }

    @Test fun silentWifiPrinterIsSentUnconfirmed() {
        val clock = FakeClock(wallMs = 1_000L)
        val link = FakeLink(clock) // never answers
        val r = client(link, clock, requireStatus = false).print(m62, listOf(page))
        assertThat(r.confirmed).isFalse()
        assertThat(r.statusBefore).isNull()
        assertThat(link.writes.last().last().toInt()).isEqualTo(0x1A)
    }

    @Test fun bluetoothRequiresAStatusReply() {
        val clock = FakeClock(wallMs = 1_000L)
        val link = FakeLink(clock)
        val ex = assertThrows(BrotherException::class.java) { client(link, clock, requireStatus = true).print(m62, listOf(page)) }
        assertThat(ex.failure).isEqualTo(BrotherFailure.NoStatus)
        assertThat(link.writes.size).isEqualTo(2)
    }

    @Test fun errorDuringPrintingIsReported() {
        val clock = FakeClock(wallMs = 1_000L)
        val link = printer(clock, completion = listOf(frame(type = 0x02, e1 = 0x04)))
        val ex = assertThrows(BrotherException::class.java) { client(link, clock).print(m62, listOf(page)) }
        assertThat((ex.failure as BrotherFailure.PrinterReported).errors).containsExactly(BrotherError.CUTTER_JAM)
    }

    @Test fun coverOpenedMidJobComesBackAsAnErrorStatusEvenWithoutTheErrorType() {
        val clock = FakeClock(wallMs = 1_000L)
        val link = printer(clock, completion = listOf(frame(type = 0x06, e2 = 0x10)))
        val ex = assertThrows(BrotherException::class.java) { client(link, clock).print(m62, listOf(page)) }
        assertThat((ex.failure as BrotherFailure.PrinterReported).errors).containsExactly(BrotherError.COVER_OPEN)
    }

    @Test fun completionStatusSplitAcrossReadsIsReassembled() {
        val clock = FakeClock(wallMs = 1_000L)
        val done = frame(type = 0x01)
        val link = printer(clock, completion = listOf(done.copyOfRange(0, 10), done.copyOfRange(10, 32)))
        assertThat(client(link, clock).print(m62, listOf(page)).confirmed).isTrue()
    }

    @Test fun printerThatNeverCompletesTimesOutWhenStatusIsRequiredElseCountsAsSent() {
        val clock = FakeClock(wallMs = 1_000L)
        val noDone = printer(clock, completion = emptyList())
        assertThat(client(noDone, clock).print(m62, listOf(page)).confirmed).isFalse()
        val clock2 = FakeClock(wallMs = 1_000L)
        val strict = printer(clock2, completion = emptyList())
        val ex = assertThrows(BrotherException::class.java) { client(strict, clock2, requireStatus = true).print(m62, listOf(page)) }
        assertThat(ex.failure).isEqualTo(BrotherFailure.TimedOut("completion"))
    }

    @Test fun dropWhileSendingIsADisconnect() {
        val clock = FakeClock(wallMs = 1_000L)
        val link = printer(clock).also { it.failWritesAfter = 2 }
        val ex = assertThrows(BrotherException::class.java) { client(link, clock).print(m62, listOf(page)) }
        assertThat(ex.failure).isInstanceOf(BrotherFailure.Disconnected::class.java)
        assertThat(link.closed).isTrue()
        val eof = FakeLink(clock).also { it.eofOnRead = true }
        val ex2 = assertThrows(BrotherException::class.java) { client(eof, clock).queryStatus() }
        assertThat(ex2.failure).isInstanceOf(BrotherFailure.Disconnected::class.java)
    }

    @Test fun openFailuresMapToFailures() {
        val c = BrotherPrinterClient(model, { throw IOException("No route to host") })
        assertThat((assertThrows(BrotherException::class.java) { c.queryStatus() }.failure as BrotherFailure.Unreachable).detail).contains("No route")
        val denied = BrotherPrinterClient(model, { throw BrotherException(BrotherFailure.PermissionDenied(PermissionKind.LOCAL_NETWORK)) })
        assertThat(assertThrows(BrotherException::class.java) { denied.queryStatus() }.failure).isEqualTo(BrotherFailure.PermissionDenied(PermissionKind.LOCAL_NETWORK))
    }

    @Test fun invalidJobNeverOpensALink() {
        var opened = false
        val c = BrotherPrinterClient(model, { opened = true; FakeLink() })
        val ex = assertThrows(BrotherException::class.java) { c.print(m62, listOf(RasterPage(BitImage.blank(10, 10)))) }
        assertThat(ex.failure).isInstanceOf(BrotherFailure.InvalidJob::class.java)
        assertThat(opened).isFalse()
    }

    @Test fun queryStatusReturnsTheParsedReply() {
        val clock = FakeClock(wallMs = 1_000L)
        val s = client(printer(clock, reply = frame(w = 12, t = 0x4A)), clock).queryStatus()!!
        assertThat(s.loadedMedia(model)).isEqualTo(LoadedMedia.Known(BrotherMedias.byId("ql-c12")!!))
        assertThat(client(FakeLink(clock), clock).queryStatus()).isNull()
    }

    // ---- links ------------------------------------------------------------------------------------------------

    @Test fun tcpLinkTalksToALoopbackServerOnTheRawPort() {
        // A throw-away listener on the loopback interface only: nothing leaves this machine.
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val received = ByteArrayOutputStream()
            val t = thread {
                server.accept().use { s ->
                    val buf = ByteArray(8192)
                    var total = 0
                    while (total < 405) { val n = s.getInputStream().read(buf); if (n < 0) break; received.write(buf, 0, n); total += n }
                    s.getOutputStream().write(frame(w = 62))
                    s.getOutputStream().flush()
                }
            }
            val link = TcpPrinterLink.connect(java.net.InetAddress.getLoopbackAddress().hostAddress, server.localPort, 2000)
            link.write(RasterEncoder.reset(RasterFamily.QL_720) + RasterEncoder.statusRequest())
            val got = ByteArrayOutputStream()
            var tries = 0
            while (got.size() < 32 && tries++ < 20) got.write(link.read(64, 200))
            link.close()
            t.join(2000)
            assertThat(PrinterStatus.parse(got.toByteArray())!!.mediaWidthMm).isEqualTo(62)
            assertThat(received.size()).isEqualTo(405)
            assertThat(received.toByteArray().takeLast(3).toByteArray().hex()).isEqualTo("1B 69 53")
        }
    }

    @Test fun tcpConnectFailureIsAnIoException() {
        val port = ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { it.localPort }
        assertThrows(IOException::class.java) { TcpPrinterLink.connect("127.0.0.1", port, 500) }
    }

    @Test fun streamLinkPollsAvailableAndTimesOut() {
        var now = 0L
        val sink = ByteArrayOutputStream()
        val link = StreamPrinterLink(ByteArrayInputStream(byteArrayOf(1, 2, 3)), sink, onClose = {}, nowMs = { now }, sleepMs = { now += it })
        link.write(ByteArray(1300) { 7 })
        assertThat(sink.size()).isEqualTo(1300)
        assertThat(link.read(2, 100).toList()).containsExactly(1.toByte(), 2.toByte()).inOrder()
        assertThat(link.read(10, 100).toList()).containsExactly(3.toByte())
        assertThat(link.read(10, 100)).isEmpty() // times out via the fake clock
        assertThat(now).isAtLeast(100)
    }
}
