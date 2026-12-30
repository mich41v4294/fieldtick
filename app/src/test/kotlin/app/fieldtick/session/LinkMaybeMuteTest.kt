package app.fieldtick.session

import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorTimeoutException
import app.fieldtick.detector.MtuTooSmallException
import app.fieldtick.detector.UnsupportedFirmwareException
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

/** Which session endings make the reconnect wait for the radio link (the detector may be mute on it). */
class LinkMaybeMuteTest {
    @Test fun stallsAndTimeoutsMayLeaveAMuteLink() {
        assertThat(linkMaybeMute(DetectorTimeoutException("no data"))).isTrue()
        assertThat(linkMaybeMute(IllegalStateException("driver"))).isTrue()
        val t = runCatching { runBlocking { withTimeout(1) { kotlinx.coroutines.delay(1_000) } } }.exceptionOrNull()
        assertThat(t).isInstanceOf(TimeoutCancellationException::class.java)
        assertThat(linkMaybeMute(t)).isTrue()
    }

    @Test fun otherEndingsDoNot() {
        assertThat(linkMaybeMute(CancellationException("stopped"))).isFalse()
        assertThat(linkMaybeMute(DetectorLinkLostException("dropped"))).isFalse()
        assertThat(linkMaybeMute(UnsupportedFirmwareException("old"))).isFalse()
        assertThat(linkMaybeMute(MtuTooSmallException("p", 100, 20))).isFalse()
        assertThat(linkMaybeMute(null)).isFalse() // clean end
    }
}
