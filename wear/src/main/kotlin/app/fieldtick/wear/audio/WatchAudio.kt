package app.fieldtick.wear.audio

import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import app.fieldtick.audio.SpokenReading
import app.fieldtick.audio.speech.AnnouncementScheduler
import app.fieldtick.audio.speech.PhraseBuilder
import app.fieldtick.audio.speech.SpeechLanguage
import app.fieldtick.audio.synth.EarconLibrary
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.WatchSpeakerMode
import app.fieldtick.wear.GuardState
import app.fieldtick.wear.LiveStore
import app.fieldtick.wear.R
import app.fieldtick.wear.WatchPrefs
import app.fieldtick.wear.logic.AlarmEffect
import app.fieldtick.wear.logic.AlarmSound
import app.fieldtick.wear.logic.Freshness
import app.fieldtick.wear.logic.FreshnessRules
import app.fieldtick.wear.logic.SpeakerEnv
import app.fieldtick.wear.logic.WatchAlarmSound
import app.fieldtick.wear.logic.WatchPhrases
import app.fieldtick.wear.logic.WatchSpeakerRules
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WatchAudioStatus
import app.fieldtick.wearbridge.WatchSettingsMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The optional watch speaker (PLAN §7): alarm earcons and speech, spoken readings and Geiger ticks, played on the
 * watch itself — its speaker, or earbuds paired to the watch (Android routes media/alarm audio to a connected
 * Bluetooth headset by itself).
 *
 * Driven by the guard service ([onSecond], once a second while it runs), the alarm centre ([onAlarmEffects],
 * [onAlarmRepeat]) and the settings ([onPhoneSettings], [setMode]). What plays when is decided by the pure
 * [WatchSpeakerRules]; this object only executes it.
 *
 * - **Alarms:** earcon on a short-lived `USAGE_ALARM` track (alarm volume; audible from the background and in
 *   DND "alarms only"), then a short phrase in the language the watch's voice has ([WatchSpeech]).
 * - **Readings:** periodic, with the phone's announce interval/threshold/items, via [AnnouncementScheduler].
 * - **Ticks:** [WatchTickStream], only in EVERYTHING during a live survey.
 * - Respects theater mode (nothing), Do Not Disturb and the watch's vibrate/mute sound mode (alarms only).
 * - The current state is published as [status] and reported to the phone (WatchStatus), which then leaves
 *   ticks/readings to the watch when it would play them on its own speaker.
 *
 * Thread-safe (one lock). TTS and track creation are cheap enough to run under it.
 */
object WatchAudio {
    private const val TAG = "FieldTickAudio"
    private val lock = Any()

    private val _status = MutableStateFlow(WatchAudioStatus(WatchSpeakerMode.OFF, ticks = false, readings = false, alarms = false, tts = false))
    /** What the speaker does right now (reported to the phone). */
    val status: StateFlow<WatchAudioStatus> = _status.asStateFlow()

    private var speech: WatchSpeech? = null
    private var ticks: WatchTickStream? = null
    private var alarmTrack: AudioTrack? = null
    private val scheduler = AnnouncementScheduler()
    private var wasLive = false

    // ---- inputs ------------------------------------------------------------------------------------------------

    /** Once a second from the guard loop: starts/stops ticks and speech, speaks periodic readings. */
    fun onSecond(context: Context): Unit = synchronized(lock) {
        val app = context.applicationContext
        val prefs = WatchPrefs.get(app)
        val env = env(app, prefs.speaker.value)
        val alarms = WatchSpeakerRules.soundsAlarms(env)
        // The voice is needed for alarms too; created early (Wear TTS needs seconds to warm up), freed when off.
        if (alarms) ensureSpeech(app) else releaseSpeech()
        val tts = speech?.ready == true
        val readings = WatchSpeakerRules.speaksReadings(env, tts)
        val playTicks = WatchSpeakerRules.playsTicks(env)
        if (playTicks) startTicks(app) else stopTicks()
        if (env.sessionLive && !wasLive) scheduler.start(SystemClock.elapsedRealtime())
        wasLive = env.sessionLive
        if (readings) maybeSpeakReading(prefs)
        _status.value = WatchAudioStatus(prefs.speaker.value, ticks = playTicks, readings = readings, alarms = alarms, tts = tts)
    }

    /** Alarm decisions from [app.fieldtick.wear.AlarmCenter] (called with its effects, in order). */
    fun onAlarmEffects(context: Context, effects: List<AlarmEffect>) {
        val sound = WatchAlarmSound.decide(effects)
        if (sound == AlarmSound.None) return
        synchronized(lock) {
            val app = context.applicationContext
            when (sound) {
                AlarmSound.Stop -> stopAlarmSoundLocked()
                is AlarmSound.Play -> {
                    stopAlarmSoundLocked()
                    val env = env(app, WatchPrefs.get(app).speaker.value)
                    if (!WatchSpeakerRules.soundsAlarms(env) || !WatchPrefs.get(app).alarmSoundAllowed(sound.level)) return
                    playEarconLocked(app, sound.level, sound.local)
                    speakAlarmLocked(app, sound.level, sound.local)
                    scheduler.alarmSpeechFinished(SystemClock.elapsedRealtime()) // hold periodic readings off a while
                }
                AlarmSound.None -> Unit
            }
        }
    }

    /** The guard re-buzzes an unacknowledged alarm: replay the earcon (no speech). */
    fun onAlarmRepeat(context: Context, level: AlarmLevel): Unit = synchronized(lock) {
        val app = context.applicationContext
        if (!WatchSpeakerRules.soundsAlarms(env(app, WatchPrefs.get(app).speaker.value)) || !WatchPrefs.get(app).alarmSoundAllowed(level)) return
        playEarconLocked(app, level, local = level == AlarmLevel.CONNECTION_LOST && LiveStore.phoneLost())
    }

    /** Settings › Alarms › Test on the phone: the level's earcon, if the speaker sounds alarms (no speech). */
    fun onTestAlarm(context: Context, level: AlarmLevel): Unit = synchronized(lock) {
        val app = context.applicationContext
        // A test the user asked for on the phone sounds whatever the sound profile or mute says (the speaker mode still applies).
        if (WatchPrefs.get(app).speaker.value == WatchSpeakerMode.OFF || !hasOutput(app) || theaterMode(app)) return
        playEarconLocked(app, level, local = false)
    }

    /** Settings mirrored from the phone ([app.fieldtick.wearbridge.WearPaths.WATCH_SETTINGS]). */
    fun onPhoneSettings(context: Context, m: WatchSettingsMessage) {
        WatchPrefs.get(context).applyPhone(m)
        Log.i(TAG, "phone settings: speaker ${m.speaker}, now ${WatchPrefs.get(context).speaker.value}")
        refreshSoon(context)
    }

    /** Changed on the watch (ACTIONS page). */
    fun setMode(context: Context, mode: WatchSpeakerMode) {
        WatchPrefs.get(context).setSpeaker(mode)
        refreshSoon(context)
    }

    /** The guard stopped: no session, so nothing may keep playing. */
    fun stopAll(): Unit = synchronized(lock) {
        stopTicks()
        stopAlarmSoundLocked()
        releaseSpeech()
        wasLive = false
        _status.value = _status.value.copy(ticks = false, readings = false, alarms = false, tts = false)
    }

    private fun refreshSoon(context: Context) {
        // Apply now when the guard runs (the next tick would do it within a second anyway); otherwise just publish.
        if (LiveStore.guardState.value == GuardState.RUNNING) {
            onSecond(context)
        } else {
            _status.value = _status.value.copy(mode = WatchPrefs.get(context).speaker.value)
        }
    }

    // ---- environment -------------------------------------------------------------------------------------------

    internal fun freshness(
        frame: LiveFrame?,
        ageMs: Long,
        readingAgeMs: Long?,
        phoneReachable: Boolean?,
    ): Freshness? = frame?.let {
        FreshnessRules.classify(
            it.link,
            ageMs,
            phoneReachable = phoneReachable,
            readingAgeMs = readingAgeMs,
        )
    }

    private fun env(context: Context, mode: WatchSpeakerMode): SpeakerEnv {
        val f = LiveStore.frame
        val now = SystemClock.elapsedRealtime()
        val age = LiveStore.ageMs(now)
        val freshness = freshness(f, age, LiveStore.readingAgeMs(now), LiveStore.phoneReachable.value)
        // Speaker OFF (the default) plays nothing whatever the outputs, DND or theater mode say, so the guard's
        // 1-s tick skips those system calls.
        val off = mode == WatchSpeakerMode.OFF
        return SpeakerEnv(
            mode = mode,
            phoneAudioOnHeadset = f?.phoneAudioOnHeadset,
            sessionLive = WatchSpeakerRules.sessionLive(LiveStore.guardState.value == GuardState.RUNNING, f?.link, freshness),
            hasOutput = !off && hasOutput(context),
            quiet = !off && quiet(context),
            theater = !off && theaterMode(context),
            phoneMuted = f?.muted == true,
            ticksAllowed = WatchPrefs.get(context).ticksAllowed,
            voiceAllowed = WatchPrefs.get(context).voiceAllowed,
            alarms = WatchPrefs.get(context).alarmSounds,
        )
    }

    private fun hasOutput(context: Context): Boolean {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUDIO_OUTPUT)) return false
        val am = context.getSystemService(AudioManager::class.java) ?: return false
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        }
    }

    /** DND (any filter but "all") or the watch set to vibrate/mute: non-alarm sound stays off. */
    private fun quiet(context: Context): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java)
        val dnd = nm != null && nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
        val am = context.getSystemService(AudioManager::class.java)
        val ringerQuiet = am != null && am.ringerMode != AudioManager.RINGER_MODE_NORMAL
        return dnd || ringerQuiet
    }

    /** Wear OS theater mode ("theater_mode_on", Settings.Global): the wearer asked for silence. */
    private fun theaterMode(context: Context): Boolean =
        runCatching { Settings.Global.getInt(context.contentResolver, "theater_mode_on", 0) == 1 }.getOrDefault(false)

    // ---- speech ------------------------------------------------------------------------------------------------

    private fun ensureSpeech(context: Context) {
        if (speech == null) speech = WatchSpeech(context)
    }

    private fun releaseSpeech() {
        speech?.shutdown()
        speech = null
    }

    internal fun announcementConfig(config: AudioConfig): AudioConfig = config.copy(
        announceEnabled = config.announceIntervalS > 0,
        announceIntervalS = config.announceIntervalS.coerceAtLeast(0),
        announceMinChangePct = config.announceMinChangePct,
        // An empty selection means "announce nothing", not "restore the default items".
        announceItems = config.announceItems,
    )

    private fun maybeSpeakReading(prefs: WatchPrefs) {
        val s = speech ?: return
        val f = LiveStore.frame ?: return
        val a = prefs.announce
        scheduler.config = announcementConfig(
            AudioConfig(
                announceEnabled = a.intervalS > 0, announceIntervalS = a.intervalS.coerceAtLeast(0),
                announceMinChangePct = a.minChangePct, announceItems = a.items,
            ),
        )
        val r = SpokenReading(
            doseRateMicroSvH = f.doseRateMicroSvH.toDouble().takeIf { it.isFinite() },
            cps = f.cps.toDouble().takeIf { it.isFinite() },
            backgroundRatio = f.backgroundRatio.toDouble().takeIf { it.isFinite() },
            trend = f.trend,
            sessionDoseMicroSv = f.sessionDoseMicroSv.toDouble().takeIf { it.isFinite() },
        )
        val now = SystemClock.elapsedRealtime()
        if (!scheduler.onReading(now, r)) return
        val items = scheduler.config.announceItems
        if (s.speakReading { lang -> PhraseBuilder(lang, a.unit).reading(r, items) }) scheduler.markAnnounced(now, r)
    }

    private fun speakAlarmLocked(context: Context, level: AlarmLevel, local: Boolean) {
        val s = speech ?: return
        val unit = WatchPrefs.get(context).announce.unit
        val dose = LiveStore.frame?.doseRateMicroSvH?.toDouble()
        s.speakAlarm { lang ->
            WatchPhrases.alarm(level, local, dose, PhraseBuilder(lang, unit))
                ?: localized(context, lang, if (level == AlarmLevel.NONE) R.string.alarm_phone_back else R.string.alarm_phone_silent)
        }
    }

    /** A watch string in the voice's language (never Czech words for an English voice). */
    private fun localized(context: Context, lang: SpeechLanguage, res: Int): String {
        val cfg = Configuration(context.resources.configuration).apply { setLocale(lang.locale) }
        return context.createConfigurationContext(cfg).getString(res)
    }

    // ---- earcons -----------------------------------------------------------------------------------------------

    private fun playEarconLocked(context: Context, level: AlarmLevel, local: Boolean) {
        stopAlarmTrackLocked()
        val am = context.getSystemService(AudioManager::class.java)
        val rate = am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?.takeIf { it in 8_000..192_000 } ?: 48_000
        val pcm = EarconLibrary.render(WatchPhrases.earcon(level, local), rate)
        for (i in pcm.indices) pcm[i] *= EARCON_GAIN
        try {
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 4)
                .build()
            if (t.state == AudioTrack.STATE_NO_STATIC_DATA || t.state == AudioTrack.STATE_INITIALIZED) {
                t.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                // Released by the next earcon or stop; a finished static track holds no audio resources worth a timer.
                t.notificationMarkerPosition = pcm.size
                t.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                    override fun onMarkerReached(track: AudioTrack) {
                        synchronized(lock) { if (alarmTrack === track) stopAlarmTrackLocked() }
                    }
                    override fun onPeriodicNotification(track: AudioTrack) {}
                })
                t.play()
                alarmTrack = t
            } else {
                t.release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "earcon failed", e)
        }
    }

    private fun stopAlarmTrackLocked() {
        alarmTrack?.let {
            runCatching { it.stop() }
            it.release()
        }
        alarmTrack = null
    }

    private fun stopAlarmSoundLocked() {
        stopAlarmTrackLocked()
        speech?.stopAlarm()
    }

    // ---- ticks -------------------------------------------------------------------------------------------------

    private fun startTicks(context: Context) {
        if (ticks?.isAlive == true) return
        ticks = WatchTickStream(context).also { it.start() }
    }

    private fun stopTicks() {
        ticks?.stop()
        ticks = null
    }

    /** Earcons a little below full scale: the watch speaker distorts at 0 dBFS. */
    private const val EARCON_GAIN = 0.85f
}
