package app.fieldtick.ui.device

import app.fieldtick.ble.FoundDevice
import app.fieldtick.engine.DeviceAlarmState
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.Spectrum
import app.fieldtick.session.Target
import app.fieldtick.ui.connect.CompanionPort
import app.fieldtick.ui.connect.DetectorMemory
import app.fieldtick.ui.connect.DisplayMemory
import app.fieldtick.ui.connect.TextResolver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

/** Records every call; suspending commands answer with [result] (or wait for [gate] when set). */
class FakeSurveyCommands : SurveyCommands {
    val calls = mutableListOf<String>()
    var result: Result<Unit> = Result.success(Unit)
    var registers: Result<DeviceAlarmState> = Result.success(
        DeviceAlarmState(app.fieldtick.detector.DeviceAlarmSettings(soundOn = true, vibrationOn = true), backupAlarmsWritten = true),
    )
    /** Answers of [executeDetector] by command class; missing = failure. */
    val detectorAnswers = mutableMapOf<Class<*>, Any>()
    val executed = mutableListOf<app.fieldtick.detector.DetectorCommand<*>>()
    var gate: CompletableDeferred<Unit>? = null
    var pingRtt: Long? = 42
    var saved: Target? = null
    val scanFlow = MutableSharedFlow<FoundDevice>()

    private suspend fun answer(name: String): Result<Unit> {
        calls += name
        gate?.await()
        return result
    }

    override fun start(target: Target) { calls += "start:$target"; saved = target }
    override fun stop() { calls += "stop" }
    override fun releaseDetector() { calls += "release" }
    override fun enableAudio() { calls += "enableAudio" }
    override fun scan(): Flow<FoundDevice> { calls += "scan"; return scanFlow }
    override fun savedTarget(): Target? = saved
    override fun captureBackground() { calls += "captureBackground" }
    override fun finishBackgroundCaptureNow() { calls += "finishBackground" }
    override fun cancelBackgroundCapture() { calls += "cancelBackground" }
    override fun clearBackground() { calls += "clearBackground" }
    override fun acknowledgeAlarms() { calls += "ack" }
    override fun announceNow() { calls += "announce" }
    override fun setMuted(muted: Boolean) { calls += "muted:$muted" }
    override fun toggleMute() { calls += "toggleMute" }
    override fun startRecording() { calls += "startRecording" }
    override fun stopRecording() { calls += "stopRecording" }
    override suspend fun markFind(note: String?): Long? { calls += "markFind"; return 1 }
    override suspend fun undoFind(findId: Long): Boolean { calls += "undoFind:$findId"; return true }
    override fun startRockMeasurement() { calls += "startRock" }
    override fun finishRockMeasurement() { calls += "finishRock" }
    override fun cancelRockMeasurement() { calls += "cancelRock" }
    override suspend fun readSpectrum(accumulated: Boolean): Result<Spectrum> { calls += "readSpectrum"; return Result.failure(IllegalStateException("no")) }
    override suspend fun resetSpectrum(): Result<Unit> = answer("resetSpectrum")
    override suspend fun saveSpectrumSnapshot(name: String, isBackground: Boolean, accumulated: Boolean): Result<Long> = Result.failure(IllegalStateException("no"))
    override fun locatorBeep() { calls += "locator" }
    override suspend fun syncDeviceTime(): Result<Unit> = answer("syncTime")
    override suspend fun resetDeviceDose(): Result<Unit> = answer("resetDose")
    override suspend fun setDeviceDisplay(brightness: Int?, autoOffS: Int?): Result<Unit> = answer("display:$brightness:$autoOffS")
    override suspend fun setDeviceSound(on: Boolean): Result<Unit> = answer("sound:$on")
    override suspend fun setDeviceVibration(on: Boolean): Result<Unit> = answer("vibration:$on")
    override suspend fun writeDeviceAlarms(): Result<DeviceAlarmState> { calls += "writeDeviceAlarms"; gate?.await(); return registers }
    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> executeDetector(command: app.fieldtick.detector.DetectorCommand<R>): Result<R> {
        calls += "execute ${command.name}"
        executed += command
        val a = detectorAnswers[command.javaClass] ?: return Result.failure(IllegalStateException("${command.name}: no answer"))
        return if (a is Throwable) Result.failure(a) else Result.success(a as R)
    }
    override suspend fun pingWatch(): Long? { calls += "ping"; return pingRtt }
    var powerOffResult: Result<app.fieldtick.detector.PowerOffResult> = Result.success(app.fieldtick.detector.PowerOffResult(acknowledged = true))
    override suspend fun powerOffDetector(): Result<app.fieldtick.detector.PowerOffResult> { calls += "powerOff"; gate?.await(); return powerOffResult }
    override suspend fun refreshDeviceAlarms(): Result<DeviceAlarmState> { calls += "refreshDeviceAlarms"; return registers }
}

class FakeMemory(var target: Target? = null) : DetectorMemory {
    var forgotten = 0
    var simulatorCleared = 0

    /** When set, [savedTarget] waits for it — reproduces the slow storage read of a real phone. */
    var loadGate: CompletableDeferred<Unit>? = null
    val display = mutableMapOf<String, DisplayMemory>()
    override suspend fun savedTarget(): Target? { loadGate?.await(); return target }
    override suspend fun forget() { forgotten++; target = null }
    override suspend fun clearSimulator() { simulatorCleared++; if (target == Target.Simulator) target = null }
    override suspend fun display(serial: String): DisplayMemory = display[serial] ?: DisplayMemory()
    override suspend fun saveDisplay(serial: String, memory: DisplayMemory) { display[serial] = memory }
}

class FakeCompanion(override val supported: Boolean = true, var associated: Boolean = false) : CompanionPort {
    val disassociated = mutableListOf<String>()
    override suspend fun isAssociated(address: String): Boolean = associated
    override suspend fun disassociate(address: String) { disassociated += address; associated = false }
}

/** Resolves a string id to "#id" plus its arguments, so tests can compare without Android resources. */
val FakeText = TextResolver { id, args -> "#$id" + if (args.isEmpty()) "" else args.joinToString(prefix = "(", postfix = ")") }

fun fakeText(id: Int, vararg args: Any): String = FakeText.get(id, *args)
