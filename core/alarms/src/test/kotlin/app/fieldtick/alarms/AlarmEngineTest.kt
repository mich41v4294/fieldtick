package app.fieldtick.alarms

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AlarmEngineTest {

    /** Small driver: 1 Hz ticks with "fresh" data unless stated otherwise. */
    private class Driver(config: AlarmConfig = AlarmConfig(), tuning: AlarmTuning = AlarmTuning()) {
        val engine = AlarmEngine(config, tuning)
        var t = 0L
        val log = ArrayList<AlarmEvent>()

        fun tick(
            dose: Double? = 0.1,
            ratio: Double? = null,
            bgKnown: Boolean = ratio != null,
            sigma: Double? = null,
            hotspot: Boolean? = false,
            sessionDose: Double? = 0.0,
            detBatt: Int? = 80,
            detCharging: Boolean = false,
            phoneBatt: Int? = 80,
            phoneCharging: Boolean = false,
            msSinceData: Long? = 500,
            device: List<DeviceAlarmEvent> = emptyList(),
            stepMs: Long = 1000,
        ): AlarmUpdate {
            t += stepMs
            val u = engine.update(
                AlarmInputs(
                    elapsedMs = t, doseRateMicroSvH = dose, ratio = ratio, backgroundKnown = bgKnown, sigma = sigma,
                    hotspotActive = hotspot, sessionDoseMicroSv = sessionDose, detectorBatteryPct = detBatt,
                    detectorCharging = detCharging, phoneBatteryPct = phoneBatt, phoneCharging = phoneCharging,
                    msSinceLastData = msSinceData, deviceEvents = device,
                ),
            )
            log += u.events
            return u
        }

        fun repeat(n: Int, block: Driver.() -> AlarmUpdate): AlarmUpdate {
            var last: AlarmUpdate? = null
            kotlin.repeat(n) { last = block() }
            return last!!
        }

        fun events(kind: AlarmKind) = log.filter { it.kind == kind }
        val level get() = engine.state.level
    }

    // ---- Dose-rate ladder ----------------------------------------------------------------------

    @Test
    fun raisesImmediatelyAndEscalates() {
        val d = Driver()
        assertThat(d.tick(dose = 0.2).events).isEmpty()
        val u = d.tick(dose = 1.2)
        assertThat(u.events.single().type).isEqualTo(AlarmEventType.RAISED)
        assertThat(u.events.single().level).isEqualTo(AlarmLevel.NOTICE)
        assertThat(u.events.single().announce).isTrue()
        assertThat(u.state.level).isEqualTo(AlarmLevel.NOTICE)
        val e = d.tick(dose = 150.0).events.single()
        assertThat(e.type).isEqualTo(AlarmEventType.ESCALATED)
        assertThat(e.level).isEqualTo(AlarmLevel.DANGER)
        assertThat(e.previousLevel).isEqualTo(AlarmLevel.NOTICE)
        assertThat(e.value).isEqualTo(150.0)
        assertThat(e.threshold).isEqualTo(100.0)
        // Straight from NONE to DANGER is a single RAISED at DANGER.
        val d2 = Driver()
        val r = d2.tick(dose = 500.0).events.single()
        assertThat(r.type).isEqualTo(AlarmEventType.RAISED)
        assertThat(r.level).isEqualTo(AlarmLevel.DANGER)
    }

    @Test
    fun deEscalatesOnlyAfterHysteresisAndHold() {
        val d = Driver()
        d.tick(dose = 12.0)
        assertThat(d.level).isEqualTo(AlarmLevel.WARNING)
        // 9 µSv/h is below 10 but above 80 % (8): stays WARNING indefinitely.
        d.repeat(30) { tick(dose = 9.0) }
        assertThat(d.level).isEqualTo(AlarmLevel.WARNING)
        // 7 µSv/h (< 8) must persist 5 s.
        d.repeat(4) { tick(dose = 7.0) }
        assertThat(d.level).isEqualTo(AlarmLevel.WARNING)
        val u = d.repeat(2) { tick(dose = 7.0) }
        assertThat(d.level).isEqualTo(AlarmLevel.NOTICE)
        assertThat(d.log.last().type).isEqualTo(AlarmEventType.DEESCALATED)
        assertThat(u.state.of(AlarmKind.DOSE_RATE)!!.threshold).isEqualTo(1.0)
        // Straight to background: clears after 5 s below 0.8.
        d.repeat(6) { tick(dose = 0.1) }
        assertThat(d.level).isEqualTo(AlarmLevel.NONE)
        assertThat(d.log.last().type).isEqualTo(AlarmEventType.CLEARED)
        assertThat(d.log.last().announce).isTrue()
    }

    @Test
    fun dropsSeveralLevelsAtOnceWhenValueFalls() {
        val d = Driver()
        d.tick(dose = 200.0)
        d.repeat(6) { tick(dose = 0.1) }
        assertThat(d.level).isEqualTo(AlarmLevel.NONE)
        assertThat(d.log.map { it.type }).containsExactly(AlarmEventType.RAISED, AlarmEventType.CLEARED).inOrder()
    }

    @Test
    fun flappingAtThresholdDoesNotSpam() {
        val d = Driver()
        // Value oscillates around 1.0 every second for 2 minutes.
        d.repeat(120) { tick(dose = if (t / 1000 % 2 == 0L) 1.05 else 0.95) }
        assertThat(d.events(AlarmKind.DOSE_RATE).map { it.type }).containsExactly(AlarmEventType.RAISED)
        assertThat(d.level).isEqualTo(AlarmLevel.NOTICE)
        // Oscillating across the 80 % band with < 5 s dips: still one alarm.
        d.repeat(120) { tick(dose = if (t / 1000 % 4 == 0L) 1.1 else 0.5) }
        assertThat(d.events(AlarmKind.DOSE_RATE).count { it.type == AlarmEventType.RAISED }).isEqualTo(1)
        assertThat(d.events(AlarmKind.DOSE_RATE).count { it.type == AlarmEventType.CLEARED }).isEqualTo(0)
    }

    @Test
    fun cooldownQuietsQuickReRaiseButNotDanger() {
        val d = Driver()
        d.tick(dose = 1.5)
        d.repeat(6) { tick(dose = 0.1) } // cleared at ~7 s
        val again = d.tick(dose = 1.5).events.single()
        assertThat(again.type).isEqualTo(AlarmEventType.RAISED)
        assertThat(again.announce).isFalse()
        d.repeat(6) { tick(dose = 0.1) }
        assertThat(d.log.last().type).isEqualTo(AlarmEventType.CLEARED)
        assertThat(d.log.last().announce).isFalse()
        // After the cooldown it is announced again.
        d.repeat(30) { tick(dose = 0.1) }
        assertThat(d.tick(dose = 1.5).events.single().announce).isTrue()
        // An escalation inside the cooldown is always announced.
        assertThat(d.tick(dose = 20.0).events.single().announce).isTrue()
        // DANGER re-raise inside the cooldown is never quiet.
        val d2 = Driver()
        d2.tick(dose = 150.0)
        d2.repeat(6) { tick(dose = 0.1) }
        assertThat(d2.tick(dose = 150.0).events.single().announce).isTrue()
    }

    // ---- Re-alert and acknowledgement ----------------------------------------------------------

    @Test
    fun reAlertsUnacknowledgedWarningAndAckSilences() {
        val d = Driver()
        d.tick(dose = 15.0)
        d.repeat(119) { tick(dose = 15.0) }
        assertThat(d.log.count { it.type == AlarmEventType.REALERT }).isEqualTo(0)
        d.tick(dose = 15.0)
        assertThat(d.log.count { it.type == AlarmEventType.REALERT }).isEqualTo(1)
        d.engine.acknowledge(AlarmKind.DOSE_RATE, d.t)
        assertThat(d.engine.state.of(AlarmKind.DOSE_RATE)!!.acknowledged).isTrue()
        d.repeat(600) { tick(dose = 15.0) }
        assertThat(d.log.count { it.type == AlarmEventType.REALERT }).isEqualTo(1)
        // NOTICE never re-alerts.
        val n = Driver()
        n.repeat(600) { tick(dose = 2.0) }
        assertThat(n.log.count { it.type == AlarmEventType.REALERT }).isEqualTo(0)
    }

    @Test
    fun ackEscalateDeescalateReescalate() {
        val d = Driver()
        d.tick(dose = 15.0)
        d.engine.acknowledge(elapsedMs = d.t)
        // Escalation clears the ack and is announced.
        val esc = d.tick(dose = 150.0).events.single()
        assertThat(esc.type).isEqualTo(AlarmEventType.ESCALATED)
        assertThat(d.engine.state.of(AlarmKind.DOSE_RATE)!!.acknowledged).isFalse()
        d.engine.acknowledge(elapsedMs = d.t)
        // De-escalation keeps the ack: no WARNING re-alerts afterwards.
        d.repeat(6) { tick(dose = 15.0) }
        assertThat(d.level).isEqualTo(AlarmLevel.WARNING)
        assertThat(d.engine.state.of(AlarmKind.DOSE_RATE)!!.acknowledged).isTrue()
        val before = d.log.size
        d.repeat(300) { tick(dose = 15.0) }
        assertThat(d.log.size).isEqualTo(before)
        // Re-escalation: ack cleared again, announced.
        val re = d.tick(dose = 150.0).events.single()
        assertThat(re.type).isEqualTo(AlarmEventType.ESCALATED)
        assertThat(re.announce).isTrue()
        assertThat(d.engine.state.of(AlarmKind.DOSE_RATE)!!.acknowledged).isFalse()
    }

    @Test
    fun dangerCannotBeMutedForever() {
        val d = Driver()
        d.tick(dose = 150.0)
        d.engine.acknowledge(elapsedMs = d.t)
        d.repeat(119) { tick(dose = 150.0) }
        assertThat(d.log.count { it.type == AlarmEventType.REALERT }).isEqualTo(0)
        d.tick(dose = 150.0)
        assertThat(d.log.count { it.type == AlarmEventType.REALERT }).isEqualTo(1)
        // Ack lapsed → normal 30 s re-alerts resume.
        d.repeat(30) { tick(dose = 150.0) }
        assertThat(d.log.count { it.type == AlarmEventType.REALERT }).isEqualTo(2)
    }

    private fun connectionRealerts(cfg: AlarmConfig, seconds: Int): Int {
        val d = Driver(cfg)
        d.tick(msSinceData = 20_000)
        d.repeat(seconds) { tick(msSinceData = 20_000) }
        return d.events(AlarmKind.CONNECTION).count { it.type == AlarmEventType.REALERT }
    }

    @Test
    fun connectionReAlertIntervalFollowsTheSetting() {
        assertThat(connectionRealerts(AlarmConfig(), 120)).isEqualTo(4)
        assertThat(connectionRealerts(AlarmConfig(connectionReAlertMs = 60_000), 120)).isEqualTo(2)
        assertThat(connectionRealerts(AlarmConfig(connectionReAlertMs = 300_000), 120)).isEqualTo(0)
        assertThat(connectionRealerts(AlarmConfig(connectionReAlertMs = 0), 600)).isEqualTo(0)
    }

    @Test
    fun connectionReAlertOffAlsoEndsTheAckSnooze() {
        val d = Driver(AlarmConfig(connectionReAlertMs = 0))
        d.tick(msSinceData = 20_000)
        d.engine.acknowledge(elapsedMs = d.t)
        d.repeat(600) { tick(msSinceData = 20_000) }
        assertThat(d.events(AlarmKind.CONNECTION).count { it.type == AlarmEventType.REALERT }).isEqualTo(0)
        // The state is still the real one: a lost link is never hidden.
        assertThat(d.engine.state.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
    }

    @Test
    fun connectionReAlertSettingDoesNotChangeOtherRules() {
        val d = Driver(AlarmConfig(connectionReAlertMs = 0))
        d.tick(dose = 150.0)
        d.repeat(30) { tick(dose = 150.0) }
        assertThat(d.log.count { it.type == AlarmEventType.REALERT }).isEqualTo(1)
    }

    @Test
    fun acknowledgeOnlyTargetsGivenKind() {
        val d = Driver()
        d.tick(dose = 15.0, phoneBatt = 5)
        d.engine.acknowledge(AlarmKind.PHONE_BATTERY, d.t)
        assertThat(d.engine.state.of(AlarmKind.PHONE_BATTERY)!!.acknowledged).isTrue()
        assertThat(d.engine.state.of(AlarmKind.DOSE_RATE)!!.acknowledged).isFalse()
    }

    // ---- Connection --------------------------------------------------------------------------

    @Test
    fun connectionWarnThenLostIsTopLevelAndFreezesOtherRules() {
        val d = Driver()
        d.tick(dose = 15.0)
        assertThat(d.level).isEqualTo(AlarmLevel.WARNING)
        // Data stops: app keeps passing the last values (or nulls); dose rule must neither clear nor change.
        var u = d.tick(dose = 0.0, msSinceData = 5_000)
        assertThat(u.events.single().kind).isEqualTo(AlarmKind.CONNECTION)
        assertThat(u.events.single().level).isEqualTo(AlarmLevel.WARNING)
        u = d.tick(dose = null, msSinceData = 15_000)
        assertThat(u.events.single().type).isEqualTo(AlarmEventType.ESCALATED)
        assertThat(u.state.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(u.state.active.first().kind).isEqualTo(AlarmKind.CONNECTION)
        d.repeat(60) { tick(dose = 0.0, msSinceData = 15_000 + (t % 100_000)) }
        assertThat(d.engine.state.of(AlarmKind.DOSE_RATE)!!.level).isEqualTo(AlarmLevel.WARNING)
        assertThat(d.events(AlarmKind.DOSE_RATE).none { it.type == AlarmEventType.CLEARED }).isTrue()
        // Connection lost re-alerts every 30 s.
        assertThat(d.events(AlarmKind.CONNECTION).count { it.type == AlarmEventType.REALERT }).isEqualTo(2)
        // Data returns: connection clears (announced), and the dose rule needs a fresh 5 s below to clear.
        u = d.tick(dose = 0.1, msSinceData = 300)
        assertThat(u.events.map { it.kind to it.type }).contains(AlarmKind.CONNECTION to AlarmEventType.CLEARED)
        assertThat(EnglishAlarmFormatter.spoken(u.events.first { it.kind == AlarmKind.CONNECTION })).isEqualTo("Detector connected again.")
        d.repeat(4) { tick(dose = 0.1) }
        assertThat(d.engine.state.of(AlarmKind.DOSE_RATE)).isNotNull()
        d.repeat(2) { tick(dose = 0.1) }
        assertThat(d.engine.state.of(AlarmKind.DOSE_RATE)).isNull()
    }

    @Test
    fun connectionLostCannotBeMutedAndStoppingMonitoringClearsQuietly() {
        val d = Driver()
        d.tick(msSinceData = 20_000)
        d.engine.acknowledge(AlarmKind.CONNECTION, d.t)
        d.repeat(120) { tick(msSinceData = 20_000) }
        assertThat(d.events(AlarmKind.CONNECTION).count { it.type == AlarmEventType.REALERT }).isEqualTo(1)
        val u = d.tick(msSinceData = null)
        val cleared = u.events.single()
        assertThat(cleared.type).isEqualTo(AlarmEventType.CLEARED)
        assertThat(cleared.announce).isFalse()
        assertThat(u.state).isEqualTo(AlarmState.NONE)
    }

    @Test
    fun noConnectionMonitoringWithoutSession() {
        val d = Driver()
        val u = d.tick(dose = null, msSinceData = null, detBatt = null)
        assertThat(u.events).isEmpty()
        assertThat(u.state.level).isEqualTo(AlarmLevel.NONE)
    }

    // ---- Relative ------------------------------------------------------------------------------

    @Test
    fun relativeLadderNeedsBackgroundAndSignificance() {
        val d = Driver()
        // Unknown background → nothing.
        d.repeat(5) { tick(ratio = null) }
        assertThat(d.log).isEmpty()
        // 4× but not significant → nothing.
        d.tick(ratio = 4.0, sigma = 2.0)
        assertThat(d.log).isEmpty()
        val r = d.tick(ratio = 4.0, sigma = 8.0).events.single()
        assertThat(r.kind).isEqualTo(AlarmKind.RELATIVE)
        assertThat(r.level).isEqualTo(AlarmLevel.NOTICE)
        assertThat(EnglishAlarmFormatter.spoken(r)).isEqualTo("Interesting. 4 times background.")
        val h = d.tick(ratio = 12.0, sigma = 30.0).events.single()
        assertThat(h.level).isEqualTo(AlarmLevel.WARNING)
        assertThat(EnglishAlarmFormatter.spoken(h)).isEqualTo("Hot. 12 times background.")
        // Background cleared by the user → rule off.
        val c = d.tick(ratio = null).events.single()
        assertThat(c.type).isEqualTo(AlarmEventType.CLEARED)
    }

    @Test
    fun relativeDisabledAndUserThresholds() {
        val d = Driver(AlarmConfig(relativeEnabled = false))
        d.repeat(5) { tick(ratio = 50.0, sigma = 50.0) }
        assertThat(d.log).isEmpty()
        d.engine.config = AlarmConfig(relativeEnabled = true, relativeInteresting = 2.0, relativeHot = 5.0)
        assertThat(d.tick(ratio = 2.5, sigma = 5.0).events.single().level).isEqualTo(AlarmLevel.NOTICE)
        // Disabling while active clears.
        d.engine.config = AlarmConfig(relativeEnabled = false)
        assertThat(d.tick(ratio = 2.5, sigma = 5.0).events.single().type).isEqualTo(AlarmEventType.CLEARED)
    }

    // ---- Hotspot ---------------------------------------------------------------------------------

    @Test
    fun hotspotIsMomentaryWithHoldAndCooldown() {
        val d = Driver()
        val r = d.tick(hotspot = true, sigma = 6.2).events.single()
        assertThat(r.kind).isEqualTo(AlarmKind.HOTSPOT)
        assertThat(r.level).isEqualTo(AlarmLevel.NOTICE)
        assertThat(EnglishAlarmFormatter.spoken(r)).isEqualTo("Hotspot, 6.2 sigma.")
        d.tick(hotspot = false)
        d.repeat(3) { tick(hotspot = false) }
        assertThat(d.engine.state.of(AlarmKind.HOTSPOT)).isNotNull() // held 5 s
        d.repeat(2) { tick(hotspot = false) }
        assertThat(d.engine.state.of(AlarmKind.HOTSPOT)).isNull()
        // A second hotspot within 15 s: shown but quiet.
        val q = d.tick(hotspot = true, sigma = 5.0).events.single()
        assertThat(q.announce).isFalse()
        d.repeat(30) { tick(hotspot = false) }
        assertThat(d.tick(hotspot = true, sigma = 5.0).events.single().announce).isTrue()
    }

    @Test
    fun hotspotDisabled() {
        val d = Driver(AlarmConfig(hotspotEnabled = false))
        d.repeat(5) { tick(hotspot = true, sigma = 9.0) }
        assertThat(d.log).isEmpty()
    }

    // ---- Session dose ------------------------------------------------------------------------

    @Test
    fun sessionDoseLatchesUntilReset() {
        val d = Driver()
        d.tick(sessionDose = 9.9)
        assertThat(d.log).isEmpty()
        val r = d.tick(sessionDose = 10.0).events.single()
        assertThat(r.kind).isEqualTo(AlarmKind.SESSION_DOSE)
        assertThat(r.level).isEqualTo(AlarmLevel.WARNING)
        assertThat(EnglishAlarmFormatter.spoken(r)).isEqualTo("Warning. Session dose 10 micro-sieverts.")
        d.repeat(100) { tick(sessionDose = 10.5) }
        assertThat(d.engine.state.of(AlarmKind.SESSION_DOSE)).isNotNull()
        d.engine.resetSessionDose()
        d.tick(sessionDose = 10.5) // app has not reset its counter yet: still cleared
        assertThat(d.engine.state.of(AlarmKind.SESSION_DOSE)).isNull()
        d.tick(sessionDose = 0.0)
        d.tick(sessionDose = 0.1)
        assertThat(d.engine.state.of(AlarmKind.SESSION_DOSE)).isNull()
        assertThat(d.tick(sessionDose = 11.0).events.single().type).isEqualTo(AlarmEventType.RAISED)
        // Device dose reset (value drops) also clears.
        assertThat(d.tick(sessionDose = 0.0).events.single().type).isEqualTo(AlarmEventType.CLEARED)
    }

    @Test
    fun sessionDoseDisabled() {
        val d = Driver(AlarmConfig(sessionDoseEnabled = false))
        d.repeat(3) { tick(sessionDose = 50.0) }
        assertThat(d.log).isEmpty()
    }

    // ---- Batteries -----------------------------------------------------------------------------

    @Test
    fun batteryLaddersAreInvertedWithHysteresisAndCharging() {
        val d = Driver()
        d.tick(detBatt = 21)
        assertThat(d.log).isEmpty()
        assertThat(d.tick(detBatt = 20).events.single().level).isEqualTo(AlarmLevel.NOTICE)
        val crit = d.tick(detBatt = 10).events.single()
        assertThat(crit.type).isEqualTo(AlarmEventType.ESCALATED)
        assertThat(crit.level).isEqualTo(AlarmLevel.WARNING)
        assertThat(EnglishAlarmFormatter.spoken(crit)).isEqualTo("Warning. Detector battery 10 percent.")
        // Jitter 10↔11 doesn't flap.
        d.repeat(30) { tick(detBatt = if (t / 1000 % 2 == 0L) 10 else 11) }
        assertThat(d.events(AlarmKind.DETECTOR_BATTERY)).hasSize(2)
        // Charging clears at once.
        assertThat(d.tick(detBatt = 11, detCharging = true).events.single().type).isEqualTo(AlarmEventType.CLEARED)
        // Phone battery, separately, with hold.
        d.tick(phoneBatt = 15)
        assertThat(d.engine.state.of(AlarmKind.PHONE_BATTERY)!!.level).isEqualTo(AlarmLevel.NOTICE)
        d.repeat(4) { tick(phoneBatt = 30) }
        assertThat(d.engine.state.of(AlarmKind.PHONE_BATTERY)).isNotNull()
        d.repeat(2) { tick(phoneBatt = 30) }
        assertThat(d.engine.state.of(AlarmKind.PHONE_BATTERY)).isNull()
    }

    @Test
    fun detectorBatteryFreezesWhileStale() {
        val d = Driver()
        d.tick(detBatt = 5)
        d.repeat(30) { tick(detBatt = 90, msSinceData = 20_000) }
        assertThat(d.engine.state.of(AlarmKind.DETECTOR_BATTERY)).isNotNull()
    }

    // ---- Device-native alarms -----------------------------------------------------------------

    @Test
    fun deviceAlarmsAreMirroredHeldAndDeduplicated() {
        val d = Driver()
        val e = d.tick(device = listOf(DeviceAlarmEvent(DeviceAlarmKind.DOSE_RATE_ALARM1, 12.0))).events.single()
        assertThat(e.kind).isEqualTo(AlarmKind.DEVICE_DOSE_RATE)
        assertThat(e.level).isEqualTo(AlarmLevel.NOTICE) // DR_LEV1 = the app's NOTICE threshold by default
        assertThat(e.deviceAlarm).isEqualTo(DeviceAlarmKind.DOSE_RATE_ALARM1)
        // Repeats refresh the hold silently.
        d.repeat(20) { tick(device = listOf(DeviceAlarmEvent(DeviceAlarmKind.DOSE_RATE_ALARM1))) }
        assertThat(d.events(AlarmKind.DEVICE_DOSE_RATE)).hasSize(1)
        // Level 2 escalates.
        val esc = d.tick(device = listOf(DeviceAlarmEvent(DeviceAlarmKind.DOSE_RATE_ALARM2))).events.single()
        assertThat(esc.type).isEqualTo(AlarmEventType.ESCALATED)
        assertThat(esc.level).isEqualTo(AlarmLevel.WARNING)
        assertThat(EnglishAlarmFormatter.spoken(esc)).isEqualTo("Warning. Detector alarm: dose rate level 2.")
        // Holds expire: WARNING after 30 s → none (ALARM1 hold expired earlier).
        d.repeat(31) { tick() }
        assertThat(d.engine.state.of(AlarmKind.DEVICE_DOSE_RATE)).isNull()
        // Temperature + battery map to their own kinds.
        d.tick(device = listOf(DeviceAlarmEvent(DeviceAlarmKind.TEMPERATURE_TOO_LOW), DeviceAlarmEvent(DeviceAlarmKind.BATTERY_EMPTY_ALARM)))
        assertThat(d.engine.state.of(AlarmKind.DEVICE_TEMPERATURE)!!.level).isEqualTo(AlarmLevel.NOTICE)
        assertThat(d.engine.state.of(AlarmKind.DEVICE_BATTERY)!!.level).isEqualTo(AlarmLevel.WARNING)
        assertThat(EnglishAlarmFormatter.display(d.engine.state.of(AlarmKind.DEVICE_TEMPERATURE)!!)).isEqualTo("Detector too cold")
    }

    @Test
    fun deviceDoseRateLevelsFollowTheWrittenRegisters() {
        // Default: the app writes its NOTICE threshold to DR_LEV1 and its WARNING threshold to DR_LEV2.
        val d = Driver()
        val e1 = d.tick(device = listOf(DeviceAlarmEvent(DeviceAlarmKind.DOSE_RATE_ALARM1, 1.2))).events.single()
        assertThat(e1.level).isEqualTo(AlarmLevel.NOTICE)
        val e2 = d.tick(device = listOf(DeviceAlarmEvent(DeviceAlarmKind.DOSE_RATE_ALARM2, 12.0))).events.single()
        assertThat(e2.type).isEqualTo(AlarmEventType.ESCALATED)
        assertThat(e2.level).isEqualTo(AlarmLevel.WARNING)
        // Off-scale and non-dose-rate device alarms keep their fixed levels.
        assertThat(d.tick(device = listOf(DeviceAlarmEvent(DeviceAlarmKind.DOSE_RATE_OFFSCALE))).events.single().level).isEqualTo(AlarmLevel.DANGER)

        // Configured in tuning: registers written with WARNING / DANGER thresholds.
        val t = Driver(tuning = AlarmTuning(deviceAlarmLevels = mapOf(DeviceAlarmKind.DOSE_RATE_ALARM1 to AlarmLevel.WARNING, DeviceAlarmKind.DOSE_RATE_ALARM2 to AlarmLevel.DANGER)))
        assertThat(t.tick(device = listOf(DeviceAlarmEvent(DeviceAlarmKind.DOSE_RATE_ALARM1))).events.single().level).isEqualTo(AlarmLevel.WARNING)

        // Per-tick override (the user changed thresholds; the app re-wrote the registers).
        val o = Driver()
        val levels = DeviceAlarmLevels.forDoseRateRegisters(level1MicroSvH = 10.0, level2MicroSvH = 100.0, config = AlarmConfig())
        assertThat(levels).containsExactly(DeviceAlarmKind.DOSE_RATE_ALARM1, AlarmLevel.WARNING, DeviceAlarmKind.DOSE_RATE_ALARM2, AlarmLevel.DANGER)
        val u = o.engine.update(AlarmInputs(elapsedMs = 1_000, deviceEvents = listOf(DeviceAlarmEvent(DeviceAlarmKind.DOSE_RATE_ALARM2)), deviceAlarmLevels = levels))
        assertThat(u.events.single().level).isEqualTo(AlarmLevel.DANGER)
    }

    @Test
    fun deviceRegisterLevelsMapToTheLadder() {
        val cfg = AlarmConfig(doseRateNotice = 1.0, doseRateWarning = 10.0, doseRateDanger = 100.0)
        fun of(l1: Double?, l2: Double?) = DeviceAlarmLevels.forDoseRateRegisters(l1, l2, cfg)
        // Exactly the app's thresholds (as written, possibly rounded via µR/h).
        assertThat(of(1.0, 10.0)).containsExactly(DeviceAlarmKind.DOSE_RATE_ALARM1, AlarmLevel.NOTICE, DeviceAlarmKind.DOSE_RATE_ALARM2, AlarmLevel.WARNING)
        assertThat(of(0.9999, 9.996)).containsExactly(DeviceAlarmKind.DOSE_RATE_ALARM1, AlarmLevel.NOTICE, DeviceAlarmKind.DOSE_RATE_ALARM2, AlarmLevel.WARNING)
        // Device left at lower factory levels: never below NOTICE.
        assertThat(of(0.3, 1.0)).containsExactly(DeviceAlarmKind.DOSE_RATE_ALARM1, AlarmLevel.NOTICE, DeviceAlarmKind.DOSE_RATE_ALARM2, AlarmLevel.NOTICE)
        assertThat(of(200.0, 500.0)).containsExactly(DeviceAlarmKind.DOSE_RATE_ALARM1, AlarmLevel.DANGER, DeviceAlarmKind.DOSE_RATE_ALARM2, AlarmLevel.DANGER)
        // Unknown register values: defaults.
        assertThat(of(null, null)).isEqualTo(DeviceAlarmLevels.DEFAULT)
    }

    @Test
    fun deviceCodesMapFromProtocol() {
        assertThat(DeviceAlarmKind.fromCode(10)).isEqualTo(DeviceAlarmKind.DOSE_RATE_ALARM2)
        assertThat(DeviceAlarmKind.fromCode(22)).isEqualTo(DeviceAlarmKind.COUNT_RATE_OFFSCALE)
        assertThat(DeviceAlarmKind.fromCode(4)).isNull() // DOSE_RESET is not an alarm
        assertThat(DeviceAlarmKind.fromCode(7)).isNull() // CHARGE_START
    }

    // ---- State ordering & formatting ----------------------------------------------------------

    @Test
    fun activeListIsOrderedMostUrgentFirst() {
        val d = Driver()
        val u = d.tick(dose = 150.0, ratio = 4.0, sigma = 10.0, hotspot = true, phoneBatt = 15)
        assertThat(u.state.level).isEqualTo(AlarmLevel.DANGER)
        assertThat(u.state.active.map { it.level }).isInOrder(Comparator<AlarmLevel> { a, b -> b.compareTo(a) })
        assertThat(u.state.active.first().kind).isEqualTo(AlarmKind.DOSE_RATE)
        assertThat(u.state.active.map { it.kind }).containsAtLeast(AlarmKind.RELATIVE, AlarmKind.HOTSPOT, AlarmKind.PHONE_BATTERY)
        assertThat(u.events.map { it.kind }).containsExactly(AlarmKind.DOSE_RATE, AlarmKind.RELATIVE, AlarmKind.HOTSPOT, AlarmKind.PHONE_BATTERY)
        assertThat(EnglishAlarmFormatter.spoken(u.events.first())).isEqualTo("High alarm. Dose rate 150 micro-sieverts per hour.")
        assertThat(EnglishAlarmFormatter.display(u.state.active.first())).isEqualTo("Dose rate 150\u00A0μSv/h\u00A0≥\u00A0100")
    }

    @Test
    fun formatterNumbersAndQuietEvents() {
        assertThat(EnglishAlarmFormatter.number(0.25)).isEqualTo("0.25")
        assertThat(EnglishAlarmFormatter.number(1.0)).isEqualTo("1")
        assertThat(EnglishAlarmFormatter.number(2.46)).isEqualTo("2.5")
        assertThat(EnglishAlarmFormatter.number(12.4)).isEqualTo("12")
        assertThat(EnglishAlarmFormatter.number(1234.0)).isEqualTo("1234")
        assertThat(EnglishAlarmFormatter.number(0.0)).isEqualTo("0")
        assertThat(EnglishAlarmFormatter.number(0.00001)).isEqualTo("0")
        val quiet = AlarmEvent(AlarmEventType.RAISED, AlarmKind.DOSE_RATE, AlarmLevel.NOTICE, AlarmLevel.NONE, 1.2, 1.0, 0, announce = false)
        assertThat(EnglishAlarmFormatter.spoken(quiet)).isNull()
        val lost = AlarmEvent(AlarmEventType.RAISED, AlarmKind.CONNECTION, AlarmLevel.CONNECTION_LOST, AlarmLevel.NONE, 15.0, 15.0, 0, true)
        assertThat(EnglishAlarmFormatter.spoken(lost)).isEqualTo("Connection lost. Check the detector.")
        assertThat(EnglishAlarmFormatter.levelLabel(AlarmLevel.DANGER)).isEqualTo("High alarm")
    }

    @Test
    fun resetForgetsEverything() {
        val d = Driver()
        d.tick(dose = 150.0)
        d.engine.reset()
        assertThat(d.engine.state).isEqualTo(AlarmState.NONE)
        assertThat(d.tick(dose = 150.0).events.single().announce).isTrue()
    }

    @Test
    fun configChangeAppliesAtNextUpdate() {
        val d = Driver()
        d.tick(dose = 3.0)
        assertThat(d.level).isEqualTo(AlarmLevel.NOTICE)
        d.engine.config = AlarmConfig(doseRateNotice = 0.5, doseRateWarning = 2.0, doseRateDanger = 50.0)
        assertThat(d.tick(dose = 3.0).events.single().type).isEqualTo(AlarmEventType.ESCALATED)
    }

    // ---- Review regressions ------------------------------------------------------------------

    @Test
    fun reRaiseAfterSpokenAllClearIsAlwaysAnnounced() {
        val d = Driver()
        d.tick(dose = 150.0)
        d.repeat(6) { tick(dose = 0.1) }
        val clear = d.log.last()
        assertThat(clear.type).isEqualTo(AlarmEventType.CLEARED)
        assertThat(clear.announce).isTrue() // DANGER clears are never deferred
        val warn = d.tick(dose = 15.0).events.single()
        assertThat(warn.type).isEqualTo(AlarmEventType.RAISED)
        assertThat(warn.announce).isTrue()
    }

    @Test
    fun deferredAllClearIsAnnouncedAfterCooldown() {
        val d = Driver()
        d.tick(dose = 1.5) // t = 1 s, announced
        d.repeat(6) { tick(dose = 0.1) }
        assertThat(d.log.last().announce).isFalse()
        d.repeat(30) { tick(dose = 0.1) }
        val clears = d.events(AlarmKind.DOSE_RATE).filter { it.type == AlarmEventType.CLEARED }
        assertThat(clears.map { it.announce }).containsExactly(false, true).inOrder()
        assertThat(clears.last().elapsedMs).isEqualTo(31_000L)
        assertThat(clears.last().previousLevel).isEqualTo(AlarmLevel.NOTICE)
        assertThat(EnglishAlarmFormatter.spoken(clears.last())).isEqualTo("Dose rate back to normal.")
        // Only once.
        d.repeat(60) { tick(dose = 0.1) }
        assertThat(d.events(AlarmKind.DOSE_RATE).count { it.type == AlarmEventType.CLEARED }).isEqualTo(2)
    }

    @Test
    fun nullRatioOrHotspotFlagFreezesInsteadOfClearing() {
        val d = Driver()
        d.tick(ratio = 5.0, sigma = 10.0, hotspot = true)
        assertThat(d.engine.state.of(AlarmKind.RELATIVE)).isNotNull()
        d.repeat(20) { tick(ratio = null, bgKnown = true, hotspot = null) }
        assertThat(d.engine.state.of(AlarmKind.RELATIVE)).isNotNull()
        assertThat(d.engine.state.of(AlarmKind.HOTSPOT)).isNotNull()
        assertThat(d.log.none { it.type == AlarmEventType.CLEARED }).isTrue()
    }

    @Test
    fun nonFiniteSigmaDoesNotBlockRelativeAlarm() {
        val d = Driver()
        assertThat(d.tick(ratio = 20.0, sigma = Double.NaN).events.single().kind).isEqualTo(AlarmKind.RELATIVE)
    }

    @Test
    fun zeroNoDataWarnIsClampedAndDoesNotFreezeDanger() {
        val d = Driver(AlarmConfig(noDataWarnMs = 0, noDataAlarmMs = 0))
        val u = d.tick(dose = 150.0, msSinceData = 500)
        assertThat(u.state.level).isEqualTo(AlarmLevel.DANGER)
        assertThat(u.state.of(AlarmKind.CONNECTION)).isNull()
        assertThat(d.tick(dose = 150.0, msSinceData = 2_500).state.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
    }

    @Test
    fun deviceAlarmExpiryIsQuiet() {
        val d = Driver()
        d.tick(device = listOf(DeviceAlarmEvent(DeviceAlarmKind.DOSE_RATE_ALARM2)))
        d.repeat(31) { tick() }
        val c = d.events(AlarmKind.DEVICE_DOSE_RATE).last()
        assertThat(c.type).isEqualTo(AlarmEventType.CLEARED)
        assertThat(c.announce).isFalse()
        d.repeat(60) { tick() }
        assertThat(d.events(AlarmKind.DEVICE_DOSE_RATE).count { it.announce && it.type == AlarmEventType.CLEARED }).isEqualTo(0)
    }

    @Test
    fun sessionDoseResetSurvivesNullTick() {
        val d = Driver()
        d.tick(sessionDose = 12.0)
        d.engine.resetSessionDose()
        d.tick(sessionDose = null)
        d.tick(sessionDose = 12.0) // counter not yet reset by the app
        assertThat(d.engine.state.of(AlarmKind.SESSION_DOSE)).isNull()
        d.tick(sessionDose = 0.0)
        assertThat(d.tick(sessionDose = 10.0).events.single().type).isEqualTo(AlarmEventType.RAISED)
    }
}
