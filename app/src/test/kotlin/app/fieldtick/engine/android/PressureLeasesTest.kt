package app.fieldtick.engine.android

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PressureLeasesTest {
    private class FakeBarometer : PressureSource {
        var listening = false
        var starts = 0
        var stops = 0
        override fun latestHpa(): Double? = if (listening) 1013.25 else null
        override fun start() { listening = true; starts++ }
        override fun stop() { listening = false; stops++ }
    }

    @Test fun anOldRecordingFinishingLateDoesNotSwitchOffTheNewRecordingsBarometer() {
        val baro = FakeBarometer()
        val leases = PressureLeases(baro)
        // Stop recording, then start again while the first recording is still flushing.
        val first = leases.acquire()
        val second = leases.acquire()
        first()
        assertThat(baro.listening).isTrue()
        assertThat(leases.latestHpa()).isEqualTo(1013.25)
        second()
        assertThat(baro.listening).isFalse()
        assertThat(baro.starts).isEqualTo(1)
        assertThat(baro.stops).isEqualTo(1)
    }

    @Test fun releasingTwiceCountsOnce() {
        val baro = FakeBarometer()
        val leases = PressureLeases(baro)
        val first = leases.acquire()
        val second = leases.acquire()
        first()
        first() // e.g. a timed-out finish, then the finally of a second finish
        assertThat(baro.listening).isTrue()
        second()
        assertThat(baro.listening).isFalse()
        // A new recording starts it again.
        leases.acquire()
        assertThat(baro.listening).isTrue()
        assertThat(baro.starts).isEqualTo(2)
    }

    @Test fun aRecordingThatNeverReleasesIsReplacedByTheNext() {
        val baro = FakeBarometer()
        val leases = PressureLeases(baro)
        leases.acquire() // lost (its finish never ran)
        val next = leases.acquire()
        next()
        assertThat(baro.listening).isFalse()
    }
}
