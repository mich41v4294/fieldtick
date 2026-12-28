package app.fieldtick.engine

import app.fieldtick.audio.AudioAlert
import app.fieldtick.audio.AudioReading
import app.fieldtick.audio.media.HeadsetGesture
import app.fieldtick.data.SessionStats
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.RockMeasurement
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.settings.DeviceBackground
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.GeoFix
import app.fieldtick.model.Sample
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.radiacode.RadiacodeDriver
import app.fieldtick.detector.radiacode.SimulatorDriver
import app.fieldtick.protocol.sim.SimulatedRadiacode
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WatchAction
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow

class FakeAudio : AudioPort {
    override val status = MutableStateFlow(AudioStatus())
    override var onHeadsetGesture: ((HeadsetGesture) -> Unit)? = null
    var started = 0
    var stopped = 0
    val readings = mutableListOf<AudioReading>()
    val alerts = mutableListOf<AudioAlert>()
    var announces = 0
    var finds = mutableListOf<Int?>()
    var rockSettled = 0
    var config: AudioConfig? = null
    private var mutedNow = false
    override val isMuted: Boolean get() = mutedNow

    override fun start() { started++; status.value = status.value.copy(running = true) }
    override fun stop() { stopped++; status.value = status.value.copy(running = false) }
    override fun applyConfig(config: AudioConfig, unit: DoseRateUnit) { this.config = config }
    /** Makes [onReading] throw (a broken audio path must not freeze the displayed reading). */
    var failReadings = false
    override fun onReading(r: AudioReading) {
        if (failReadings) throw IllegalStateException("audio broken")
        readings += r
    }
    override fun onAlert(a: AudioAlert) { alerts += a }
    override fun announceNow(): Boolean { announces++; return true }
    override fun setMuted(muted: Boolean) { mutedNow = muted; status.value = status.value.copy(muted = muted) }
    override fun onFindMarked(number: Int?) { finds += number }
    override fun onRockProgress(elapsedS: Int, relErrPct: Double?) = Unit
    override fun onRockSettled(doseRateMicroSvH: Double, backgroundRatio: Double?, relErrPct: Double?) { rockSettled++ }
    var coverage: app.fieldtick.audio.WatchCoverage? = null
    override fun setWatchCoverage(coverage: app.fieldtick.audio.WatchCoverage) { this.coverage = coverage }
    val rockPrompts = mutableListOf<app.fieldtick.audio.speech.RockPrompt>()
    override fun onRockPrompt(prompt: app.fieldtick.audio.speech.RockPrompt) { rockPrompts += prompt }
    val guidance = mutableListOf<app.fieldtick.audio.speech.GuidanceSpeech>()
    override fun speakGuidance(speech: app.fieldtick.audio.speech.GuidanceSpeech) { guidance += speech }
}

/** [clock]: when given, [deliveredRecently] honours its window (elapsed time of the last successful send). */
class FakeWatch(private val clock: (() -> Long)? = null) : WatchPort {
    override val status = MutableStateFlow(WatchInfo())
    override var onAction: ((WatchAction) -> Unit)? = null
    var reachable = true
    val frames = mutableListOf<LiveFrame>()
    val alarms = mutableListOf<AlarmMessage>()
    /** Cross-type send order, used by the session-ending reliability tests. */
    val events = mutableListOf<String>()
    override var watchExpected = false
    /** Null uses the legacy delivery-based default; set false to model a plain node without the watch app. */
    var appPresent: Boolean? = null
    var guard: Boolean? = null
    var openResult = false
    var openCalls = 0
    private var lastOkAt: Long? = null
    /** Session-ended frames (link DISCONNECTED). */
    val finals get() = frames.filter { it.link == app.fieldtick.model.LinkState.DISCONNECTED }
    override fun deliveredRecently(withinMs: Long): Boolean {
        val c = clock ?: return reachable && frames.isNotEmpty()
        val at = lastOkAt ?: return false
        return c() - at <= withinMs
    }
    override suspend fun watchAppPresent(): Boolean = appPresent ?: deliveredRecently(5_000)
    private fun delivered(): Boolean {
        if (reachable) clock?.let { lastOkAt = it() }
        return reachable
    }
    override suspend fun sendLive(frame: LiveFrame): Boolean {
        frames += frame
        events += "live:${frame.link}"
        return delivered()
    }
    override suspend fun sendAlarm(alarm: AlarmMessage): Boolean {
        alarms += alarm
        events += "alarm:${alarm.level}"
        return delivered()
    }
    override fun guardArmed(): Boolean? = guard
    override suspend fun openWatchApp(): Boolean { openCalls++; return openResult }
    override suspend fun ping(): Long? = if (reachable) 42 else null
    val tests = mutableListOf<AlarmMessage>()
    override suspend fun sendTestAlarm(alarm: AlarmMessage): Boolean { tests += alarm; return reachable }
    val settings = mutableListOf<app.fieldtick.wearbridge.WatchSettingsMessage>()
    override suspend fun sendWatchSettings(settings: app.fieldtick.wearbridge.WatchSettingsMessage): Boolean { this.settings += settings; return reachable }
    val pinpoints = mutableListOf<app.fieldtick.wearbridge.PinpointMessage>()
    override suspend fun sendPinpoint(message: app.fieldtick.wearbridge.PinpointMessage): Boolean { pinpoints += message; return reachable }
    val audioReport = MutableStateFlow<app.fieldtick.wearbridge.WatchAudioStatus?>(null)
    override val watchAudio: StateFlow<app.fieldtick.wearbridge.WatchAudioStatus?> get() = audioReport
}

class FakeNotifier : AlarmNotifier {
    data class Shown(val level: AlarmLevel, val title: String, val text: String, val alert: Boolean, val localOnly: Boolean)
    val shown = mutableListOf<Shown>()
    var cancels = 0
    /** Currently visible notification (null after cancel). */
    var current: Shown? = null
    override fun show(level: AlarmLevel, title: String, text: String, alert: Boolean, localOnly: Boolean) {
        val s = Shown(level, title, text, alert, localOnly)
        shown += s
        current = s
    }
    override fun cancel() { cancels++; current = null }
}

class FakeRecorder(override val sessionId: Long) : RecorderPort {
    override val stats = MutableStateFlow(SessionStats())
    val samples = mutableListOf<Pair<Sample, GeoFix?>>()
    val events = mutableListOf<Pair<String, AlarmLevel>>()
    var background: Triple<Double?, Double?, Long?>? = null
    var finished = false
    override fun append(sample: Sample, fix: GeoFix?): Boolean {
        samples += sample to fix
        stats.value = stats.value.copy(sampleCount = samples.size)
        return !finished
    }
    override fun event(kind: String, level: AlarmLevel, payload: String, wallMs: Long): Boolean { events += kind to level; return true }
    override fun setBackground(cps: Double?, microSvH: Double?, capturedAt: Long?): Boolean { background = Triple(cps, microSvH, capturedAt); return true }
    override suspend fun finish() { finished = true }
}

class FakeStore(settings: AppSettings = AppSettings()) : SurveyStore {
    override val settings = MutableStateFlow(settings)
    val backgrounds = mutableMapOf<String, DeviceBackground>()
    val recorders = mutableListOf<FakeRecorder>()
    val finds = mutableListOf<Find>()
    val rocks = mutableListOf<RockMeasurement>()
    val spectra = mutableListOf<SpectrumSnapshot>()
    override suspend fun loadBackground(serial: String) = backgrounds[serial]
    override suspend fun saveBackground(serial: String, background: DeviceBackground) { backgrounds[serial] = background }
    override suspend fun clearBackground(serial: String) { backgrounds.remove(serial) }
    override suspend fun startRecording(
        serial: String, model: String, firmware: String, isPrivate: Boolean,
        backgroundCps: Double?, backgroundMicroSvH: Double?, backgroundCapturedAt: Long?, resumeWithinMs: Long,
        deviceDriver: String, deviceKey: String, firmwareBuild: String?,
    ): RecorderPort {
        resumeWindows += resumeWithinMs
        recordedKeys += deviceKey
        return FakeRecorder(recorders.size + 1L).also { recorders += it }
    }
    /** `resumeWithinMs` of every startRecording call. */
    val resumeWindows = mutableListOf<Long>()
    /** Storage keys recordings were started with. */
    val recordedKeys = mutableListOf<String>()
    override suspend fun createFind(find: Find): Long { finds += find.copy(id = finds.size + 1L); return finds.size.toLong() }
    override suspend fun getFind(id: Long): Find? = finds.firstOrNull { it.id == id }
    override suspend fun deleteFind(id: Long): Boolean {
        val before = finds.size
        finds.removeAll { it.id == id }
        rocks.removeAll { it.findId == id }
        spectra.removeAll { it.findId == id }
        return finds.size < before
    }
    override suspend fun saveRock(rock: RockMeasurement): Long { rocks += rock.copy(id = rocks.size + 1L); return rocks.size.toLong() }
    override suspend fun updateRock(rock: RockMeasurement) { rocks[rocks.indexOfFirst { it.id == rock.id }] = rock }
    override suspend fun saveSpectrum(spectrum: SpectrumSnapshot): Long { spectra += spectrum.copy(id = spectra.size + 1L); return spectra.size.toLong() }
    override suspend fun latestBackgroundSpectrum(deviceKey: String): SpectrumSnapshot? =
        spectra.lastOrNull { it.isBackground && it.deviceKey.ifBlank { it.deviceSerial } == deviceKey }
    val backgroundChanges = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override val backgroundSpectraChanges: Flow<Any?> get() = backgroundChanges
}

class FakeLocation : LocationPort {
    override val status = MutableStateFlow(GpsInfo(GpsStatus.WAITING_FOR_FIX))
    override val lastFix = MutableStateFlow<GeoFix?>(null)
    /** Fixes the test pushes ([emitFix]); none by default (the flow then just waits, like without a GNSS fix). */
    private val fixFlow = kotlinx.coroutines.flow.MutableSharedFlow<GeoFix>(extraBufferCapacity = 256)
    override fun fixes(): Flow<GeoFix> = fixFlow

    /** Delivers [fix] to collectors of [fixes] and makes it the [lastFix]. */
    fun emitFix(fix: GeoFix) {
        lastFix.value = fix
        fixFlow.tryEmit(fix)
    }
}

class FakeBattery : PhoneBatteryPort {
    override val battery: StateFlow<PhoneBattery?> = MutableStateFlow(PhoneBattery(80, false))
}

/**
 * A link that can be "unplugged": requests vanish (no reply), like a detector out of range. Wraps the simulator
 * driver's loopback, so the real driver ([app.fieldtick.detector.radiacode.RadiacodeConnection]) talks the byte
 * protocol to [SimulatedRadiacode]. Reused across reconnects (its state survives them).
 */
class PausableTransport(private val inner: DetectorTransport) : DetectorTransport {
    constructor(sim: SimulatedRadiacode) : this(SimulatorDriver().newTransport(sim))
    @Volatile var unplugged = false
    /** Delays every request this long (a slow link): a bulk read then starves polling. */
    @Volatile var replyDelayMs = 0L
    override val link get() = inner.link
    override val maxWrite: Int get() = inner.maxWrite
    override val mtu: Int get() = inner.mtu
    override fun setInboundHandler(handler: (InboundPacket) -> Unit) = inner.setInboundHandler(handler)
    override fun setLinkListener(listener: (TransportEvent) -> Unit) = inner.setLinkListener(listener)
    override suspend fun write(data: ByteArray, channel: app.fieldtick.detector.Channel) {
        if (replyDelayMs > 0) kotlinx.coroutines.delay(replyDelayMs)
        if (!unplugged) inner.write(data, channel)
    }
    override suspend fun readRssi(): Int? = inner.readRssi()
}

/** The drivers the engine tests connect through (RadiaCode + the built-in simulator; other drivers get their own registries). */
fun testDrivers(): DriverRegistry = DriverRegistry(listOf(RadiacodeDriver(), SimulatorDriver()))
