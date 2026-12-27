package app.fieldtick.group.transport.lan

import app.fieldtick.group.GroupHint
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class LanProtocolTest {
    private val hint = GroupHint(ByteArray(8) { (it + 1).toByte() })
    private val mh = byteArrayOf(9, 8, 7, 6)

    @Test fun helloRoundTripAndRejection() {
        val bytes = LanHello(hint, mh).encode()
        assertThat(bytes.size).isEqualTo(LanHello.SIZE)
        val parsed = LanHello.parse(bytes)!!
        assertThat(parsed.hint).isEqualTo(hint)
        assertThat(parsed.memberHint).isEqualTo(mh)
        assertThat(LanHello.parse(bytes.copyOf(bytes.size - 1))).isNull()
        assertThat(LanHello.parse(bytes.copyOf().also { it[0] = 'X'.code.toByte() })).isNull()
        assertThat(LanHello.parse(ByteArray(0))).isNull()
    }

    @Test fun beaconRoundTripAndRejection() {
        val b = LanBeacon(hint, mh, 47_631).encode()
        val parsed = LanBeacon.parse(b)!!
        assertThat(parsed.port).isEqualTo(47_631)
        assertThat(parsed.hint).isEqualTo(hint)
        assertThat(LanBeacon.parse(LanBeacon(hint, mh, 65_535).encode())!!.port).isEqualTo(65_535)
        assertThat(LanBeacon.parse(LanBeacon(hint, mh, 0).encode())).isNull() // port 0 is nobody's address
        assertThat(LanBeacon.parse(b, b.size - 1)).isNull()
        assertThat(LanBeacon.parse(b.copyOf().also { it[3] = '2'.code.toByte() })).isNull()
    }

    @Test fun fuzzParsersNeverThrow() {
        val random = Random(7)
        repeat(5_000) {
            val data = ByteArray(random.nextInt(0, 40)).also(random::nextBytes)
            LanHello.parse(data)
            LanBeacon.parse(data)
            parsePeerId(String(data, Charsets.ISO_8859_1))
        }
    }

    @Test fun peerIdParsing() {
        assertThat(parsePeerId("10.0.2.2:7001")).isEqualTo("10.0.2.2" to 7001)
        assertThat(parsePeerId("[fe80::1]:99")).isEqualTo("fe80::1" to 99)
        assertThat(parsePeerId("host.local:65535")).isEqualTo("host.local" to 65535)
        for (bad in listOf("", "nohost", ":80", "h:", "h:0", "h:65536", "h:abc", "[]:5")) assertThat(parsePeerId(bad)).isNull()
        assertThat(formatPeerId("fe80::1", 5)).isEqualTo("[fe80::1]:5")
        assertThat(parsePeerId(formatPeerId("fe80::1", 5))).isEqualTo("fe80::1" to 5)
    }
}
