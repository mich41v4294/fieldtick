package app.fieldtick.car

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DrivePayloadsTest {
    @Test fun hotspotRoundTrips() {
        val h = RoadHotspot(3, 1_700_000_100_000, 1_700_000_112_000, 50.1234567, 14.7654321, 54.3, 0.8123, 81.23, 8.1, 12.3, 60.0, true)
        val back = DrivePayloads.parseHotspot(DrivePayloads.hotspot(h))!!
        assertThat(back.seq).isEqualTo(3)
        assertThat(back.startWallMs).isEqualTo(h.startWallMs)
        assertThat(back.endWallMs).isEqualTo(h.endWallMs)
        assertThat(back.lat).isWithin(1e-7).of(h.lat)
        assertThat(back.lon).isWithin(1e-7).of(h.lon)
        assertThat(back.peakDoseRateMicroSvH).isWithin(1e-4).of(h.peakDoseRateMicroSvH)
        assertThat(back.tooFast).isTrue()
        assertThat(back.lengthM).isEqualTo(60.0)
    }

    @Test fun pinRoundTripsWithAndWithoutAccuracy() {
        val p = RevisitPin(5, -33.5, 151.25, 4.5f, 72.0, 0.2, 20.0, false)
        val back = DrivePayloads.parsePin(5, DrivePayloads.pin(p))!!
        assertThat(back.lat).isWithin(1e-7).of(-33.5)
        assertThat(back.accuracyM).isEqualTo(4.5f)
        assertThat(back.tooFast).isFalse()
        assertThat(DrivePayloads.parsePin(5, DrivePayloads.pin(p.copy(accuracyM = null)))!!.accuracyM).isNull()
    }

    @Test fun brokenPayloadsAreRejectedNotThrown() {
        assertThat(DrivePayloads.parsePin(0, "")).isNull()
        assertThat(DrivePayloads.parsePin(0, "{\"lat\":1}")).isNull()
        assertThat(DrivePayloads.parseHotspot("not json")).isNull()
    }

    @Test fun driveStartCarriesTheParameters() {
        val s = DrivePayloads.driveStart(CarParams(binDistanceM = 50.0, tooFastKmh = 60.0))
        assertThat(s).contains("\"binDistanceM\":50")
        assertThat(s).contains("\"tooFastKmh\":60")
    }
}
