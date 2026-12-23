package app.fieldtick.audio.media

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** An earbud gesture as delivered over AVRCP. */
enum class HeadsetGesture {
    /** Single tap/squeeze: PLAY, PAUSE, PLAY_PAUSE or HEADSETHOOK. */
    SINGLE,
    /** Double tap/squeeze: MEDIA_NEXT. */
    DOUBLE,
    /** Triple tap/squeeze: MEDIA_PREVIOUS. */
    TRIPLE,
}

/**
 * Observable state.
 * @property active our MediaSession is active.
 * @property otherMediaPlaying another app (probably a music player) is actively playing media.
 *   While that's true, Android routes earbud buttons to that app and **taps won't reach us**.
 *   Show a hint in the UI. Best effort: Android doesn't tell normal apps which UID owns a
 *   player, so this counts active media-usage players beyond our own.
 */
data class HeadsetButtonState(
    val active: Boolean = false,
    val otherMediaPlaying: Boolean = false,
)

/**
 * Receives earbud button presses (earbud squeezes etc.) through a framework [MediaSession].
 *
 * ## How Android routes media buttons (AOSP `MediaSessionStack`/`AudioPlayerStateMonitor`)
 * The media-button session is the session belonging to the UID whose audio player became
 * active **most recently among those still active**. Selection is purely by player activity:
 * - no usage filter (only SoundPool is excluded);
 * - focus isn't required;
 * - PlaybackState isn't consulted.
 *
 * A player counts while it is started and not muted by the client (`AudioTrack.setVolume(0)`,
 * a VolumeShaper to 0, or the PLAY_AUDIO app-op). So [app.fieldtick.audio.AudioEngine]'s
 * continuously playing track (zeros between ticks, never paused or volume-muted) is what makes
 * this session the button receiver. Consequences:
 * - **When a music app starts**, it becomes the most recent player and gets the buttons;
 *   earbud taps then control the music, not announcements ([HeadsetButtonState.otherMediaPlaying]).
 * - **When the music pauses**, our still-active track is promoted back and taps come back to
 *   us. The next "play" tap then announces instead of resuming the music.
 * - **Restarting the track** while music plays makes us the most recent player and steals the
 *   buttons from the music app. The engine only re-creates its track on errors.
 * - No MediaStyle notification and no `mediaPlayback` foreground-service type are needed for
 *   routing. A `connectedDevice` FGS is fine (and avoids the media-FGS demotion rules).
 *
 * ## How the taps arrive
 * Most AVRCP headsets send PLAY or PAUSE (they pick one based on the play status
 * we report), never PLAY_PAUSE. Double squeeze is MEDIA_NEXT and triple is MEDIA_PREVIOUS
 * (Bluetooth `AvrcpPassthrough.toKeyCode`). Wired headsets send HEADSETHOOK. Rather than rely
 * on [MediaSession.Callback]'s defaults (which drop keys whose action bits aren't set and add
 * a double-tap delay), [MediaSession.Callback.onMediaButtonEvent] handles ACTION_DOWN with
 * repeatCount 0 directly.
 *
 * Sources: android.googlesource.com platform/frameworks/base main:
 * - `services/core/java/com/android/server/media/{MediaSessionStack,AudioPlayerStateMonitor,MediaSessionService}.java`
 * - `media/java/android/media/session/MediaSession.java`
 *
 * And from packages/modules/Bluetooth: `avrcp/helpers/AvrcpPassthrough.java`.
 *
 * ## Threading
 * Create, [activate], [deactivate] and [release] on any thread; callbacks are delivered on the
 * main looper (or the given [handler]).
 *
 * @param onGesture invoked for each recognised gesture.
 * @param ownMediaPlayers how many active media-usage players are our own (normally 1 while the
 *   engine runs), used for [HeadsetButtonState.otherMediaPlaying].
 */
class HeadsetButtonController(
    context: Context,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val ownMediaPlayers: () -> Int = { 1 },
    private val onGesture: (HeadsetGesture) -> Unit,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val lock = Any()
    private var session: MediaSession? = null
    private var released = false

    private val _state = MutableStateFlow(HeadsetButtonState())
    val state: StateFlow<HeadsetButtonState> = _state.asStateFlow()

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            updateOtherPlaying(configs)
        }
    }

    private val callback = object : MediaSession.Callback() {
        override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
            val event = mediaButtonIntent.keyEvent() ?: return super.onMediaButtonEvent(mediaButtonIntent)
            val gesture = gestureFor(event.keyCode) ?: return super.onMediaButtonEvent(mediaButtonIntent)
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) onGesture(gesture)
            return true // consume DOWN and UP of the keys we handle
        }
    }

    /** Creates (if needed) and activates the session. Idempotent. */
    fun activate(): Unit = synchronized(lock) {
        check(!released) { "released" }
        val s = session ?: MediaSession(appContext, "FieldTick").also { s ->
            s.setCallback(callback, handler)
            s.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "FieldTick survey")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Tap to hear the reading")
                    .build(),
            )
            s.setPlaybackToLocal(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            session = s
        }
        // STATE_PLAYING: the AVRCP play status the earbuds read. Speed 0 keeps a static position.
        s.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                )
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 0f)
                .build(),
        )
        if (!s.isActive) {
            s.isActive = true
            audioManager.registerAudioPlaybackCallback(playbackCallback, handler)
            updateOtherPlaying(audioManager.activePlaybackConfigurations)
        }
        _state.update { it.copy(active = true) }
    }

    /** Deactivates the session (buttons go back to other apps). Idempotent. */
    fun deactivate(): Unit = synchronized(lock) {
        val s = session ?: return
        if (s.isActive) {
            s.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0, 0f).build())
            s.isActive = false
            audioManager.unregisterAudioPlaybackCallback(playbackCallback)
        }
        _state.update { HeadsetButtonState() }
    }

    /** Releases the session. The instance can't be used afterwards. */
    fun release(): Unit = synchronized(lock) {
        deactivate()
        session?.release()
        session = null
        released = true
    }

    private fun updateOtherPlaying(configs: List<AudioPlaybackConfiguration>) {
        val media = configs.count {
            when (it.audioAttributes.usage) {
                AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN -> true
                else -> false
            }
        }
        _state.update { it.copy(otherMediaPlaying = media > ownMediaPlayers()) }
    }

    companion object {
        /** Maps a media key code to a gesture, or null for keys we don't handle. */
        fun gestureFor(keyCode: Int): HeadsetGesture? = when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> HeadsetGesture.SINGLE
            KeyEvent.KEYCODE_MEDIA_NEXT -> HeadsetGesture.DOUBLE
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> HeadsetGesture.TRIPLE
            else -> null
        }

        private fun Intent.keyEvent(): KeyEvent? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            } else {
                @Suppress("DEPRECATION")
                getParcelableExtra(Intent.EXTRA_KEY_EVENT)
            }
    }
}
