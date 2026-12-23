package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AlarmLevel.CONNECTION_LOST
import app.fieldtick.model.AlarmLevel.DANGER
import app.fieldtick.model.AlarmLevel.NONE
import app.fieldtick.model.AlarmLevel.NOTICE
import app.fieldtick.model.AlarmLevel.WARNING
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AlarmMachineTest {
    private var s = AlarmState()
    private var fx: List<AlarmEffect> = emptyList()
    private var t = 100_000L

    private fun apply(r: AlarmMachine.Result) {
        s = r.state
        fx = r.effects
    }

    private fun msg(level: AlarmLevel, text: String = level.name) = apply(AlarmMachine.onPhoneMessage(s, level, text, t, t))
    private fun frame(level: AlarmLevel) = apply(AlarmMachine.onFrame(s, level, t, t))
    private fun lost() = apply(AlarmMachine.onPhoneLost(s, "No data from phone", t, t))
    private fun back() = apply(AlarmMachine.onPhoneBack(s, "Phone back", t))
    private fun ack() = apply(AlarmMachine.onAck(s))
    private fun advance(ms: Long) { t += ms }

    private fun buzzes() = fx.filterIsInstance<AlarmEffect.Buzz>().map { it.level }
    private fun shows() = fx.filterIsInstance<AlarmEffect.ShowSerious>()

    @Test fun seriousMessageRaisesAndAckSilences() {
        msg(DANGER, "100 µSv/h")
        assertThat(s.needsAttention).isTrue()
        assertThat(s.current!!.level).isEqualTo(DANGER)
        assertThat(buzzes()).containsExactly(DANGER)
        assertThat(shows()).hasSize(1)
        ack()
        assertThat(s.needsAttention).isFalse()
        assertThat(fx).containsAtLeast(AlarmEffect.StopVibration, AlarmEffect.CancelSerious, AlarmEffect.SendAck)
        // Frames still saying DANGER don't undo the acknowledgement.
        advance(5_000); frame(DANGER); advance(1_000); frame(DANGER)
        assertThat(s.needsAttention).isFalse()
        assertThat(fx).isEmpty()
    }

    @Test fun noneClearsAndStopsVibration() {
        msg(WARNING)
        advance(10_000)
        msg(NONE, "Back to normal")
        assertThat(s.phone).isNull()
        assertThat(s.current).isNull()
        assertThat(fx).containsAtLeast(AlarmEffect.CancelSerious, AlarmEffect.StopVibration, AlarmEffect.CancelNotice)
        assertThat(fx.filterIsInstance<AlarmEffect.Record>().single().event.level).isEqualTo(NONE)
    }

    @Test fun noticeIsHeadsUpOnlyAndClearsSerious() {
        msg(NOTICE, "Interesting ×3")
        assertThat(s.needsAttention).isFalse()
        assertThat(buzzes()).containsExactly(NOTICE)
        assertThat(fx.filterIsInstance<AlarmEffect.ShowNotice>()).hasSize(1)
        assertThat(shows()).isEmpty()
        // De-escalation DANGER → NOTICE ends the serious alarm.
        advance(20_000); msg(DANGER)
        advance(20_000); msg(NOTICE)
        assertThat(s.phone).isNull()
        assertThat(fx).contains(AlarmEffect.CancelSerious)
    }

    @Test fun droppedMessageRepairedFromFrames() {
        // DANGER message lost: frames keep saying DANGER.
        frame(DANGER)
        assertThat(s.current).isNull() // one frame isn't enough (could be stale)
        advance(1_000); frame(DANGER)
        assertThat(s.needsAttention).isTrue()
        assertThat(s.current!!.level).isEqualTo(DANGER)
        assertThat(buzzes()).containsExactly(DANGER)
        // ...and a lost NONE is repaired too.
        advance(30_000); frame(NONE); advance(1_000); frame(NONE)
        assertThat(s.current).isNull()
        assertThat(fx).contains(AlarmEffect.CancelSerious)
    }

    @Test fun framesDontOverrideFreshMessage() {
        msg(NONE)
        // Frames sent before the change still carry DANGER for a moment.
        advance(500); frame(DANGER); advance(1_000); frame(DANGER)
        assertThat(s.current).isNull()
        // A frame matching the state resets the mismatch counter.
        advance(2_000); frame(DANGER); advance(1_000); frame(NONE); advance(1_000); frame(DANGER)
        assertThat(s.current).isNull()
    }

    @Test fun frameThenMessageDoesNotDoubleBuzz() {
        frame(WARNING); advance(1_000); frame(WARNING)
        assertThat(buzzes()).containsExactly(WARNING)
        advance(500); msg(WARNING, "Hot ×10")
        assertThat(buzzes()).isEmpty()
        assertThat(s.current!!.text).isEqualTo("Hot ×10")
    }

    @Test fun frameNoticeCountsAsNoSeriousAlarm() {
        frame(NOTICE); advance(1_000); frame(NOTICE)
        assertThat(s.current).isNull()
        assertThat(fx).isEmpty()
    }

    @Test fun deEscalationWithinAckedEpisodeStaysAcked() {
        msg(DANGER); ack()
        advance(20_000); msg(WARNING)
        assertThat(s.needsAttention).isFalse()
        assertThat(buzzes()).isEmpty()
        // Escalation is a new alarm.
        advance(20_000); msg(DANGER)
        assertThat(s.needsAttention).isTrue()
        assertThat(buzzes()).containsExactly(DANGER)
    }

    @Test fun repeatedSameLevelAfterWindowIsNewAlarm() {
        msg(WARNING); ack()
        advance(60_000); msg(WARNING)
        assertThat(s.needsAttention).isTrue()
    }

    @Test fun localPhoneLostKeepsPhoneAlarmUnderneath() {
        msg(DANGER)
        advance(20_000); lost()
        assertThat(s.currentIsLocal).isTrue()
        assertThat(s.current!!.level).isEqualTo(CONNECTION_LOST)
        assertThat(buzzes()).containsExactly(CONNECTION_LOST)
        // Raised once per episode.
        advance(5_000); lost()
        assertThat(fx).isEmpty()
        // Phone back: the still-valid DANGER comes back to the front.
        advance(10_000); back()
        assertThat(s.local).isNull()
        assertThat(s.current!!.level).isEqualTo(DANGER)
        assertThat(shows().single().slot.level).isEqualTo(DANGER)
    }

    @Test fun localAckSuppressesUntilPhoneBack() {
        lost(); ack()
        assertThat(s.needsAttention).isFalse()
        assertThat(s.local!!.acked).isTrue()
        advance(60_000); lost()
        assertThat(fx).isEmpty()
        back()
        assertThat(s.local).isNull()
        assertThat(fx).contains(AlarmEffect.CancelSerious)
        // Next episode alarms again.
        advance(60_000); lost()
        assertThat(s.needsAttention).isTrue()
    }

    @Test fun phoneAlarmDuringLocalDoesNotStealScreen() {
        lost()
        advance(1_000); msg(WARNING)
        assertThat(s.currentIsLocal).isTrue()
        assertThat(shows()).isEmpty()
        assertThat(buzzes()).containsExactly(WARNING)
    }

    @Test fun phoneNoneDuringLocalKeepsLocalNotification() {
        msg(DANGER); advance(20_000); lost()
        advance(1_000); msg(NONE)
        assertThat(s.currentIsLocal).isTrue()
        assertThat(fx).doesNotContain(AlarmEffect.CancelSerious)
        assertThat(fx).doesNotContain(AlarmEffect.StopVibration)
    }

    @Test fun ackWithNothingActiveSendsNothing() {
        ack()
        assertThat(fx).doesNotContain(AlarmEffect.SendAck)
    }

    @Test fun sessionEndClearsEverything() {
        msg(DANGER); advance(20_000); lost()
        apply(AlarmMachine.onSessionEnded(s))
        assertThat(s.current).isNull()
        assertThat(fx).containsAtLeast(AlarmEffect.CancelSerious, AlarmEffect.CancelNotice, AlarmEffect.StopVibration)
        apply(AlarmMachine.onSessionEnded(s))
        assertThat(fx).isEmpty()
    }
}
