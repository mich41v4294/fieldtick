package app.fieldtick.signal.peak

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PeakSessionTest {
    @Test fun feedsAWalk_andLocatesAfterTheEpisode() {
        val syn = SyntheticWalks.simulate(WalkSpec(listOf(0.0 to 0.0, 80.0 to 0.0), source = 40.0 to 2.0, amplitude = 800.0, gpsSigmaM = 3.0, seed = 21))
        val s = PeakSession()
        s.onHotspotEntered(SyntheticWalks.T0 + 30_000)
        var i = 0
        for (r in syn.readings) {
            s.onReading(r)
            while (i < syn.fixes.size && syn.fixes[i].wallMs <= r.wallMs) s.onFix(syn.fixes[i++])
        }
        val now = syn.readings.last().wallMs
        val res = s.locate(now, 5.0)
        assertThat(res).isInstanceOf(PeakResult.Found::class.java)
        assertThat(s.hasEpisode()).isFalse()
        val e = (res as PeakResult.Found).estimate
        assertThat(syn.errorM(e.lat, e.lon)).isLessThan(9.0)
    }

    @Test fun pinpointOnlyWhenStarted_andStops() {
        val s = PeakSession()
        val r = PeakReading(0, 50.0, 2.0)
        assertThat(s.pinpoint(r)).isNull()
        s.startPinpoint(105.0, 5.0)
        assertThat(s.pinpoint(r)!!.percent).isEqualTo(45)
        s.stopPinpoint()
        assertThat(s.pinpoint(r)).isNull()
    }

    @Test fun oldData_isTrimmed() {
        val s = PeakSession()
        s.onReading(PeakReading(0, 5.0, 1.0))
        s.onReading(PeakReading(PeakSession.KEEP_MS + 5_000, 5.0, 1.0))
        assertThat(s.locate(PeakSession.KEEP_MS + 5_000, 5.0)).isInstanceOf(PeakResult.Unavailable::class.java)
    }
}
