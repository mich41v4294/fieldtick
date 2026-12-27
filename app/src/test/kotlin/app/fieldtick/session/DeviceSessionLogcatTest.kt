package app.fieldtick.session

import com.google.common.truth.Truth.assertWithMessage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Release logcat must not carry detector serials, Bluetooth addresses, LAN addresses or positions. */
class DeviceSessionLogcatTest {
    private val serial = "RC-110-000042"
    private val mac = "C4:4F:33:12:AB:9E"

    private val lines = listOf(
        "connecting to RadiaCode-110#$serial ($mac, RadiaCode), attempt 1",
        "connecting to RadiaCode-110#$serial ($mac, RadiaCode) over SPP, attempt 2",
        "connecting TCP to Garage monitor (192.168.1.57:8080, uRADMonitor), attempt 1",
        "connecting HTTP poll to Garage monitor (http://192.168.1.57:80/j, Generic JSON), attempt 1",
        "link error: DetectorTimeoutException: GATT 133 on $mac",
        "position lat=50.3729127 lon=12.9186403",
    )

    @Test fun `release builds scrub identifiers from the logcat copy`() {
        for (line in lines) {
            val out = DeviceSession.logcatLine(line, debuggable = false)
            for (secret in listOf(serial, "000042", mac, mac.lowercase(), "192.168.1.57", "50.3729127", "12.9186403")) {
                assertWithMessage("'$out' must not contain '$secret'").that(out).doesNotContain(secret)
            }
        }
        // Still useful to read: what happened and how often.
        assertThat(DeviceSession.logcatLine(lines[0], debuggable = false)).contains("attempt 1")
        assertThat(DeviceSession.logcatLine(lines[2], debuggable = false)).contains("connecting TCP")
    }

    @Test fun `debuggable builds keep the line whole`() {
        for (line in lines) assertThat(DeviceSession.logcatLine(line, debuggable = true)).isEqualTo(line)
    }
}
