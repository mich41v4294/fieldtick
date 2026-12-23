package app.fieldtick.alarms

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel

/**
 * Pure-Kotlin alarm rule engine. Call [update] once per tick (≥ 1 Hz, also when no samples arrive) and hand
 * the returned [AlarmEvent]s to the outputs layer; render [AlarmState].
 *
 * Semantics:
 * - **Raise immediately**; a ladder level is **lowered only** after the value has been below
 *   `hysteresisFraction` (80 %) of that level's threshold for `clearHoldMs` (5 s). Battery rules are inverted
 *   (low is bad): they clear once the level is `batteryHysteresisPct` above the threshold for `clearHoldMs`,
 *   or at once when charging.
 * - **Stale data** (no sample for ≥ `noDataWarnMs`): CONNECTION goes WARNING, then CONNECTION_LOST (the top
 *   level). All detector-derived rules freeze — they neither clear nor raise, and their hysteresis timers
 *   restart once data returns.
 * - **Cooldown**: a rule that re-raises within `cooldownMs` of its last announced raise (at the same or a
 *   lower level) emits RAISED with `announce = false`; its later CLEARED is also quiet. DANGER and
 *   CONNECTION_LOST are never suppressed. Escalations are always announced.
 * - **Re-alert**: unacknowledged active alarms repeat (REALERT) every `reAlert…Ms` for their level.
 * - **Acknowledge** silences re-alerts until the level goes **up** (escalation clears the ack; a
 *   de-escalation keeps it — the user already acknowledged something worse). DANGER and CONNECTION_LOST can't
 *   be muted for good: after `ackSnoozeMs` they re-alert and the ack lapses.
 * - **Momentary** rules: HOTSPOT follows the detector flag with a minimum hold of `hotspotHoldMs`; device
 *   alarm events hold for `deviceEventHoldMs` (repeats refresh the hold without new announcements).
 * - **Session dose** latches at WARNING until the dose drops (device dose reset) or [resetSessionDose].
 *
 * Not thread-safe: use from one coroutine/thread.
 */
class AlarmEngine(
    config: AlarmConfig = AlarmConfig(),
    val tuning: AlarmTuning = AlarmTuning(),
) {
    /** User thresholds; may be replaced at any time, applied at the next [update]. */
    var config: AlarmConfig = config

    private class Rule(val kind: AlarmKind) {
        var level = AlarmLevel.NONE
        var value: Double? = null
        var threshold: Double? = null
        var raisedAt = 0L
        var levelSince = 0L
        var belowSince: Long? = null
        var lastAlertAt = 0L
        var acked = false
        var ackedAt = 0L
        var episodeAnnounced = false
        var lastAnnouncedRaiseAt: Long? = null
        var lastAnnouncedRaiseLevel = AlarmLevel.NONE
        var deviceAlarm: DeviceAlarmKind? = null

        // Momentary rules
        var momentaryUntil = Long.MIN_VALUE
        val deviceHolds = HashMap<DeviceAlarmKind, Pair<Long, Double?>>() // kind → (until, value)
    }

    private val rules = AlarmKind.entries.associateWith { Rule(it) }
    private var sessionDoseResetPending = false
    private var lastElapsed = Long.MIN_VALUE

    /** State after the last [update]. */
    var state: AlarmState = AlarmState.NONE
        private set

    /**
     * Acknowledge [kind] (or every active alarm when null) at [elapsedMs]. Silences re-alerts; see class docs.
     * Returns the new state.
     */
    fun acknowledge(kind: AlarmKind? = null, elapsedMs: Long = lastElapsed): AlarmState {
        for (r in rules.values) {
            if (r.level == AlarmLevel.NONE) continue
            if (kind != null && r.kind != kind) continue
            r.acked = true
            r.ackedAt = elapsedMs
        }
        state = buildState()
        return state
    }

    /** The session dose was reset (new session): clear the latched session-dose alarm at the next update. */
    fun resetSessionDose() {
        sessionDoseResetPending = true
    }

    /** Forget everything (e.g. app restart of the session). */
    fun reset() {
        for (r in rules.values) {
            r.level = AlarmLevel.NONE; r.belowSince = null; r.acked = false; r.episodeAnnounced = false
            r.lastAnnouncedRaiseAt = null; r.lastAnnouncedRaiseLevel = AlarmLevel.NONE; r.momentaryUntil = Long.MIN_VALUE
            r.deviceHolds.clear(); r.value = null; r.threshold = null; r.deviceAlarm = null
        }
        sessionDoseResetPending = false
        state = AlarmState.NONE
    }

    fun update(input: AlarmInputs): AlarmUpdate {
        val now = input.elapsedMs
        lastElapsed = now
        val events = ArrayList<AlarmEvent>()
        val cfg = config
        val stale = input.msSinceLastData != null && input.msSinceLastData >= cfg.noDataWarnMs

        // ---- Connection --------------------------------------------------------------------------
        run {
            val r = rules.getValue(AlarmKind.CONNECTION)
            val ms = input.msSinceLastData
            val (target, thr) = when {
                ms == null -> AlarmLevel.NONE to null
                ms >= cfg.noDataAlarmMs -> AlarmLevel.CONNECTION_LOST to cfg.noDataAlarmMs / 1000.0
                ms >= cfg.noDataWarnMs -> AlarmLevel.WARNING to cfg.noDataWarnMs / 1000.0
                else -> AlarmLevel.NONE to null
            }
            // Monitoring stopped (session ended / detector released): clear quietly, it was not "restored".
            if (ms == null && r.level != AlarmLevel.NONE) r.episodeAnnounced = false
            transition(r, target, now, ms?.let { it / 1000.0 }, thr, events)
        }

        // ---- Absolute dose rate --------------------------------------------------------------------
        run {
            val r = rules.getValue(AlarmKind.DOSE_RATE)
            val v = if (stale) null else input.doseRateMicroSvH?.takeIf { it.isFinite() }
            val ladder = listOf(
                AlarmLevel.NOTICE to cfg.doseRateNotice,
                AlarmLevel.WARNING to cfg.doseRateWarning,
                AlarmLevel.DANGER to cfg.doseRateDanger,
            ).filter { it.second > 0 && it.second.isFinite() }
            ladderRule(r, v, ladder, now, events, raiseAllowed = true)
        }

        // ---- Relative to background ---------------------------------------------------------------
        run {
            val r = rules.getValue(AlarmKind.RELATIVE)
            if (!cfg.relativeEnabled) {
                transition(r, AlarmLevel.NONE, now, r.value, r.threshold, events)
            } else if (stale) {
                ladderRule(r, null, emptyList(), now, events, raiseAllowed = false)
            } else if (input.ratio == null || !input.ratio.isFinite()) {
                // Background unknown → the rule is off.
                transition(r, AlarmLevel.NONE, now, null, null, events)
            } else {
                val ladder = listOf(
                    AlarmLevel.NOTICE to cfg.relativeInteresting,
                    AlarmLevel.WARNING to cfg.relativeHot,
                ).filter { it.second > 0 && it.second.isFinite() }
                val significant = input.sigma == null || input.sigma >= tuning.relativeMinSigma
                ladderRule(r, input.ratio, ladder, now, events, raiseAllowed = significant)
            }
        }

        // ---- Hotspot (momentary) ------------------------------------------------------------------
        run {
            val r = rules.getValue(AlarmKind.HOTSPOT)
            if (!cfg.hotspotEnabled) {
                r.momentaryUntil = Long.MIN_VALUE
                transition(r, AlarmLevel.NONE, now, r.value, r.threshold, events)
            } else if (!stale) {
                if (input.hotspotActive) r.momentaryUntil = now + tuning.hotspotHoldMs
                val active = input.hotspotActive || now < r.momentaryUntil
                val value = if (input.hotspotActive) input.sigma ?: r.value else r.value
                transition(r, if (active) AlarmLevel.NOTICE else AlarmLevel.NONE, now, value, cfg.hotspotSigma, events)
            } else {
                transition(r, r.level, now, r.value, r.threshold, events)
            }
        }

        // ---- Session dose (latching) --------------------------------------------------------------
        run {
            val r = rules.getValue(AlarmKind.SESSION_DOSE)
            val dose = input.sessionDoseMicroSv?.takeIf { it.isFinite() }
            val thr = cfg.sessionDoseMicroSv
            val target = when {
                !cfg.sessionDoseEnabled || thr <= 0 -> AlarmLevel.NONE
                sessionDoseResetPending -> AlarmLevel.NONE
                dose == null -> r.level
                dose >= thr -> AlarmLevel.WARNING
                r.level != AlarmLevel.NONE && dose >= thr * tuning.hysteresisFraction -> r.level
                else -> AlarmLevel.NONE
            }
            if (sessionDoseResetPending && (dose == null || dose < thr)) sessionDoseResetPending = false
            transition(r, target, now, dose ?: r.value, thr, events)
        }

        // ---- Batteries (inverted ladders) ---------------------------------------------------------
        batteryRule(
            rules.getValue(AlarmKind.DETECTOR_BATTERY),
            if (stale) null else input.detectorBatteryPct,
            input.detectorCharging && !stale,
            cfg.detectorBatteryWarnPct, cfg.detectorBatteryCriticalPct, now, events,
        )
        batteryRule(
            rules.getValue(AlarmKind.PHONE_BATTERY),
            input.phoneBatteryPct, input.phoneCharging,
            cfg.phoneBatteryWarnPct, cfg.phoneBatteryCriticalPct, now, events,
        )

        // ---- Device-native alarms (momentary, mirrored) -------------------------------------------
        for (ev in input.deviceEvents) {
            val r = rules.getValue(ev.kind.alarmKind)
            r.deviceHolds[ev.kind] = (now + tuning.deviceEventHoldMs) to ev.value
        }
        for (kind in DEVICE_KINDS) {
            val r = rules.getValue(kind)
            r.deviceHolds.entries.removeIf { it.value.first <= now }
            val top = r.deviceHolds.entries.maxWithOrNull(compareBy({ it.key.level }, { it.key.code }))
            r.deviceAlarm = top?.key ?: r.deviceAlarm
            transition(r, top?.key?.level ?: AlarmLevel.NONE, now, top?.value?.second, null, events)
        }

        state = buildState()
        return AlarmUpdate(state, events)
    }

    // ------------------------------------------------------------------------------------------------

    /**
     * Ascending ladder. [v] null → freeze (no change, hysteresis timer restarts). [raiseAllowed] false → may
     * hold or lower, but not raise.
     */
    private fun ladderRule(
        r: Rule,
        v: Double?,
        ladder: List<Pair<AlarmLevel, Double>>,
        now: Long,
        events: MutableList<AlarmEvent>,
        raiseAllowed: Boolean,
    ) {
        if (v == null) {
            r.belowSince = null
            transition(r, r.level, now, r.value, r.threshold, events)
            return
        }
        fun thresholdOf(level: AlarmLevel) = ladder.firstOrNull { it.first == level }?.second
        val raiseLevel = ladder.filter { v >= it.second }.maxOfOrNull { it.first } ?: AlarmLevel.NONE
        val target: AlarmLevel
        if (raiseLevel > r.level && raiseAllowed) {
            target = raiseLevel
            r.belowSince = null
        } else if (r.level == AlarmLevel.NONE) {
            target = AlarmLevel.NONE
        } else {
            // Highest level (≤ current) the value still supports within the hysteresis band.
            val hold = ladder.filter { it.first <= r.level && v >= it.second * tuning.hysteresisFraction }
                .maxOfOrNull { it.first } ?: AlarmLevel.NONE
            val currentStillDefined = thresholdOf(r.level) != null
            if (hold >= r.level && currentStillDefined) {
                r.belowSince = null
                target = r.level
            } else {
                val since = r.belowSince ?: now.also { r.belowSince = it }
                target = if (now - since >= tuning.clearHoldMs || !currentStillDefined) {
                    r.belowSince = null
                    maxOf(hold, if (raiseAllowed) raiseLevel else AlarmLevel.NONE)
                } else {
                    r.level
                }
            }
        }
        transition(r, target, now, v, thresholdOf(target) ?: thresholdOf(r.level), events)
    }

    private fun batteryRule(
        r: Rule,
        pct: Int?,
        charging: Boolean,
        warnPct: Int,
        criticalPct: Int,
        now: Long,
        events: MutableList<AlarmEvent>,
    ) {
        if (charging) {
            r.belowSince = null
            transition(r, AlarmLevel.NONE, now, pct?.toDouble() ?: r.value, r.threshold, events)
            return
        }
        if (pct == null) {
            r.belowSince = null
            transition(r, r.level, now, r.value, r.threshold, events)
            return
        }
        val ladder = listOf(AlarmLevel.NOTICE to warnPct, AlarmLevel.WARNING to criticalPct).filter { it.second > 0 }
        fun thr(level: AlarmLevel) = ladder.firstOrNull { it.first == level }?.second
        val raiseLevel = ladder.filter { pct <= it.second }.maxOfOrNull { it.first } ?: AlarmLevel.NONE
        val target = when {
            raiseLevel > r.level -> { r.belowSince = null; raiseLevel }
            r.level == AlarmLevel.NONE -> AlarmLevel.NONE
            else -> {
                val hold = ladder.filter { it.first <= r.level && pct < it.second + tuning.batteryHysteresisPct }
                    .maxOfOrNull { it.first } ?: AlarmLevel.NONE
                if (hold >= r.level) {
                    r.belowSince = null
                    r.level
                } else {
                    val since = r.belowSince ?: now.also { r.belowSince = it }
                    if (now - since >= tuning.clearHoldMs) { r.belowSince = null; hold } else r.level
                }
            }
        }
        transition(r, target, now, pct.toDouble(), (thr(target) ?: thr(r.level))?.toDouble(), events)
    }

    private fun reAlertInterval(level: AlarmLevel): Long? = when (level) {
        AlarmLevel.NONE -> null
        AlarmLevel.NOTICE -> tuning.reAlertNoticeMs
        AlarmLevel.WARNING -> tuning.reAlertWarningMs
        AlarmLevel.DANGER -> tuning.reAlertDangerMs
        AlarmLevel.CONNECTION_LOST -> tuning.reAlertConnectionLostMs
    }

    private fun unmutable(level: AlarmLevel) = level == AlarmLevel.DANGER || level == AlarmLevel.CONNECTION_LOST

    private fun transition(
        r: Rule,
        target: AlarmLevel,
        now: Long,
        value: Double?,
        threshold: Double?,
        events: MutableList<AlarmEvent>,
    ) {
        val prev = r.level
        fun event(type: AlarmEventType, announce: Boolean) = AlarmEvent(
            type, r.kind, r.level, prev, r.value, r.threshold, now, announce, r.deviceAlarm,
        )
        if (target == prev) {
            if (prev == AlarmLevel.NONE) return
            r.value = value
            if (threshold != null) r.threshold = threshold
            val interval = reAlertInterval(prev)
            if (r.acked && unmutable(prev) && now - r.ackedAt >= tuning.ackSnoozeMs) {
                r.acked = false
                r.lastAlertAt = now
                events += event(AlarmEventType.REALERT, true)
            } else if (!r.acked && interval != null && now - r.lastAlertAt >= interval) {
                r.lastAlertAt = now
                events += event(AlarmEventType.REALERT, true)
            }
            return
        }
        r.value = value
        r.threshold = threshold
        when {
            prev == AlarmLevel.NONE -> {
                val cooldown = if (r.kind == AlarmKind.HOTSPOT) tuning.hotspotCooldownMs else tuning.cooldownMs
                val last = r.lastAnnouncedRaiseAt
                val suppressed = !unmutable(target) && last != null && now - last < cooldown && target <= r.lastAnnouncedRaiseLevel
                r.level = target
                r.raisedAt = now
                r.levelSince = now
                r.lastAlertAt = now
                r.acked = false
                r.episodeAnnounced = !suppressed
                if (!suppressed) {
                    r.lastAnnouncedRaiseAt = now
                    r.lastAnnouncedRaiseLevel = target
                }
                events += event(AlarmEventType.RAISED, !suppressed)
            }
            target == AlarmLevel.NONE -> {
                val announce = r.episodeAnnounced
                r.level = AlarmLevel.NONE
                r.acked = false
                r.belowSince = null
                events += event(AlarmEventType.CLEARED, announce)
                r.episodeAnnounced = false
                r.deviceAlarm = null
            }
            target > prev -> {
                r.level = target
                r.levelSince = now
                r.lastAlertAt = now
                r.acked = false
                r.episodeAnnounced = true
                r.lastAnnouncedRaiseAt = now
                r.lastAnnouncedRaiseLevel = maxOf(target, r.lastAnnouncedRaiseLevel)
                events += event(AlarmEventType.ESCALATED, true)
            }
            else -> {
                r.level = target
                r.levelSince = now
                r.lastAlertAt = now
                events += event(AlarmEventType.DEESCALATED, r.episodeAnnounced)
            }
        }
    }

    private fun buildState(): AlarmState {
        val active = rules.values.filter { it.level != AlarmLevel.NONE }
            .map { ActiveAlarm(it.kind, it.level, it.value, it.threshold, it.raisedAt, it.levelSince, it.acked, it.deviceAlarm) }
            .sortedWith(compareByDescending<ActiveAlarm> { it.level }.thenBy { it.kind.ordinal }.thenByDescending { it.raisedAtMs })
        return AlarmState(active.firstOrNull()?.level ?: AlarmLevel.NONE, active)
    }

    private companion object {
        val DEVICE_KINDS = listOf(
            AlarmKind.DEVICE_DOSE_RATE, AlarmKind.DEVICE_DOSE, AlarmKind.DEVICE_COUNT_RATE,
            AlarmKind.DEVICE_TEMPERATURE, AlarmKind.DEVICE_BATTERY,
        )
    }
}
