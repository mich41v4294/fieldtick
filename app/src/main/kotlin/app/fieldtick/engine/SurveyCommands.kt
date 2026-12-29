package app.fieldtick.engine

import app.fieldtick.audio.speech.RockPrompt
import app.fieldtick.ble.FoundDevice
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.session.Target
import app.fieldtick.signal.RockProtocol
import app.fieldtick.signal.RockProtocolSetup
import kotlinx.coroutines.flow.Flow

/**
 * Commands that act on a running survey. Implemented by [SurveyEngine]; all are safe to call from
 * any thread. Fire-and-forget commands log a reason (visible in [SurveyState.log]) when they cannot
 * run, e.g. "not connected". Suspending commands return a [Result] (or null) for UI feedback.
 */
interface EngineCommands {
    // ---- background --------------------------------------------------------------------------
    /** Starts a 60 s "set background" capture (progress in [SurveyState.background]). */
    fun captureBackground()
    /** Ends a running capture early (accepted if ≥ 10 s), else no-op. */
    fun finishBackgroundCaptureNow()
    fun cancelBackgroundCapture()
    /** Forgets the captured background of the connected detector (back to the automatic estimate). */
    fun clearBackground()

    // ---- alarms & audio ----------------------------------------------------------------------
    /** Acknowledges every active alarm (silences re-alerts until the level rises; DANGER/LOST snooze 2 min). */
    fun acknowledgeAlarms()
    /** Speaks the current reading now. */
    fun announceNow()
    fun setMuted(muted: Boolean)
    fun toggleMute()

    // ---- recording ---------------------------------------------------------------------------
    /** Starts recording samples + GPS into a new session (needs a connected detector). */
    fun startRecording()
    fun stopRecording()

    // ---- finds & rocks -----------------------------------------------------------------------
    /**
     * Marks a find at the current GPS fix (if fresh) with the peak dose/cps of the last ~10 s.
     * @return the new find id, or null if it could not be saved.
     */
    suspend fun markFind(note: String? = null): Long?
    /** Deletes a just-marked find when the user chooses Undo. */
    suspend fun undoFind(findId: Long): Boolean = false
    /** Starts a rock measurement (hold the rock against the detector). */
    fun startRockMeasurement()
    /** Stops the measurement now and saves the result (if past warm-up). */
    fun finishRockMeasurement()
    fun cancelRockMeasurement()

    /**
     * Starts a standard measurement ("FieldTick Rock Protocol v1", [RockProtocol]): protocol counting rule
     * (≥ 180 s counted, then until 3 %), and protocol metadata + compliance flags saved with the result.
     * When [findId] is set, the result is linked to that existing find instead of an automatically created one.
     */
    fun startStandardRockMeasurement(setup: RockProtocolSetup, findId: Long? = null) = startRockMeasurement()

    /**
     * While the standard-measurement wizard is open, [setup] is armed: the watch's rock button then starts a
     * *standard* measurement. Null disarms (wizard closed).
     */
    fun armRockProtocol(setup: RockProtocolSetup?, findId: Long? = null) {}

    /** Speaks a step prompt of the standard measurement (earbuds / speaker), if speech is available. */
    fun speakRockPrompt(prompt: RockPrompt) {}

    // ---- peak locator ------------------------------------------------------------------------
    /** Estimates the peak now from the last minute and a half of the walk (a hotspot's end does this by itself). */
    fun requestPeakEstimate() {}
    /** Forgets the current estimate (pin and card go away). */
    fun dismissPeak() {}
    /** Marks a find at the estimated peak position (its accuracy is the estimate's radius); null without an estimate. */
    suspend fun markPeakFind(): Long? = null
    /** Starts the pinpoint mode against the current estimate's peak (or the recent maximum). */
    fun startPinpoint() {}
    fun stopPinpoint() {}
    /** Forgets the peak hold of the pinpoint mode. */
    fun resetPinpointHold() {}
    /** Plays (or not) the pinpoint pitch in the audio while the pinpoint mode runs. */
    fun setPinpointAudio(on: Boolean) {}

    // ---- spectrum ----------------------------------------------------------------------------
    /** Reads the current (or accumulated) spectrum into [SurveyState.spectrum], with an isotope hint. */
    suspend fun readSpectrum(accumulated: Boolean = false): Result<Spectrum>
    suspend fun resetSpectrum(): Result<Unit>
    /**
     * Reads a spectrum from the detector and stores it: the since-reset spectrum, or the accumulated one when
     * [accumulated]. With [isBackground] it becomes the detector's background (used for isotope hints at once).
     * @return the stored spectrum id.
     */
    suspend fun saveSpectrumSnapshot(name: String, isBackground: Boolean = false, accumulated: Boolean = false): Result<Long>

    // ---- detector controls -------------------------------------------------------------------
    /** Makes the detector beep (to find it in tall grass). */
    fun locatorBeep()
    suspend fun syncDeviceTime(): Result<Unit>
    /** Resets the detector's own accumulated dose counter. */
    suspend fun resetDeviceDose(): Result<Unit>
    /** @param brightness 0..9; @param autoOffS one of 5, 10, 15, 30 (null = leave unchanged). */
    suspend fun setDeviceDisplay(brightness: Int? = null, autoOffS: Int? = null): Result<Unit>
    suspend fun setDeviceSound(on: Boolean): Result<Unit>
    suspend fun setDeviceVibration(on: Boolean): Result<Unit>
    /** Reads, logs and (re)writes the detector's backup alarm config (clicks off, alarm beep/vibration on, DR levels). */
    suspend fun writeDeviceAlarms(): Result<DeviceAlarmState>

    /**
     * Runs any detector command (diagnostics, firmware info, settings snapshot/restore …) on the connected
     * detector. Fails with [app.fieldtick.detector.UnsupportedCapabilityException] without touching the link when
     * the detector lacks a capability the command needs, and with a state error when nothing is connected.
     */
    suspend fun <R> executeDetector(command: DetectorCommand<R>): Result<R> =
        Result.failure(UnsupportedOperationException("${command.name}: not available"))

    /**
     * Turns the detector off ([DetectorCommand.PowerOff], confirmed by the user). The expected disconnect is armed
     * first: no connection-lost alarm on phone or watch, no auto-reconnect; the survey then ends normally.
     */
    suspend fun powerOffDetector(): Result<app.fieldtick.detector.PowerOffResult> =
        Result.failure(UnsupportedOperationException("power off: not available"))

    /** Re-reads the detector's own alarm levels into [DeviceInfo.alarmRegisters] (after a manual change). */
    suspend fun refreshDeviceAlarms(): Result<DeviceAlarmState> = Result.failure(UnsupportedOperationException("not available"))

    // ---- watch -------------------------------------------------------------------------------
    /** Data Layer round trip test; null when no watch answered. */
    suspend fun pingWatch(): Long?
}

/**
 * The single UI-facing command surface: survey lifecycle (which needs the foreground service) plus
 * every [EngineCommands]. Obtain from `AppGraph.commands`.
 */
interface SurveyCommands : EngineCommands {
    /**
     * Starts (or switches to) a survey with [target] from a user-visible context: remembers the target,
     * starts the foreground service (with location when permitted) and enables audio.
     */
    fun start(target: Target)

    /**
     * Ends the survey. Keeps the remembered detector but turns auto-resume off (no automatic restart when
     * the detector comes into range) until the next [start].
     */
    fun stop()

    /** Ends the survey and disables auto-resume so another app (e.g. the detector vendor's) can connect. */
    fun releaseDetector()

    /** Enables audio for a survey that was started in the background (auto-reconnect/CDM). Call from a visible UI. */
    fun enableAudio()

    /** Scans for nearby detectors (needs BLUETOOTH_SCAN). Collect with a timeout. */
    fun scan(): Flow<FoundDevice>

    /** The remembered detector, if any. */
    fun savedTarget(): Target?
}
