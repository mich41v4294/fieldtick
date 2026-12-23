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
    private fun frame(level: AlarmLevel, acked: Boolean? = null) = apply(AlarmMachine.onFrame(s, level, t, t, acked))
    /** Revision-3 frames at 1 Hz for [seconds] s. */
    private fun frames(level: AlarmLevel, acked: Boolean?, seconds: Int) = repeat(seconds) { advance(1_000); frame(level, acked) }
    private fun lost() = apply(AlarmMachine.onPhoneLost(s, "No data from phone", t, t))
    private fun back() = apply(AlarmMachine.onPhoneBack(s, "Phone back", t))
    private fun ack() = apply(AlarmMachine.onAck(s, t))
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

    /** Regression (safety review #5): one accidental tap must not silence the watch's only independent alarm. */
    @Test fun ackedPhoneSilentAlarmIsASnoozeNotAnOffSwitch() {
        lost(); ack()
        assertThat(s.needsAttention).isFalse()
        advance(AlarmMachine.LOCAL_SNOOZE_MS - 1_000); lost()
        assertThat(fx).isEmpty()
        advance(1_000); lost()
        assertThat(buzzes()).containsExactly(CONNECTION_LOST)
        assertThat(shows().single().local).isTrue()
        assertThat(s.needsAttention).isTrue()
        assertThat(s.local!!.acked).isFalse()
        // Still silent, not acknowledged again: no extra alarm here (the guard repeats unacked ones every 30 s).
        advance(1_000); lost()
        assertThat(fx).isEmpty()
        // A second acknowledgement snoozes again.
        ack(); advance(AlarmMachine.LOCAL_SNOOZE_MS); lost()
        assertThat(buzzes()).containsExactly(CONNECTION_LOST)
    }

    @Test fun repeatedAckDoesNotExtendTheSnooze() {
        lost(); ack()
        advance(90_000); ack()
        advance(AlarmMachine.LOCAL_SNOOZE_MS - 90_000); lost()
        assertThat(buzzes()).containsExactly(CONNECTION_LOST)
    }

    @Test fun guardAutoStopsOnlyAfterALongSilence() {
        assertThat(AlarmMachine.shouldAutoStop(30 * 60_000L)).isFalse()
        assertThat(AlarmMachine.shouldAutoStop(AlarmMachine.AUTO_STOP_SILENT_MS)).isFalse()
        assertThat(AlarmMachine.shouldAutoStop(AlarmMachine.AUTO_STOP_SILENT_MS + 1)).isTrue()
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

    // ---- Phone-side acknowledgement (LiveFrame r3) --------------------------------------------------------

    @Test fun phoneAckStopsWatchAlarmWithoutEchoingAck() {
        msg(WARNING, "Hot ×10")
        frames(WARNING, false, 4)
        assertThat(s.needsAttention).isTrue()
        advance(1_000); frame(WARNING, true) // acknowledged on the phone / earbuds
        assertThat(s.needsAttention).isFalse()
        assertThat(s.phone!!.acked).isTrue()
        assertThat(fx).containsExactly(AlarmEffect.StopVibration, AlarmEffect.CancelSerious)
        assertThat(fx).doesNotContain(AlarmEffect.SendAck)
        // Further acked frames change nothing.
        frames(WARNING, true, 3)
        assertThat(fx).isEmpty()
        // The watch's own ack afterwards doesn't send another ACK_ALARM either.
        ack()
        assertThat(fx).doesNotContain(AlarmEffect.SendAck)
    }

    @Test fun staleAckedFramesRightAfterANewAlarmAreIgnored() {
        msg(WARNING); frames(WARNING, true, 5) // phone-acked WARNING
        assertThat(s.needsAttention).isFalse()
        advance(30_000); msg(WARNING, "Again") // phone re-alert: a new alarm
        assertThat(s.needsAttention).isTrue()
        // A frame built before the re-alert arrives after the message: still says acked.
        advance(300); frame(WARNING, true)
        assertThat(s.needsAttention).isTrue()
        advance(1_000); frame(WARNING, false)
        assertThat(s.needsAttention).isTrue()
        assertThat(fx).isEmpty()
    }

    @Test fun phoneAckAppliesOnlyToTheSameLevel() {
        msg(DANGER)
        // A stale WARNING-acked frame after the grace doesn't ack DANGER (it is a level mismatch).
        advance(4_000); frame(WARNING, true)
        assertThat(s.needsAttention).isTrue()
        assertThat(s.phone!!.level).isEqualTo(DANGER)
    }

    @Test fun escalationAfterPhoneAckAlertsAgain() {
        msg(WARNING); frames(WARNING, true, 4)
        assertThat(s.needsAttention).isFalse()
        advance(5_000); msg(DANGER)
        assertThat(s.needsAttention).isTrue()
        assertThat(buzzes()).containsExactly(DANGER)
        frames(DANGER, false, 5)
        assertThat(s.needsAttention).isTrue()
    }

    @Test fun escalationSeenOnlyInFramesAlertsEvenWhenPrevWasAcked() {
        msg(WARNING); frames(WARNING, true, 4)
        frames(DANGER, false, 2) // DANGER message lost
        assertThat(s.needsAttention).isTrue()
        assertThat(s.phone!!.level).isEqualTo(DANGER)
        assertThat(buzzes()).containsExactly(DANGER)
    }

    @Test fun ackLapseEdgeReAlertsOnceEvenIfTheMessageFollows() {
        msg(DANGER); frames(DANGER, true, 4)
        assertThat(s.needsAttention).isFalse()
        // Snooze over on the phone; its REALERT message was dropped or is late.
        advance(120_000); frame(DANGER, false)
        assertThat(s.needsAttention).isTrue()
        assertThat(buzzes()).containsExactly(DANGER)
        // The late REALERT message only updates the text.
        advance(2_000); msg(DANGER, "Dose rate 120 µSv/h")
        assertThat(buzzes()).isEmpty()
        assertThat(s.current!!.text).isEqualTo("Dose rate 120 µSv/h")
    }

    @Test fun realertMessageFirstThenFramesBuzzesOnce() {
        msg(DANGER); frames(DANGER, true, 4)
        advance(120_000); msg(DANGER, "again")
        assertThat(buzzes()).containsExactly(DANGER)
        frames(DANGER, false, 5)
        assertThat(fx).isEmpty()
        assertThat(s.needsAttention).isTrue()
    }

    @Test fun watchAckSurvivesFramesThatHaveNotSeenItYet() {
        msg(WARNING); frames(WARNING, false, 4)
        ack()
        assertThat(fx).contains(AlarmEffect.SendAck)
        // The phone hasn't processed ACK_ALARM yet: no edge (the phone never reported acked), so no re-alert.
        frames(WARNING, false, 3)
        assertThat(s.needsAttention).isFalse()
        assertThat(buzzes()).isEmpty()
        frames(WARNING, true, 2)
        assertThat(fx).isEmpty()
        assertThat(s.needsAttention).isFalse()
    }

    @Test fun frameRepairOfAnAlreadyAcknowledgedAlarmIsSilent() {
        // E.g. the watch app process restarted mid-episode: frames carry an acknowledged DANGER.
        frame(DANGER, true); advance(1_000); frame(DANGER, true)
        assertThat(s.phone!!.level).isEqualTo(DANGER)
        assertThat(s.phone!!.acked).isTrue()
        assertThat(s.needsAttention).isFalse()
        assertThat(buzzes()).isEmpty()
        assertThat(shows()).isEmpty()
        // ...but if the phone's ack later lapses, the watch alerts.
        advance(1_000); frame(DANGER, false)
        assertThat(s.needsAttention).isTrue()
        assertThat(buzzes()).containsExactly(DANGER)
    }

    @Test fun r2FramesWithoutAckInfoKeepTheOldBehaviour() {
        msg(WARNING)
        frames(WARNING, null, 10)
        assertThat(s.needsAttention).isTrue()
        assertThat(fx).isEmpty()
    }

    @Test fun phoneAckDuringLocalAlarmDoesNotSilenceTheLocalAlarm() {
        msg(WARNING); advance(5_000)
        lost()
        assertThat(s.currentIsLocal).isTrue()
        // Frames resume (phone back) and say the WARNING was acknowledged on the phone.
        back()
        assertThat(shows().single().slot.level).isEqualTo(WARNING)
        frame(WARNING, true)
        assertThat(s.needsAttention).isFalse()
        assertThat(fx).containsExactly(AlarmEffect.StopVibration, AlarmEffect.CancelSerious)
    }

    @Test fun phoneAckWhileLocalAlarmUnackedOnlyMarksThePhoneSlot() {
        msg(WARNING); advance(5_000)
        lost()
        apply(AlarmMachine.onFrame(s, WARNING, t, t, true)) // e.g. a late frame while the guard says lost
        assertThat(s.phone!!.acked).isTrue()
        assertThat(s.currentIsLocal).isTrue()
        assertThat(s.needsAttention).isTrue()
        assertThat(fx).isEmpty()
    }

    @Test fun clearResetsTheAckEdgeTracking() {
        msg(WARNING); frames(WARNING, true, 4)
        assertThat(s.phoneAckSeen).isTrue()
        advance(10_000); msg(NONE)
        assertThat(s.phoneAckSeen).isNull()
        advance(30_000); msg(WARNING)
        assertThat(s.phoneAckSeen).isNull()
        frames(WARNING, false, 4)
        assertThat(s.needsAttention).isTrue()
        assertThat(buzzes()).isEmpty()
    }

    @Test fun staleAckedFrameAfterTheGraceSelfHealsWithinASecond() {
        // No episode id on the wire: a stale acked frame delayed beyond the grace (Bluetooth stall) can silence a
        // re-alert, but the next fresh frame (acked = false) is a true → false edge and alerts again.
        msg(WARNING); frames(WARNING, true, 4)
        advance(30_000); msg(WARNING, "Again")
        assertThat(buzzes()).containsExactly(WARNING)
        advance(4_000); frame(WARNING, true) // stale, after MESSAGE_GRACE_MS
        assertThat(s.needsAttention).isFalse()
        advance(1_000); frame(WARNING, false)
        assertThat(s.needsAttention).isTrue()
        assertThat(buzzes()).containsExactly(WARNING)
        frames(WARNING, false, 3)
        assertThat(fx).isEmpty()
    }
}
