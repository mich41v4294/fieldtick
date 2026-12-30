package app.fieldtick.audiopulse.android

import app.fieldtick.audiopulse.AudioPulseConfig
import app.fieldtick.audiopulse.AudioPulseProcessor
import app.fieldtick.audiopulse.DeadTime
import app.fieldtick.audiopulse.DeadTimeModel
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.IntervalResult
import app.fieldtick.audiopulse.PcmBlock
import app.fieldtick.audiopulse.PcmSourceEvent
import app.fieldtick.audiopulse.PhaSpectrum
import app.fieldtick.audiopulse.ScopeSnapshot
import app.fieldtick.detector.AdvertisementMatcher
import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorSensorKind
import app.fieldtick.detector.DetectorSpectrum
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.DiagnosticEntry
import app.fieldtick.detector.DiagnosticKeys
import app.fieldtick.detector.DiagnosticSection
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.FirmwareComponent
import app.fieldtick.detector.FirmwareInfo
import app.fieldtick.detector.FirmwareUpdatePath
import app.fieldtick.detector.HandOffPolicy
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.SpectrumInfo
import app.fieldtick.detector.TransportEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.Locale

/**
 * "Audio input": counts pulses (and, with a scintillator front end, measures their heights) from the
 * phone's audio input. See docs/drivers/AUDIO_INPUT.md.
 *
 * Not found by BLE scans ([AdvertisementMatcher.NONE]); the app offers it as its own entry and
 * creates it with an [AudioInputTransport] that carries the [app.fieldtick.audiopulse.PcmSource] and
 * the user's [AudioInputSettings].
 */
class AudioInputDriver : DetectorDriver {
    override val id = ID
    override val sensorKind = DetectorSensorKind.UNKNOWN
    override val displayName = "Audio input"
    override val vendor = VENDOR
    override val links: List<LinkProfile> = listOf(LinkProfile.AudioInput("Audio input"))
    override val matcher = AdvertisementMatcher.NONE

    /** Nothing else can hold the input against us, and there is nothing to hand off. */
    override val handOffPolicy = HandOffPolicy(exclusiveLink = false, pauseAutoReconnect = false, resumeOnReturn = false)

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection {
        require(transport is AudioInputTransport) { "the audio input driver needs an AudioInputTransport" }
        return AudioInputConnection(transport, env, ::storageKey)
    }

    companion object {
        const val ID = "audio-input"
        const val VENDOR = "Generic"
        /** Version of the counting DSP; part of the identity so data can be traced to the algorithm. */
        const val DSP_VERSION = "1.0"

        fun modelName(mode: InputMode): String = when (mode) {
            InputMode.WIRED_PULSES -> "Audio input (wired pulses)"
            InputMode.ACOUSTIC -> "Audio input (microphone, clicks)"
            InputMode.PULSE_HEIGHT_SPECTRUM -> "Audio input (pulse-height spectrum)"
        }

        /** Serial = input kind + mode + tube/label: stable, non-personal, distinct per counter. */
        fun serialOf(inputKey: String, settings: AudioInputSettings): String {
            val who = settings.label.ifBlank { if (settings.spectrumMode) "scintillator" else settings.tube?.id ?: "custom" }
            return listOf(inputKey, settings.processing.mode.name.lowercase(Locale.ROOT), who)
                .joinToString(":") { it.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9._-]+"), "-").trim('-') }
        }
    }
}

/**
 * The live connection: runs an [AudioPulseProcessor] on the source's capture thread and turns each
 * interval into events. Push-style, like a BLE device that streams: the [AudioInputTransport]'s source
 * starts at [handshake] and stops at [close].
 *
 * Event mapping per interval:
 * - normal: [DetectorEvent.Pulses] (pulse times) and a [DetectorEvent.Reading] with the dead-time
 *   corrected cps, its Poisson error and the exact counts. No dose rate: the app derives it from
 *   [DetectorProfile.cpsPerMicroSvH] and labels it estimated.
 * - **silent input** (privacy toggle, another app, unplugged adapter delivering zeros) or almost no live
 *   time: **no reading**, only a [DetectorEvent.LinkDiagnostic], so the app's no-data watchdog fires
 *   instead of showing 0 cps as "all clear".
 * - saturated: a reading with the lower bound and 100 % error, plus a diagnostic.
 */
class AudioInputConnection(
    private val transport: AudioInputTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(AudioInputDriver.ID, env) {
    private val settings = transport.settings
    /** In spectrum mode the scintillator sensitivity replaces any tube factor (no tube dead time either). */
    private val config: AudioPulseConfig = settings.effectiveCalibration?.let { settings.processing.copy(calibration = it) } ?: settings.processing
    private val source = transport.source
    private val data = Channel<DetectorEvent>(256, BufferOverflow.DROP_OLDEST)
    private val stamper = ReadingStamper(config.intervalMs)
    @Volatile private var processor: AudioPulseProcessor? = null
    @Volatile private var started = false
    @Volatile private var last: IntervalResult? = null
    @Volatile private var silencedByPlatform = false
    @Volatile private var lostFrames = 0L
    @Volatile private var blocks = 0L
    private var nextFrame = 0L
    private var feedbackReported = false
    private var silentReported = false

    init {
        transport.setLinkListener {
            when (it) {
                is TransportEvent.Disconnected -> abort("audio input lost: ${it.reason}")
                is TransportEvent.Detached -> abort("audio input detached: ${it.reason}")
                is TransportEvent.PermissionLost -> abort("audio permission lost: ${it.reason}")
                is TransportEvent.BlockedWhileLocked,
                is TransportEvent.MtuChanged,
                -> Unit
            }
        }
    }

    override suspend fun doHandshake(): HandshakeResult {
        if (settings.effectiveCalibration == null) {
            throw app.fieldtick.detector.DetectorRejectedException("set the scintillator's sensitivity (cps per µSv/h) in the audio input setup first")
        }
        val rate = source.sampleRate
        val p = AudioPulseProcessor(rate, config, ::onInterval)
        processor = p
        val serial = AudioInputDriver.serialOf(source.inputKey, settings)
        val identity = DetectorIdentity(
            driverId = AudioInputDriver.ID,
            vendor = AudioInputDriver.VENDOR,
            model = AudioInputDriver.modelName(config.mode),
            serial = serial,
            firmware = listOf(FirmwareComponent("dsp", AudioInputDriver.DSP_VERSION)),
            hardwareRevision = source.inputName,
            simulated = source.simulated,
            storageKey = storageKey(serial),
            extra = mapOf("input" to source.inputName, "sample_rate" to "$rate"),
        )
        val pha = config.mode == InputMode.PULSE_HEIGHT_SPECTRUM
        val caps = buildSet {
            addAll(listOf(Capability.LIVE_COUNT_RATE, Capability.INTERVAL_COUNTS, Capability.PULSE_EVENTS, Capability.DEVICE_UNCERTAINTY, Capability.DIAGNOSTICS, Capability.FIRMWARE_INFO))
            if (pha) { add(Capability.SPECTRUM); add(Capability.SPECTRUM_RESET) }
        }
        val calibration = config.calibration
        val profile = DetectorProfile(
            cpsPerMicroSvH = calibration.cpsPerMicroSvH,
            sensor = if (pha) settings.label.ifBlank { "scintillator (sound-card MCA)" } else settings.tube?.name,
            channels = if (pha) config.pha.channels else null,
            source = "audio input; ${calibration.source}",
        )
        val result = HandshakeResult(
            identity,
            Capabilities(caps, nominalReadingIntervalMs = config.intervalMs, spectrum = if (pha) SpectrumInfo(config.pha.channels, calibrationDegree = ((config.pha.calibration?.coefficients?.size ?: 2) - 1).coerceAtLeast(1)) else null),
            profile,
        )
        transport.injectSink = ::onBlock
        started = true
        source.start(::onBlock, ::onSourceEvent)
        return result
    }

    // ---- capture thread ----------------------------------------------------------------------

    private fun onBlock(block: PcmBlock) {
        val p = processor ?: return
        if (closed || abortReason != null) return
        blocks++
        if (block.lostFrames > 0) lostFrames += block.lostFrames
        p.process(block)
        nextFrame += block.lostFrames + block.size
    }

    private fun onSourceEvent(e: PcmSourceEvent) {
        when (e) {
            is PcmSourceEvent.Lost -> transport.drop(e.reason, TransportEvent.Detached(e.reason))
            is PcmSourceEvent.Silenced -> {
                silencedByPlatform = e.silenced
                diag(LinkDiagnosticKind.INFO, if (e.silenced) "the system is silencing the microphone (privacy toggle or another app)" else "microphone available again")
            }
            is PcmSourceEvent.RouteChanged -> diag(LinkDiagnosticKind.INFO, "input route changed to ${e.inputName}")
        }
    }

    private fun diag(kind: LinkDiagnosticKind, message: String) {
        data.trySend(DetectorEvent.LinkDiagnostic(env.clock.elapsedMs(), env.clock.wallMs(), kind, message))
    }

    private fun onInterval(r: IntervalResult) {
        last = r
        if (config.mode == InputMode.ACOUSTIC) watchShapeRejects(r)
        if (r.feedbackSuspected != feedbackReported) {
            feedbackReported = r.feedbackSuspected
            diag(LinkDiagnosticKind.INFO, if (r.feedbackSuspected) "own tick sounds detected in the input (route latency %.0f ms); echoes are being rejected".format(Locale.ROOT, r.feedbackLagMs) else "own tick echoes gone")
        }
        if (r.silent || silencedByPlatform) {
            if (!silentReported) diag(LinkDiagnosticKind.POLL_FAILED, "audio input is silent: no readings until a signal returns")
            silentReported = true
            return
        }
        silentReported = false
        val corrected = r.correctedCps
        if (corrected == null && !r.saturated) {
            diag(LinkDiagnosticKind.INCOMPLETE_BUFFER, "too little live time in this interval (input gap or noise)")
            return
        }
        val stamp = stamper.stamp(1, env.clock.elapsedMs(), env.clock.wallMs()).single()
        val cps: Double
        val errPct: Double
        if (corrected == null || r.saturated) {
            // Lower bound: at least what the dead-time limit lets us see.
            cps = if (config.deadTimeModel == DeadTimeModel.LIVE_TIME) r.measuredCps
            else r.measuredCps / (1 - DeadTime.MAX_DEAD_FRACTION)
            errPct = 100.0
            diag(LinkDiagnosticKind.INFO, if (r.level.clippedFraction > 0) "input saturated (clipping): rate is a lower bound" else "count rate at the dead-time limit: rate is a lower bound")
        } else {
            cps = corrected
            errPct = r.relativeError * 100
        }
        if (r.pulseOffsetsNs.isNotEmpty()) data.trySend(DetectorEvent.Pulses(stamp.elapsedMs, stamp.wallMs, r.intervalMs, r.pulseOffsetsNs))
        data.trySend(
            DetectorEvent.Reading(
                elapsedMs = stamp.elapsedMs, wallMs = stamp.wallMs,
                cps = cps.coerceIn(0.0, 1e7), cpsErrPct = errPct,
                counts = r.counts, intervalMs = r.intervalMs,
            ),
        )
        if (config.mode == InputMode.ACOUSTIC && r.maskedFraction > 0.5) {
            diag(LinkDiagnosticKind.INFO, "noisy surroundings: %.0f %% of the time masked, counts less precise".format(Locale.ROOT, r.maskedFraction * 100))
        }
    }

    // Microphone mode: if the counter's clicks don't ring like a speaker (broadband transients), the
    // tonality check rejects them all and the input would read a steady, wrong 0 cps. Say so.
    private val recentCounts = ArrayDeque<Long>()
    private val recentNotClick = ArrayDeque<Int>()
    private var shapeWarned = false

    private fun watchShapeRejects(r: IntervalResult) {
        recentCounts.addLast(r.counts)
        recentNotClick.addLast(r.rejects[app.fieldtick.audiopulse.RejectReason.NOT_A_CLICK] ?: 0)
        while (recentCounts.size > 10) { recentCounts.removeFirst(); recentNotClick.removeFirst() }
        val rejected = recentNotClick.sum()
        val counted = recentCounts.sum()
        val suspicious = rejected >= 5 && rejected > 2 * counted
        if (suspicious && !shapeWarned) {
            diag(LinkDiagnosticKind.INFO, "many clicks rejected as not speaker-like ($rejected vs $counted counted): the counter's clicks may be broadband; lower 'tonality' or use a cable")
        }
        shapeWarned = suspicious
    }

    override fun onAbort(reason: String) {
        data.close(DetectorLinkLostException(reason))
        if (started) runCatching { source.stop() }
    }

    override suspend fun onClose() {
        data.close()
        if (started) runCatching { source.stop() }
        transport.injectSink = null
    }

    override fun events(): Flow<DetectorEvent> = flow {
        checkUsable()
        for (e in data) emit(e)
        abortReason?.let { throw DetectorLinkLostException(it) }
    }

    // ---- commands ------------------------------------------------------------------------------

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        is DetectorCommand.ReadSpectrum -> readSpectrum() as R
        DetectorCommand.ResetSpectrum -> processor?.resetSpectrum() as R
        DetectorCommand.ReadFirmwareInfo -> firmwareInfo() as R
        is DetectorCommand.ReadDiagnostics -> diagnosticsNow() as R
        DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(ident, env.clock.wallMs(), settingsValues()) as R
        else -> throw app.fieldtick.detector.UnsupportedCapabilityException(command.name, command.requires)
    }

    private fun readSpectrum(): DetectorSpectrum {
        val s: PhaSpectrum = processor?.spectrum() ?: throw app.fieldtick.detector.DetectorStateException("no spectrum in this mode")
        // Uncalibrated: [0, 1] = "energy is the channel number" (DetectorSpectrum has no flag for it).
        // The app must treat exactly this as uncalibrated: no keV axis, no isotope hints.
        // The AudioPulse calibration is fitted on peak centroids with channel i's counts at i (pulse height
        // floor(x) = i, so its centre is i + ½). DetectorSpectrum coefficients follow the N42 lower-edge convention
        // (channel i spans [i, i+1)), so they are shifted by half a channel: e(x) = c(x − ½).
        val cal = s.calibration?.coefficients?.let(::centreToLowerEdge) ?: UNCALIBRATED
        return DetectorSpectrum(s.counts.copyOf(), s.realTimeS.toLong(), cal, accumulated = false)
    }

    /** `e(x) = c(x − ½)` for up to three coefficients (see docs/design/SPECTRUM_ANALYSIS.md, "Channel convention"). */
    private fun centreToLowerEdge(c: List<Double>): List<Double> {
        val c0 = c.getOrElse(0) { 0.0 }
        val c1 = c.getOrElse(1) { 0.0 }
        val c2 = c.getOrElse(2) { 0.0 }
        return listOf(c0 - c1 / 2 + c2 / 4, c1 - c2, c2).take(c.size.coerceAtLeast(2))
    }

    private fun firmwareInfo() = FirmwareInfo(
        components = listOf(FirmwareComponent("dsp", AudioInputDriver.DSP_VERSION)),
        details = listOf(DiagnosticEntry(DiagnosticKeys.AUDIO_INPUT, "Input", source.inputName)),
        updatePath = FirmwareUpdatePath.NotUpdatable,
    )

    override suspend fun settingsValues(): Map<String, String> = buildMap {
        put("mode", config.mode.name)
        put("polarity", config.polarity.name)
        put("threshold", config.fixedThreshold?.let { "%.5f FS".format(Locale.ROOT, it) } ?: "%.1f σ".format(Locale.ROOT, config.thresholdSigma))
        put("dead_time_us", "%.0f".format(Locale.ROOT, processor?.deadTimeS?.times(1e6) ?: config.deadTimeUs))
        put("width_gates_us", "%.0f–%.0f".format(Locale.ROOT, config.minWidthUs, config.maxWidthUs))
        put("high_pass_hz", "%.0f".format(Locale.ROOT, config.highPassHz))
        put("cpm_per_usv_h", "%.1f".format(Locale.ROOT, config.calibration.cpmPerMicroSvH))
        put("calibration_source", config.calibration.source)
        if (!settings.spectrumMode) settings.tube?.let { put("tube", it.id) }
        if (config.mode == InputMode.PULSE_HEIGHT_SPECTRUM) {
            put("pha_channels", "${config.pha.channels}")
            put("pha_estimator", config.pha.estimator.name)
            put("pha_calibration", config.pha.calibration?.coefficients?.joinToString(",") ?: "none")
        }
    }

    private fun diagnosticsNow(): DetectorDiagnostics {
        val id = ident
        val r = last
        val p = processor
        fun e(key: String, label: String, value: String, unit: String? = null, sensitive: Boolean = false) = DiagnosticEntry(key, label, value, unit = unit, sensitive = sensitive)
        fun sourceKey(key: String): String = when (key) {
            "audio_source" -> DiagnosticKeys.AUDIO_SOURCE
            "requested_rate" -> DiagnosticKeys.AUDIO_REQUESTED_RATE
            "actual_rate" -> DiagnosticKeys.AUDIO_ACTUAL_RATE
            "device_rates" -> DiagnosticKeys.AUDIO_DEVICE_RATES
            "encoding" -> DiagnosticKeys.AUDIO_ENCODING
            else -> "audio.$key"
        }
        val sections = listOf(
            DiagnosticSection(DiagnosticSectionId.IDENTITY, listOf(
                e(DiagnosticKeys.DRIVER, "Driver", id.driverId),
                e(DiagnosticKeys.MODEL, "Model", id.model),
                e(DiagnosticKeys.AUDIO_PROFILE_KEY, "Profile key", id.serial, sensitive = true),
                e(DiagnosticKeys.SIMULATED, "Simulated", id.simulated.toString()),
            )),
            DiagnosticSection(DiagnosticSectionId.HARDWARE, listOfNotNull(
                e(DiagnosticKeys.AUDIO_INPUT, "Input", source.inputName),
                settings.tube?.takeUnless { settings.spectrumMode }?.let { e(DiagnosticKeys.AUDIO_TUBE, "Tube", it.name) },
                e(DiagnosticKeys.HW_SENSITIVITY, "Sensitivity", "%.2f".format(Locale.ROOT, config.calibration.cpsPerMicroSvH), "cps per µSv/h"),
            )),
            DiagnosticSection(DiagnosticSectionId.LIVE, listOfNotNull(
                e(DiagnosticKeys.AUDIO_SAMPLE_RATE, "Sample rate", "${source.sampleRate}", "Hz"),
                p?.let { e(DiagnosticKeys.AUDIO_THRESHOLD, "Threshold", "%.5f".format(Locale.ROOT, it.threshold), "FS") },
                p?.let { e(DiagnosticKeys.AUDIO_NOISE, "Noise σ", "%.6f".format(Locale.ROOT, it.noiseSigma), "FS") },
                p?.let { e(DiagnosticKeys.AUDIO_POLARITY, "Polarity", it.polarity.name) },
                p?.let { e(DiagnosticKeys.AUDIO_DEAD_TIME, "Dead time", "%.0f".format(Locale.ROOT, it.deadTimeS * 1e6), "µs") },
                r?.let { e(DiagnosticKeys.AUDIO_LEVEL_PEAK, "Peak level", "%.1f".format(Locale.ROOT, it.level.peakDbfs), "dBFS") },
                r?.let { e(DiagnosticKeys.AUDIO_LEVEL_RMS, "RMS level", "%.1f".format(Locale.ROOT, it.level.rmsDbfs), "dBFS") },
                r?.let { e(DiagnosticKeys.AUDIO_CLIPPED, "Clipped samples (last interval)", "${it.level.clippedSamples}") },
                r?.let { e(DiagnosticKeys.AUDIO_FEEDBACK, "Own ticks in input", if (it.feedbackSuspected) "yes (%.0f ms)".format(Locale.ROOT, it.feedbackLagMs) else "no") },
                r?.let { e(DiagnosticKeys.AUDIO_REJECTS, "Rejected (last interval)", it.rejects.entries.joinToString { (k, v) -> "$k $v" }.ifEmpty { "none" }) },
                p?.let { e(DiagnosticKeys.AUDIO_TOTAL, "Pulses counted", "${it.totalCount}") },
            )),
            DiagnosticSection(DiagnosticSectionId.LINK, listOf(
                e(DiagnosticKeys.AUDIO_BLOCKS, "Blocks", "$blocks"),
                e(DiagnosticKeys.AUDIO_LOST_FRAMES, "Lost frames", "$lostFrames"),
            ) + source.details.map { (k, v) -> e(sourceKey(k), k, v) }),
        )
        return DetectorDiagnostics(id, sections, firmwareInfo(), null, null, env.clock.wallMs())
    }

    // ---- extras for the setup screen and the app (outside the command API) ---------------------

    companion object {
        /** Calibration returned with a spectrum before the user's two-peak calibration: channel numbers. */
        val UNCALIBRATED: List<Double> = listOf(0.0, 1.0)
    }

    /** Waveform + threshold for the setup screen; null before the handshake. */
    fun scope(): ScopeSnapshot? = processor?.scope()

    /** The last interval's details (level, threshold, rejects, feedback). */
    val lastInterval: IntervalResult? get() = last

    /**
     * FieldTick played a tick at [monotonicNanos] (the audio engine's presentation time). Maps it onto
     * the capture timeline for the [app.fieldtick.audiopulse.FeedbackGuard]; thread-safe.
     */
    fun onOwnTick(monotonicNanos: Long) {
        val p = processor ?: return
        val f = source.frameAt(monotonicNanos) ?: return
        p.onOwnTick(f)
    }
}
