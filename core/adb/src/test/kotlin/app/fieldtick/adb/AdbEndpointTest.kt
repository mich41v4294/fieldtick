package app.fieldtick.adb

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AdbEndpointTest {
    @Test fun parsesIpv4HostnameAndBracketedIpv6() {
        assertThat(AdbEndpoint.parse("192.168.1.57:37123")).isEqualTo(AdbEndpoint("192.168.1.57", 37123))
        assertThat(AdbEndpoint.parse("  watch.local:5555 ")).isEqualTo(AdbEndpoint("watch.local", 5555))
        assertThat(AdbEndpoint.parse("[fe80::1]:40000")).isEqualTo(AdbEndpoint("fe80::1", 40000))
        assertThat(AdbEndpoint("fe80::1", 40000).toString()).isEqualTo("[fe80::1]:40000")
        assertThat(AdbEndpoint("10.0.0.2", 1234).toString()).isEqualTo("10.0.0.2:1234")
    }

    @Test fun rejectsEverythingElse() {
        for (bad in listOf("", "192.168.1.57", ":5555", "host:", "host:0", "host:65536", "host:12ab", "ho st:5555", "host:-5", "[::1]5555", "[]:5", ".x:5", "a,b:5", "http://h:5")) {
            assertThat(AdbEndpoint.parse(bad)).isNull()
        }
    }
}
