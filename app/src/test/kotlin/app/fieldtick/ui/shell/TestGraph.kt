package app.fieldtick.ui.shell

import app.fieldtick.AppGraph
import app.fieldtick.FieldTickApp
import app.fieldtick.ble.FoundDevice
import app.fieldtick.engine.DeviceAlarmState
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AppSettings
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.prefs.UiPrefsStore
import app.fieldtick.engine.Spectrum
import app.fieldtick.session.Target
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicInteger

/** Records every command; returns benign results. */
class FakeCommands(private val state: MutableStateFlow<SurveyState>? = null) : SurveyCommands {
    val calls = mutableListOf<String>()
    var nextFindId: Long? = 1L
    private fun c(name: String) { synchronized(calls) { calls += name } }

    override fun start(target: Target) = c("start:$target")
    override fun stop() = c("stop")
    override fun releaseDetector() = c("release")
    override fun enableAudio() = c("enableAudio")
    override fun scan(): Flow<FoundDevice> = emptyFlow()
    override fun savedTarget(): Target? = null
    override fun captureBackground() = c("captureBackground")
    override fun finishBackgroundCaptureNow() = c("finishBackground")
    override fun cancelBackgroundCapture() = c("cancelBackground")
    override fun clearBackground() = c("clearBackground")
    override fun acknowledgeAlarms() = c("ack")
    override fun announceNow() = c("announce")
    override fun setMuted(muted: Boolean) = c("muted:$muted")
    override fun toggleMute() = c("toggleMute")
    override fun startRecording() = c("startRecording")
    override fun stopRecording() = c("stopRecording")
    override suspend fun markFind(note: String?): Long? { c("markFind"); return nextFindId }
    override suspend fun undoFind(findId: Long): Boolean { c("undoFind:$findId"); return true }
    override fun startRockMeasurement() = c("startRock")
    override fun finishRockMeasurement() = c("finishRock")
    override fun cancelRockMeasurement() = c("cancelRock")
    override suspend fun readSpectrum(accumulated: Boolean): Result<Spectrum> { c("readSpectrum"); return Result.failure(IllegalStateException("fake")) }
    override suspend fun resetSpectrum(): Result<Unit> { c("resetSpectrum"); return Result.success(Unit) }
    override suspend fun saveSpectrumSnapshot(name: String, isBackground: Boolean, accumulated: Boolean): Result<Long> { c("saveSpectrum"); return Result.success(1) }
    override fun locatorBeep() = c("locator")
    override suspend fun syncDeviceTime(): Result<Unit> { c("syncTime"); return Result.success(Unit) }
    override suspend fun resetDeviceDose(): Result<Unit> { c("resetDose"); return Result.success(Unit) }
    override suspend fun setDeviceDisplay(brightness: Int?, autoOffS: Int?): Result<Unit> { c("display"); return Result.success(Unit) }
    override suspend fun setDeviceSound(on: Boolean): Result<Unit> { c("sound:$on"); return Result.success(Unit) }
    override suspend fun setDeviceVibration(on: Boolean): Result<Unit> { c("vibration:$on"); return Result.success(Unit) }
    override suspend fun writeDeviceAlarms(): Result<DeviceAlarmState> { c("writeAlarms"); return Result.success(DeviceAlarmState()) }
    override suspend fun pingWatch(): Long? { c("ping"); return null }
}

/**
 * The real graph with the survey replaced by fakes: deterministic state, recorded commands, in-memory
 * settings and a per-test UI-prefs file. Data (Room) stays real under Robolectric.
 */
class TestGraph(
    app: FieldTickApp,
    initial: SurveyState = SurveyState(),
    initialSettings: AppSettings = AppSettings(),
    initialPrefs: UiPrefs = UiPrefs(onboardingDone = true, safetyAccepted = true),
) : AppGraph(app) {
    val surveyState = MutableStateFlow(initial)
    val fakeCommands = FakeCommands(surveyState)
    val settingsState = MutableStateFlow(initialSettings)
    override val state: StateFlow<SurveyState> get() = surveyState
    override val commands: SurveyCommands get() = fakeCommands
    override val settings: Flow<AppSettings> get() = settingsState
    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings): AppSettings {
        settingsState.update(transform)
        return settingsState.value
    }
    override val uiPrefs: UiPrefsStore = UiPrefsStore.create(
        app, CoroutineScope(SupervisorJob() + Dispatchers.IO), "ui_test_${counter.incrementAndGet()}_${System.nanoTime()}",
    ).also { store -> kotlinx.coroutines.runBlocking { store.update { initialPrefs } } }

    private companion object {
        val counter = AtomicInteger()
    }
}
