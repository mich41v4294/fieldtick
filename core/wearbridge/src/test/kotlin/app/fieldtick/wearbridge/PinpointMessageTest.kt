package app.fieldtick.wearbridge

import com.google.common.truth.Truth.assertThat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Test

/** The pinpoint message of the peak locator: wire layout, round trip and the compatibility rules. */
class PinpointMessageTest {
    private val sample = PinpointMessage(
        timestampMs = 1_766_000_000_000, active = true, waiting = false, atPeak = true, audio = true,
        percent = 87, holdPercent = 112, trend = PinpointTrend.COLDER, holdDoseRateMicroSvH = 1.8f, surveyEpoch = 7,
    )

    @Test fun roundTrips() {
        assertThat(PinpointMessage.decode(sample.encode())).isEqualTo(sample)
    }

    @Test fun layoutIsPinned() {
        val b = sample.encode()
        assertThat(b.size).isEqualTo(27)
        assertThat(b[0]).isEqualTo(1.toByte())
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        assertThat(bb.getLong(1)).isEqualTo(1_766_000_000_000)
        assertThat(b[9].toInt()).isEqualTo(0b1101) // active, at the peak, audio
        assertThat(bb.getShort(10).toInt()).isEqualTo(87)
        assertThat(bb.getShort(12).toInt()).isEqualTo(112)
        assertThat(b[14].toInt()).isEqualTo(PinpointTrend.COLDER.ordinal)
        assertThat(bb.getFloat(15)).isEqualTo(1.8f)
        assertThat(bb.getLong(19)).isEqualTo(7)
    }

    @Test fun inactiveMessageAndUnknownDoseAndEpoch() {
        val m = PinpointMessage(5, active = false)
        val d = PinpointMessage.decode(m.encode())!!
        assertThat(d.active).isFalse()
        assertThat(d.holdDoseRateMicroSvH.isNaN()).isTrue()
        assertThat(d.surveyEpoch).isNull()
    }

    @Test fun rejectsAnotherMajorVersionAndShortInput() {
        val b = sample.encode()
        assertThat(PinpointMessage.decode(b.copyOf(26))).isNull()
        b[0] = 2
        assertThat(PinpointMessage.decode(b)).isNull()
    }

    @Test fun futureAppendedBytesAreIgnored_andUnknownTrendIsSteady() {
        val b = sample.encode() + byteArrayOf(1, 2, 3)
        b[14] = 99
        val d = PinpointMessage.decode(b)!!
        assertThat(d.trend).isEqualTo(PinpointTrend.STEADY)
        assertThat(d.percent).isEqualTo(87)
    }

    @Test fun clampsPercents() {
        val d = PinpointMessage.decode(PinpointMessage(0, true, percent = 5000, holdPercent = -4).encode())!!
        assertThat(d.percent).isEqualTo(999)
        assertThat(d.holdPercent).isEqualTo(0)
    }

    @Test fun pathAndActionAreAppendOnly() {
        assertThat(WearPaths.PINPOINT).isEqualTo("/fieldtick/pinpoint")
        assertThat(WatchAction.EXIT_PINPOINT.ordinal).isEqualTo(8)
        // An older phone reading the new action's ordinal finds nothing and ignores it (WearBridge uses getOrNull).
        assertThat(WatchAction.entries.getOrNull(WatchAction.entries.size)).isNull()
    }
}
