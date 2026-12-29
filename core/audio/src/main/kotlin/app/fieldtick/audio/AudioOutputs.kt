package app.fieldtick.audio

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import app.fieldtick.audio.media.HeadsetButtonController
import app.fieldtick.audio.media.HeadsetButtonState
import app.fieldtick.audio.media.HeadsetGesture
import app.fieldtick.audio.speech.AnnouncementScheduler
import app.fieldtick.audio.speech.PhraseBuilder
import app.fieldtick.audio.speech.SpeechLanguage
import app.fieldtick.audio.synth.Earcon
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.SoundProfiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The single entry point the app's foreground service uses for everything audible:
 * ticks/tones ([AudioEngine]), speech ([Announcer]), earbud buttons
 * ([HeadsetButtonController]) and the decision of when to speak ([AnnouncementScheduler]).
 *
 * ## Typical wiring (in the foreground service)
 * ```
 * val audio = AudioOutputs(this, settings.audio, settings.display.doseRateUnit,
 *     onHeadsetGesture = { g -> if (g == HeadsetGesture.DOUBLE) markFind() })
 * audio.start()                                   // survey session begins
 * settingsFlow.collect { audio.applyConfig(it.audio, it.display.doseRateUnit) }
 * signalFlow.collect { audio.onReading(it.toAudioReading()) }   // ~2 Hz
 * alarmFlow.collect { audio.onAlert(it.toAudioAlert()) }        // on transitions only
 * watchAnnounceRequests.collect { audio.announceNow() }
 * audio.stop()                                    // session ends
 * audio.release()                                 // service onDestroy
 * ```
 *
 * ## Behaviour
 * - Readings drive the synth immediately and periodic speech via the scheduler.
 * - Alerts play an earcon, then speak after it (TTS lead-in silence = earcon length). Alerts
 *   at level ≥ NOTICE and link losses flush other speech and hold periodic speech off until
 *   they're done ([isSafety]). With [AudioConfig.alarmsOnPhoneSpeaker], safety alarms
 *   ([isSpeakerWorthy]) also sound on the phone speaker at alarm volume.
 * - Alert speech is spoken even when periodic announcements are disabled: it's a safety channel.
 * - Speech self-ducks the ticks; music is ducked via transient audio focus.
 * - Earbud single tap → [announceNow]; every gesture is also forwarded to `onHeadsetGesture`
 *   (e.g. double tap = mark find). All of this needs [AudioConfig.headsetButtonAnnounces];
 *   when it is off the media session is inactive and earbud buttons stay with music apps.
 * - Phrases are built in the language the TTS engine actually speaks
 *   ([AnnouncerState.resolvedLanguage]).
 * - Periodic readings pause during a phone or VoIP call (the platform already mutes media-usage ticks for
 *   apps without focus during calls; navigation-usage speech would otherwise talk over the call). Alerts
 *   still speak.
 * - **Watch speaker:** when the watch reports it plays ticks and/or speaks readings ([setWatchCoverage]) and
 *   this phone's output is its own speaker (no earbuds), the phone leaves those to the watch so the user
 *   doesn't hear everything twice ([PhoneWatchAudioRules]). Alerts always sound on both.
 *
 * ## Threading
 * All methods are thread-safe (serialised by an internal lock). Callbacks
 * (`onHeadsetGesture`) run on the main thread.
 *
 * @param clock monotonic clock, same base as [AudioReading.elapsedMs].
 */
class AudioOutputs(
    context: Context,
    config: AudioConfig = AudioConfig(),
    unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
    ttsEnginePackage: String? = null,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val onHeadsetGesture: (HeadsetGesture) -> Unit = {},
) {
    private val lock = Any()

    /** Tick/tone output. */
    val engine = AudioEngine(context)

    /** Speech output. */
    val announcer = Announcer(context, ttsEnginePackage)

    /** Earbud buttons. */
    val headset = HeadsetButtonController(
        context,
        ownMediaPlayers = { if (engine.state.value.running) 1 else 0 },
        onGesture = ::onGesture,
    )

    private val scheduler = AnnouncementScheduler(config)
    @Volatile private var config = SoundProfiles.effective(config)
    /** Which alarms the active quick sound profile lets sound (see [SoundProfile.alarms]). */
    @Volatile private var alarmSounds = SoundProfiles.resolve(config).alarms
    private var profileId = config.soundProfile
    private val _allMuted = MutableStateFlow(false)
    /** The user's mute: silences everything (ticks, voice and alarm sounds). Unsaved. */
    val allMutedState: StateFlow<Boolean> get() = _allMuted
    val isAllMuted: Boolean get() = _allMuted.value
    private var pendingAlarmSpeech = 0
    @Volatile private var unit = unit
    private var lastReading: AudioReading? = null
    private var sessionActive = false
    private var released = false
    @Volatile private var watchCoverage = WatchCoverage.NONE
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)

    val engineState: StateFlow<AudioEngineState> get() = engine.state
    val announcerState: StateFlow<AnnouncerState> get() = announcer.state
    val headsetState: StateFlow<HeadsetButtonState> get() = headset.state

    init {
        announcer.onSpeakingChanged = { speaking -> engine.setDucked(speaking) }
        applyConfig(config, unit)
    }

    // ---- lifecycle -------------------------------------------------------------------------

    /** Starts a survey session: ticks, earbud buttons, periodic speech. Idempotent. */
    fun start(): Unit = synchronized(lock) {
        check(!released) { "released" }
        if (sessionActive) return
        sessionActive = true
        lastReading = null
        pendingAlarmSpeech = 0
        engine.start()
        // With tap-to-announce off the session stays inactive, so taps go to music apps.
        if (config.headsetButtonAnnounces) headset.activate()
        scheduler.start(clock())
    }

    /** Ends the session: silence, speech stopped, buttons released to other apps. Idempotent. */
    fun stop(): Unit = synchronized(lock) {
        if (!sessionActive) return
        sessionActive = false
        headset.deactivate()
        announcer.stop()
        engine.stop()
    }

    /** Frees all resources (TTS, media session, audio threads). Can't be used afterwards. */
    fun release(): Unit = synchronized(lock) {
        if (released) return
        stop()
        engine.release()
        headset.release()
        announcer.shutdown()
        released = true
    }

    /** Applies settings. Cheap; call on every settings change. */
    fun applyConfig(settings: AudioConfig, unit: DoseRateUnit): Unit = synchronized(lock) {
        // The active quick sound profile masks the settings: ticks/voice may be switched off, never forced on.
        val config = SoundProfiles.effective(settings)
        alarmSounds = SoundProfiles.resolve(settings).alarms
        // Picking another profile ends a temporary mute (the picker is the explicit choice).
        if (settings.soundProfile != profileId) {
            profileId = settings.soundProfile
            if (_allMuted.value) setAllMuted(false) else if (engine.isMuted) setMuted(false)
        }
        this.config = config
        this.unit = unit
        scheduler.config = config
        engine.setMode(config.soundMode)
        engine.setVolume(config.volume)
        announcer.setSpeechRate(config.speechRate)
        announcer.setLanguageTag(config.ttsLanguageTag)
        if (sessionActive) {
            if (config.headsetButtonAnnounces) headset.activate() else headset.deactivate()
        }
    }

    // ---- inputs ----------------------------------------------------------------------------

    /** A new live reading (~2 Hz). */
    fun onReading(r: AudioReading): Unit = synchronized(lock) {
        lastReading = r
        // Outside a session the engine isn't rendering; queued input would play in a burst later.
        if (!sessionActive) return
        val route = engine.state.value.route
        engine.setTicksDeferred(PhoneWatchAudioRules.phoneDefersTicks(route, watchCoverage))
        engine.update(r.cps, r.countsInInterval, r.intensity, r.intervalMs)
        val spoken = r.toSpoken()
        // With the headset gone (ticks suspended), don't chatter from the pocket speaker.
        if (engine.state.value.ticksSuspended) return
        if (PhoneWatchAudioRules.phoneDefersReadings(route, watchCoverage)) return
        if (_allMuted.value) return
        if (scheduler.onReading(r.elapsedMs, spoken)) {
            if (isCallMode(audioManager?.mode ?: AudioManager.MODE_NORMAL)) return
            val items = config.announceItems
            val u = unit
            if (announcer.speak(SpeechPriority.PERIODIC) { lang -> PhraseBuilder(lang, u).reading(spoken, items) }) {
                scheduler.markAnnounced(r.elapsedMs, spoken)
            }
        }
    }

    /** An alarm transition (raise, escalate, clear). Call once per transition, not per reading. */
    fun onAlert(a: AudioAlert, force: Boolean = false): Unit = synchronized(lock) {
        // [force]: a preview the user asked for (Settings) sounds even while muted or with alarm sounds off.
        if (!force && (_allMuted.value || !alarmAllowed(a))) return
        val earcon = earconFor(a)
        val safety = isSafety(a)
        var leadIn = 0L
        if (earcon != null && sessionActive) {
            engine.playEarcon(earcon, alsoOnSpeaker = config.alarmsOnPhoneSpeaker && isSpeakerWorthy(a))
            leadIn = engine.earconDurationMs(earcon) + EARCON_GAP_MS
        }
        val u = unit
        val text = { lang: SpeechLanguage -> PhraseBuilder(lang, u).alert(a) }
        val now = clock()
        if (safety) {
            // Counted, because a newer alert flushes an older one (whose onDone(false) then
            // arrives while the newer is still pending).
            pendingAlarmSpeech++
            scheduler.alarmSpeechStarted(now)
            announcer.speak(SpeechPriority.ALERT, leadIn, onDone = {
                synchronized(lock) {
                    pendingAlarmSpeech = maxOf(0, pendingAlarmSpeech - 1)
                    if (pendingAlarmSpeech == 0) scheduler.alarmSpeechFinished(clock())
                }
            }, severity = severityOf(a), text = text)
        } else {
            scheduler.markOtherSpeech(now)
            announcer.speak(SpeechPriority.REQUESTED, leadIn, text = text)
        }
    }

    /**
     * Speaks the current reading now (earbud tap, watch, phone button). Debounced.
     * @return false if debounced or speech unavailable.
     */
    fun announceNow(): Boolean = synchronized(lock) {
        if (_allMuted.value) return false
        val now = clock()
        if (!scheduler.requestNow(now)) return false
        val active = sessionActive
        val fresh = lastReading?.takeIf { active && now - it.elapsedMs <= STALE_READING_MS }
        val items = config.announceItems
        val u = unit
        val ok = announcer.speak(SpeechPriority.REQUESTED) { lang ->
            val p = PhraseBuilder(lang, u)
            when {
                !active -> p.noDetector()
                fresh == null -> p.reading(SpokenReading(), items) // "waiting for data"
                else -> p.reading(fresh.toSpoken(), items)
            }
        }
        // Only a reading the user actually heard becomes the reference for periodic changes.
        if (ok && fresh != null) scheduler.markAnnounced(now, fresh.toSpoken())
        ok
    }

    /** A find was marked: earcon plus a short confirmation. */
    fun onFindMarked(number: Int? = null): Unit = synchronized(lock) {
        if (_allMuted.value) return
        if (sessionActive) engine.playEarcon(Earcon.FIND_MARKED)
        scheduler.markOtherSpeech(clock())
        val u = unit
        announcer.speak(SpeechPriority.REQUESTED, engine.earconDurationMs(Earcon.FIND_MARKED) + EARCON_GAP_MS) { lang ->
            PhraseBuilder(lang, u).findMarked(number)
        }
    }

    /** Rock measurement progress, e.g. every 10 s while measuring. */
    fun onRockProgress(elapsedS: Int, relErrPct: Double?): Unit = synchronized(lock) {
        if (_allMuted.value) return
        scheduler.markOtherSpeech(clock())
        val u = unit
        announcer.speak(SpeechPriority.REQUESTED) { lang -> PhraseBuilder(lang, u).rockProgress(elapsedS, relErrPct) }
    }

    /** Rock measurement settled: earcon plus the result. */
    fun onRockSettled(doseRateMicroSvH: Double, backgroundRatio: Double?, relErrPct: Double?): Unit = synchronized(lock) {
        if (_allMuted.value) return
        if (sessionActive) engine.playEarcon(Earcon.ROCK_SETTLED)
        scheduler.markOtherSpeech(clock())
        val u = unit
        announcer.speak(SpeechPriority.REQUESTED, engine.earconDurationMs(Earcon.ROCK_SETTLED) + EARCON_GAP_MS) { lang ->
            PhraseBuilder(lang, u).rockSettled(doseRateMicroSvH, backgroundRatio, relErrPct)
        }
    }

    /** A step prompt of the standard rock measurement (wizard / hands-free). */
    fun onRockPrompt(prompt: app.fieldtick.audio.speech.RockPrompt): Unit = synchronized(lock) {
        if (_allMuted.value) return
        scheduler.markOtherSpeech(clock())
        announcer.speak(SpeechPriority.REQUESTED) { lang -> app.fieldtick.audio.speech.RockPrompts.text(prompt, lang) }
    }

    /** Sweep-helper / navigate-to guidance: short sentences, spoken at "requested" priority (never over an alarm). */
    fun speakGuidance(speech: app.fieldtick.audio.speech.GuidanceSpeech): Unit = synchronized(lock) {
        if (_allMuted.value) return
        scheduler.markOtherSpeech(clock())
        announcer.speak(SpeechPriority.REQUESTED) { lang -> app.fieldtick.audio.speech.GuidancePhrases.text(speech, lang) }
    }

    /** Mutes/unmutes ticks and tones (alarms always sound), with a confirming earcon. */
    fun setMuted(muted: Boolean): Unit = synchronized(lock) {
        if (muted == engine.isMuted) return
        if (muted) engine.mute() else engine.unmute()
        if (sessionActive) engine.playEarcon(if (muted) Earcon.MUTED else Earcon.UNMUTED)
    }

    val isMuted: Boolean get() = engine.isMuted

    /**
     * The user's mute: ticks, voice (routine and alarm speech) and alarm sounds all go quiet, until unmuted. Visual alarm
     * indications are unaffected. Unlike [setMuted] (ticks only, also used by the tick feedback guard) this is the one
     * every mute button calls.
     */
    fun setAllMuted(muted: Boolean): Unit = synchronized(lock) {
        if (muted == _allMuted.value) return
        _allMuted.value = muted
        if (muted) announcer.stop()
        setMuted(muted)
    }

    /**
     * Pauses ticks and routine speech while a voice note is recorded or played, without an earcon and without
     * touching the user's mute. Alarms are never held back.
     */
    fun setVoiceNoteHold(hold: Boolean): Unit = synchronized(lock) {
        engine.setVoiceNoteHold(hold)
        announcer.setVoiceNoteHold(hold)
    }

    /**
     * What the watch currently plays on its own speaker (or watch-paired earbuds), as it reported. Pass
     * [WatchCoverage.NONE] when the watch hasn't been reachable recently.
     */
    fun setWatchCoverage(coverage: WatchCoverage) {
        watchCoverage = coverage
    }

    // ---- internals -------------------------------------------------------------------------

    private fun onGesture(g: HeadsetGesture) {
        if (g == HeadsetGesture.SINGLE && config.headsetButtonAnnounces) announceNow()
        onHeadsetGesture(g)
    }

    private fun alarmAllowed(a: AudioAlert): Boolean = alarmAllowed(alarmSounds, a)

    companion object {
        /** The quick sound profile's alarm rule; a lost or restored link counts as critical. */
        internal fun alarmAllowed(sounds: AlarmSounds, a: AudioAlert): Boolean = when (sounds) {
            AlarmSounds.ALL -> true
            AlarmSounds.OFF -> false
            AlarmSounds.CRITICAL -> SoundProfiles.allows(sounds, a.level) || a.kind in CRITICAL_KINDS
        }

        private val CRITICAL_KINDS = setOf(AlertKind.NO_DATA, AlertKind.CONNECTION_LOST, AlertKind.CONNECTION_RESTORED)
        private const val EARCON_GAP_MS = 120L
        private const val STALE_READING_MS = 5_000L

        /**
         * True for alerts that interrupt other speech and hold periodic speech off: everything
         * at level ≥ NOTICE plus link problems; not the "all clear" kinds.
         */
        fun isSafety(a: AudioAlert): Boolean = when (a.kind) {
            AlertKind.BACK_TO_NORMAL, AlertKind.CONNECTION_RESTORED, AlertKind.WATCH_RESTORED -> false
            AlertKind.NO_DATA, AlertKind.CONNECTION_LOST -> true
            else -> a.level >= AlarmLevel.NOTICE
        }

        /**
         * True for alerts that also go to the phone speaker when [AudioConfig.alarmsOnPhoneSpeaker]
         * is on: radiation-safety and link-loss alarms, and anything at DANGER. Not finds
         * (hotspot, × background), which matter only to the person listening.
         */
        fun isSpeakerWorthy(a: AudioAlert): Boolean = a.level == AlarmLevel.DANGER || when (a.kind) {
            AlertKind.DOSE_RATE, AlertKind.RATE_OF_RISE, AlertKind.SESSION_DOSE,
            AlertKind.CONNECTION_LOST, AlertKind.DEVICE_ALARM, AlertKind.DETECTOR_TEMPERATURE,
            -> a.level >= AlarmLevel.NOTICE
            else -> false
        }

        /**
         * Rank for alert speech ([SpeechQueuePolicy]): a more severe alert interrupts a less severe one, never the
         * other way round. A radiological DANGER outranks a lost link.
         */
        fun severityOf(a: AudioAlert): Int = when (a.level) {
            AlarmLevel.NONE -> 0
            AlarmLevel.NOTICE -> 1
            AlarmLevel.WARNING -> 2
            AlarmLevel.CONNECTION_LOST -> 3
            AlarmLevel.DANGER -> 4
        }

        /** True while a phone or VoIP call owns the audio (periodic readings wait). */
        fun isCallMode(mode: Int): Boolean =
            mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ||
                mode == AudioManager.MODE_CALL_SCREENING

        /** The earcon for an alert, or null for none. */
        fun earconFor(a: AudioAlert): Earcon? = when (a.kind) {
            AlertKind.HOTSPOT -> Earcon.HOTSPOT
            AlertKind.NO_DATA, AlertKind.CONNECTION_LOST -> Earcon.CONNECTION_LOST
            AlertKind.CONNECTION_RESTORED -> Earcon.CONNECTION_RESTORED
            AlertKind.BACK_TO_NORMAL -> Earcon.BACK_TO_NORMAL
            else -> when (a.level) {
                AlarmLevel.NONE -> null
                AlarmLevel.NOTICE -> Earcon.NOTICE
                AlarmLevel.WARNING -> Earcon.WARNING
                AlarmLevel.DANGER -> Earcon.DANGER
                AlarmLevel.CONNECTION_LOST -> Earcon.CONNECTION_LOST
            }
        }
    }
}
