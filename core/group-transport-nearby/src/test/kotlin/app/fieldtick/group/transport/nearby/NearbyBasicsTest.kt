package app.fieldtick.group.transport.nearby

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class NearbyBasicsTest {
    @Test fun endpointInfoIs13BytesAndRoundTrips() {
        val info = EndpointInfo(ByteArray(8) { it.toByte() }, byteArrayOf(1, 2, 3, 4))
        val bytes = info.encode()
        assertThat(bytes.size).isEqualTo(13)
        assertThat(bytes[0]).isEqualTo(1)
        assertThat(EndpointInfo.parse(bytes)).isEqualTo(info)
    }

    @Test fun endpointInfoRejectsForeignAndTruncated() {
        val good = EndpointInfo(ByteArray(8), ByteArray(4)).encode()
        assertThat(EndpointInfo.parse(null)).isNull()
        assertThat(EndpointInfo.parse(good.copyOf(12))).isNull()
        assertThat(EndpointInfo.parse(good + 0)).isNull()
        assertThat(EndpointInfo.parse(good.copyOf().also { it[0] = 2 })).isNull()
        assertThat(EndpointInfo.parse("Some Phone Name".toByteArray())).isNull()
    }

    @Test fun endpointInfoFuzz() {
        val r = Random(4)
        repeat(5_000) { EndpointInfo.parse(ByteArray(r.nextInt(0, 30)).also(r::nextBytes)) }
    }

    @Test fun endpointInfoCarriesNoNamesOrPlainGroupId() {
        // the advertised bytes are exactly version + the two rotating tags: nothing else can leak
        val hint = ByteArray(8) { 0x11 }
        val member = ByteArray(4) { 0x22 }
        val bytes = EndpointInfo(hint, member).encode()
        assertThat(bytes.toList()).containsExactlyElementsIn(listOf<Byte>(1) + hint.toList() + member.toList()).inOrder()
    }

    @Test fun permissionSetsPerApiLevel() {
        val s31 = NearbyPermissions.required(31)
        assertThat(s31).containsExactly(
            "android.permission.BLUETOOTH_ADVERTISE", "android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_SCAN",
            "android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION",
        )
        assertThat(NearbyPermissions.required(32)).isEqualTo(s31)
        val s33 = NearbyPermissions.required(33)
        assertThat(s33).containsExactly(
            "android.permission.BLUETOOTH_ADVERTISE", "android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_SCAN",
            "android.permission.NEARBY_WIFI_DEVICES",
        )
        assertThat(NearbyPermissions.required(37)).isEqualTo(s33)
        assertThat(s33).containsNoneIn(listOf("android.permission.ACCESS_FINE_LOCATION"))
    }

    @Test fun missingPermissionsReflectsGrants() {
        val granted = setOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT")
        assertThat(NearbyPermissions.missing(34) { it in granted }).containsExactly("android.permission.BLUETOOTH_ADVERTISE", "android.permission.NEARBY_WIFI_DEVICES")
        assertThat(NearbyPermissions.missing(31) { true }).isEmpty()
    }

    @Test fun gmsStatusCodesMapToActionableFailures() {
        fun f(code: Int) = (GmsNearbyBackend.map(code) as NearbyResult.Failed).failure
        val c = com.google.android.gms.nearby.connection.ConnectionsStatusCodes::class.java
        assertThat(f(c.getField("STATUS_BLUETOOTH_ERROR").getInt(null))).isEqualTo(NearbyFailure.BLUETOOTH_OFF)
        assertThat(f(c.getField("MISSING_SETTING_LOCATION_MUST_BE_ON").getInt(null))).isEqualTo(NearbyFailure.LOCATION_OFF)
        assertThat(f(c.getField("STATUS_ALREADY_ADVERTISING").getInt(null))).isEqualTo(NearbyFailure.ALREADY_ACTIVE)
        assertThat(f(c.getField("MISSING_PERMISSION_BLUETOOTH_ADVERTISE").getInt(null))).isEqualTo(NearbyFailure.MISSING_PERMISSION)
        assertThat(f(c.getField("MISSING_PERMISSION_NEARBY_WIFI_DEVICES").getInt(null))).isEqualTo(NearbyFailure.MISSING_PERMISSION)
        assertThat(f(17)).isEqualTo(NearbyFailure.API_UNAVAILABLE) // API_NOT_CONNECTED: no Nearby behind the Play services stub
        assertThat(f(12345)).isEqualTo(NearbyFailure.OTHER)
    }
}
