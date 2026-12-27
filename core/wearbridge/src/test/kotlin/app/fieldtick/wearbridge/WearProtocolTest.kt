package app.fieldtick.wearbridge

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WearProtocolTest {
    @Test
    fun liveFrameRoundTrips() {
        val f = LiveFrame(1_766_000_000_000, 0.42f, 33.5f, 4.2f, 1.7f, LinkState.CONNECTED, AlarmLevel.WARNING, 87, true)
        assertThat(LiveFrame.decode(f.encode())).isEqualTo(f)
    }

    @Test
    fun liveFrameRejectsWrongVersionAndShortInput() {
        val bytes = LiveFrame(0, 0f, 0f, 0f, 0f, LinkState.NO_DATA, AlarmLevel.NONE, -1, false).encode()
        assertThat(LiveFrame.decode(bytes.copyOf(5))).isNull()
        bytes[0] = 99
        assertThat(LiveFrame.decode(bytes)).isNull()
    }

    @Test
    fun alarmRoundTripsUnicode() {
        val a = AlarmMessage(AlarmLevel.DANGER, "Nebezpečí: 12 µSv/h")
        assertThat(AlarmMessage.decode(a.encode())).isEqualTo(a)
    }

    @Test
    fun everyAlarmLevelHasADistinctPattern() {
        val patterns = AlarmLevel.entries.filter { it != AlarmLevel.NONE }.map { HapticPatterns.forLevel(it).toList() }
        assertThat(patterns.toSet()).hasSize(patterns.size)
    }

    /** Pulses = the "on" entries (odd indexes) of a waveform that starts with a delay. */
    private fun pulses(level: AlarmLevel): List<Long> = HapticPatterns.forLevel(level).filterIndexed { i, _ -> i % 2 == 1 }

    @Test
    fun patternsFollowTheLevelScheme() {
        // NOTICE: one short buzz.
        assertThat(pulses(AlarmLevel.NOTICE)).hasSize(1)
        assertThat(pulses(AlarmLevel.NOTICE).single()).isAtMost(200L)
        // WARNING: two medium buzzes.
        val w = pulses(AlarmLevel.WARNING)
        assertThat(w).hasSize(2)
        assertThat(w.all { it in 250L..500L }).isTrue()
        // DANGER: long, short, long.
        val d = pulses(AlarmLevel.DANGER)
        assertThat(d).hasSize(3)
        assertThat(d[0]).isGreaterThan(d[1] * 2)
        assertThat(d[2]).isGreaterThan(d[1] * 2)
        // CONNECTION_LOST: three quick taps.
        val l = pulses(AlarmLevel.CONNECTION_LOST)
        assertThat(l).hasSize(3)
        assertThat(l.all { it <= 150L }).isTrue()
        assertThat(pulses(AlarmLevel.NONE)).isEmpty()
    }

    @Test
    fun amplitudesLineUpWithTheTimings() {
        for (level in AlarmLevel.entries) {
            val t = HapticPatterns.forLevel(level)
            val a = HapticPatterns.amplitudes(level)
            assertThat(a.size).isEqualTo(t.size)
            if (t.isNotEmpty()) assertThat(t[0]).isEqualTo(0L) // starts with a delay
            for (i in t.indices) {
                if (i % 2 == 0) assertThat(a[i]).isEqualTo(0) else assertThat(a[i]).isIn(1..255)
            }
        }
        // The more serious the level, the stronger the buzz.
        val strength = listOf(AlarmLevel.NOTICE, AlarmLevel.WARNING, AlarmLevel.DANGER).map { HapticPatterns.amplitudes(it).max() }
        assertThat(strength).isInOrder()
    }

    @Test
    fun onlyTheHighAlarmRepeatsOnThePhone() {
        for (level in AlarmLevel.entries) {
            assertThat(HapticPatterns.repeats(level)).isEqualTo(if (level == AlarmLevel.DANGER) HapticPatterns.DANGER_REPEATS else 1)
        }
        val t = HapticPatterns.forLevel(AlarmLevel.DANGER)
        val a = HapticPatterns.amplitudes(AlarmLevel.DANGER)
        val (rt, ra) = HapticPatterns.repeated(t, a, 3)
        assertThat(rt.size).isEqualTo(t.size * 3)
        assertThat(ra.size).isEqualTo(rt.size)
        assertThat(rt[t.size]).isEqualTo(HapticPatterns.REPEAT_GAP_MS) // the second play starts after the gap
        assertThat(rt.sum()).isEqualTo(t.sum() * 3 + HapticPatterns.REPEAT_GAP_MS * 2)
        assertThat(HapticPatterns.repeated(t, a, 1).first).isSameInstanceAs(t)
    }
}
