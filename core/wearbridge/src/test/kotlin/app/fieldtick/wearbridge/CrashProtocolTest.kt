package app.fieldtick.wearbridge

import app.fieldtick.model.crash.CrashKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CrashProtocolTest {
    private fun entry(i: Int, text: String) = WatchCrashEntry("crash-17000000000${i}00-CRASH.txt", 1_700_000_000_000L + i, CrashKind.CRASH, text)

    @Test fun requestRoundTripsAndRejectsBadInput() {
        val r = CrashRequest(0x1122334455667788L)
        assertThat(CrashRequest.decode(r.encode())).isEqualTo(r)
        assertThat(CrashRequest.decode(ByteArray(3))).isNull()
        assertThat(CrashRequest.decode(r.encode().also { it[0] = 9 })).isNull()
        assertThat(CrashRequest.decode(r.encode() + byteArrayOf(1, 2))).isEqualTo(r)
    }

    @Test fun reportRoundTripsWithUnicode() {
        val rep = WatchCrashReport(
            42, "1.2.3 (45)", "Wear OS 5 sdk=35", "Test Watch",
            listOf(entry(1, "summary=Chyba ěščř µSv\njava.lang.IllegalStateException"), entry(2, "second")),
        )
        val bytes = rep.encode()
        assertThat(WatchCrashReport.decode(bytes)).isEqualTo(rep)
    }

    @Test fun emptyReportRoundTrips() {
        val rep = WatchCrashReport(7, "1", "os", "m", emptyList())
        assertThat(WatchCrashReport.decode(rep.encode())).isEqualTo(rep)
    }

    @Test fun oversizedRecordsAreCappedNewestFirstAndFlagged() {
        val big = "x".repeat(48 * 1024)
        val rep = WatchCrashReport(1, "v", "o", "m", (1..5).map { entry(it, big + it) })
        val bytes = rep.encode()
        assertThat(bytes.size).isAtMost(WatchCrashReport.MAX_PAYLOAD_BYTES)
        val back = WatchCrashReport.decode(bytes)!!
        assertThat(back.truncated).isTrue()
        // Newest (first) record is intact; the budget cuts or drops the rest.
        assertThat(back.records.first().text).isEqualTo(big + 1)
        assertThat(back.records.size).isLessThan(5)
        assertThat(back.records.last().text.length).isAtMost(48 * 1024 + 1)
    }

    @Test fun cuttingNeverSplitsAMultiByteCharacter() {
        val rep = WatchCrashReport(1, "v", "o", "m", listOf(entry(1, "é".repeat(60_000))))
        val back = WatchCrashReport.decode(rep.encode(maxBytes = 5_000))!!
        assertThat(back.truncated).isTrue()
        assertThat(back.records.single().text).doesNotContain("\uFFFD")
        assertThat(back.records.single().text).endsWith(WatchCrashReport.TRUNCATED_MARK)
    }

    @Test fun versionMismatchAndGarbageAreRejectedWithoutThrowing() {
        val bytes = WatchCrashReport(1, "v", "o", "m", listOf(entry(1, "t"))).encode()
        assertThat(WatchCrashReport.decode(bytes.also { it[0] = 2 })).isNull()
        assertThat(WatchCrashReport.decode(ByteArray(0))).isNull()
        val ok = WatchCrashReport(1, "v", "o", "m", listOf(entry(1, "t"))).encode()
        assertThat(WatchCrashReport.decode(ok.copyOf(ok.size - 1))).isNull()
        assertThat(WatchCrashReport.decode(ByteArray(200) { 0x7F.toByte().takeIf { _ -> it > 0 } ?: 1 })).isNull()
    }

    @Test fun trailingBytesFromANewerRevisionAreIgnored() {
        val rep = WatchCrashReport(3, "v", "o", "m", listOf(entry(1, "t")))
        assertThat(WatchCrashReport.decode(rep.encode() + byteArrayOf(1, 2, 3))).isEqualTo(rep)
    }

    @Test fun pathsArePinned() {
        assertThat(WearPaths.CRASH_REQUEST).isEqualTo("/fieldtick/diag/crash-request")
        assertThat(WearPaths.CRASH_RESPONSE).isEqualTo("/fieldtick/diag/crash-response")
        assertThat(WearPaths.CRASH_DELETE).isEqualTo("/fieldtick/diag/crash-delete")
        assertThat(WearPaths.CRASH_DELETED).isEqualTo("/fieldtick/diag/crash-deleted")
        listOf(WearPaths.CRASH_REQUEST, WearPaths.CRASH_RESPONSE, WearPaths.CRASH_DELETE, WearPaths.CRASH_DELETED)
            .forEach { assertThat(it).startsWith(WearPaths.PREFIX + "/") }
    }
}
