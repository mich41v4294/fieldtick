package app.fieldtick.wear.surfaces

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import app.fieldtick.prefs.KeyValueStore
import app.fieldtick.prefs.PrefsFiles
import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import android.provider.Settings
import app.fieldtick.wear.LiveStore
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import app.fieldtick.model.LinkState
import app.fieldtick.wear.AlarmCenter
import app.fieldtick.wear.WatchPrefs
import app.fieldtick.wear.logic.FrameSnapshot
import app.fieldtick.wear.logic.PersistPolicy
import app.fieldtick.wear.logic.PushLimiter
import app.fieldtick.wear.logic.SurfaceModel
import app.fieldtick.wear.logic.SurfaceRules
import app.fieldtick.wear.logic.SurfaceStatus
import app.fieldtick.wearbridge.LiveFrame
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Feeds the tile and the complications ("surfaces") from the live frames, battery-consciously:
 *
 * - **Snapshot.** The last frame is kept in memory and written to SharedPreferences at most every 5 s (at once,
 *   synchronously, when link/alarm/ack state changes), so a surface shows the last value with its age even
 *   after the process was killed or the watch rebooted.
 * - **Pushes.** Complication/tile updates are requested at most every [COMPLICATION_INTERVAL_MS] /
 *   [TILE_INTERVAL_MS] (slower with the screen off), immediately when status, alarm level or unit changes,
 *   and never for surfaces that aren't in use.
 * - **Honest staleness.** While a session runs, a 1 Hz in-memory check pushes the moment the data turns
 *   stale. If the process is dead, the timelines handed to the watch face / tile renderer switch to the "no
 *   data" variant on their own, and the complications' 5-min UPDATE_PERIOD is the last backstop.
 */
object Surfaces {
    private const val TAG = "FieldTick"
    private const val KEY_SNAPSHOT = "snapshot"
    private const val KEY_ACTIVE_COMPLICATIONS = "active_complications"
    private const val KEY_TILE_ACTIVE = "tile_active"

    /** Push interval with the screen on. The live variant stays valid [SILENT_MS] + this long. */
    const val COMPLICATION_INTERVAL_MS = 10_000L
    /** With the screen off (ambient watch faces redraw about once a minute anyway). */
    const val COMPLICATION_INTERVAL_SCREEN_OFF_MS = 60_000L
    const val TILE_INTERVAL_MS = 20_000L

    private val lock = Any()
    @Volatile private var snapshot: FrameSnapshot? = null
    @Volatile private var loaded = false
    private var persist = PersistPolicy()
    private val complicationLimiter = PushLimiter(COMPLICATION_INTERVAL_MS)
    private val tileLimiter = PushLimiter(TILE_INTERVAL_MS)
    private var watchdog: Job? = null
    @Volatile private var screenReceiverRegistered = false

    private fun prefs(context: Context): KeyValueStore = SharedPreferencesKeyValueStore.open(context, PrefsFiles.WATCH_SURFACES)

    // ---- Snapshot ------------------------------------------------------------------------------------------

    /** The latest frame: in memory, or the persisted one after a process restart. */
    fun snapshot(context: Context): FrameSnapshot? {
        if (!loaded) synchronized(lock) {
            if (!loaded) {
                if (snapshot == null) snapshot = FrameSnapshot.decode(prefs(context).getString(KEY_SNAPSHOT, null))
                loaded = true
            }
        }
        return snapshot
    }

    /** Current model for rendering (judged against now). */
    fun model(context: Context, nowWallMs: Long = System.currentTimeMillis(), nowElapsedMs: Long = SystemClock.elapsedRealtime()): SurfaceModel =
        SurfaceRules.model(
            snapshot(context), nowWallMs, nowElapsedMs, WatchPrefs.get(context).heroCps.value,
            nowBootCount = bootCount(context),
            // Same rule as the app and the guard: an unreachable phone makes the data stale after 5 s.
            phoneReachable = LiveStore.phoneReachable.value,
        )

    @Volatile private var boot: Int? = null

    /** Settings.Global.BOOT_COUNT (null if unavailable), cached for the life of the process. */
    private fun bootCount(context: Context): Int? = boot ?: runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)
    }.getOrNull()?.also { boot = it }

    // ---- Frames --------------------------------------------------------------------------------------------

    /** Called for every frame from the phone (WatchMessageService.onFrame). Cheap: no IPC unless a push is due. */
    fun onFrame(context: Context, frame: LiveFrame) {
        val app = context.applicationContext
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = bootCount(app)
        val prev = snapshot(app) // also makes sure an older persisted snapshot can't overwrite this one later
        // Same rule as LiveStore: the reading is as old as the first frame that carried its timestamp.
        val readingAgeAtReceipt = if (prev != null && prev.frame.timestampMs == frame.timestampMs) {
            prev.readingAgeMs(nowWall, nowElapsed, boot)
        } else {
            0L
        }
        val snap = FrameSnapshot(frame, nowWall, nowElapsed, boot, readingAgeAtReceipt)
        snapshot = snap
        val write = synchronized(lock) { persist.offer(frame, nowElapsed) }
        if (write != null) {
            prefs(app).edit(commit = write) { putString(KEY_SNAPSHOT, snap.encode()) }
        }
        push(app, force = false)
        if (frame.link != LinkState.DISCONNECTED) startWatchdog(app)
        registerScreenReceiver(app)
    }

    /** Re-render everything now (unit preference changed, app opened, screen turned on). */
    fun refreshAll(context: Context) = push(context.applicationContext, force = true)

    private fun push(context: Context, force: Boolean) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val m = model(context, nowElapsedMs = nowElapsed)
        val interactive = isInteractive(context)
        val (pushComplications, pushTile) = synchronized(lock) {
            if (force) {
                complicationLimiter.reset()
                tileLimiter.reset()
            }
            val c = complicationLimiter.offer(m.pushKey, nowElapsed, complicationInterval(interactive))
            // A tile is only seen with the screen on: with it off, only state changes are worth a request.
            val t = tileLimiter.offer(m.pushKey, nowElapsed, if (interactive) TILE_INTERVAL_MS else Long.MAX_VALUE / 4)
            c to t
        }
        if (pushComplications && hasActiveComplications(context)) requestComplications(context)
        if (pushTile && tileMaybeActive(context)) requestTile(context)
    }

    fun complicationInterval(interactive: Boolean): Long =
        if (interactive) COMPLICATION_INTERVAL_MS else COMPLICATION_INTERVAL_SCREEN_OFF_MS

    /** How long past the stale point a pushed live value may still be shown (covers the gap to the next push). */
    fun complicationGraceMs(context: Context): Long = complicationInterval(isInteractive(context))

    private fun isInteractive(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isInteractive ?: true

    /**
     * While a session runs, re-judge freshness every second (in memory, no IPC) and push when the status
     * changes, e.g. LIVE → STALE when the phone goes silent. Ends when nothing can change any more.
     */
    private fun startWatchdog(context: Context) {
        synchronized(lock) {
            if (watchdog?.isActive == true) return
            watchdog = AlarmCenter.scope.launch {
                var last = model(context).status
                while (isActive) {
                    delay(1_000)
                    val status = model(context).status
                    if (status != last) push(context, force = false) // key changed → goes through
                    last = status
                    if (status == SurfaceStatus.STALE || status == SurfaceStatus.ENDED || status == SurfaceStatus.NO_DATA) break
                }
            }
        }
    }

    /**
     * Screen on → push at once, so a glance at the watch face shows the current value, not the ambient one.
     * Screen off → push too, so the live entry gets the longer screen-off grace (otherwise an ambient face would
     * show "no data" between the slower screen-off pushes of a healthy session).
     */
    private fun registerScreenReceiver(context: Context) {
        if (screenReceiverRegistered) return
        synchronized(lock) {
            if (screenReceiverRegistered) return
            screenReceiverRegistered = true
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent) {
                        val m = model(c)
                        if (m.status != SurfaceStatus.NO_DATA) push(c.applicationContext, force = true)
                    }
                },
                IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) },
                // Screen on/off are protected system broadcasts (no other app can send them). NOT_EXPORTED would make
                // androidx guard the receiver with an app-private permission below API 33, which the system does not hold,
                // so the broadcast would never arrive on Wear OS 3 (API 30) watches.
                ContextCompat.RECEIVER_EXPORTED,
            )
        }.onFailure { Log.w(TAG, "screen receiver failed", it) }
    }

    // ---- Who is listening ----------------------------------------------------------------------------------

    /** [key] identifies one complication slot of one of our data sources, e.g. "DOSE_RATE:12". */
    fun onComplicationActivated(context: Context, key: String) = updateActive(context) { it + key }

    fun onComplicationDeactivated(context: Context, key: String) = updateActive(context) { it - key }

    private fun updateActive(context: Context, change: (Set<String>) -> Set<String>) = synchronized(lock) {
        val p = prefs(context)
        val now = change(p.getStringSet(KEY_ACTIVE_COMPLICATIONS))
        p.edit { putStringSet(KEY_ACTIVE_COMPLICATIONS, now) }
    }

    /**
     * Whether any complication of ours is on a watch face. Instances that predate this bookkeeping are unknown,
     * so an empty set only counts once the system has told us about at least one activation.
     */
    private fun hasActiveComplications(context: Context): Boolean {
        val p = prefs(context)
        return !p.contains(KEY_ACTIVE_COMPLICATIONS) || p.getStringSet(KEY_ACTIVE_COMPLICATIONS).isNotEmpty()
    }

    fun setTileActive(context: Context, active: Boolean) {
        val p = prefs(context)
        if (!p.contains(KEY_TILE_ACTIVE) || p.getBoolean(KEY_TILE_ACTIVE, true) != active) p.edit { putBoolean(KEY_TILE_ACTIVE, active) }
    }

    private fun tileMaybeActive(context: Context): Boolean = prefs(context).getBoolean(KEY_TILE_ACTIVE, true)

    // ---- Requests ------------------------------------------------------------------------------------------

    private fun requestComplications(context: Context) {
        for (cls in listOf(
            DoseRateComplicationService::class.java,
            CumulativeDoseComplicationService::class.java,
            StatusComplicationService::class.java,
        )) {
            runCatching {
                ComplicationDataSourceUpdateRequester.create(context, ComponentName(context, cls)).requestUpdateAll()
            }.onFailure { Log.w(TAG, "complication update request failed", it) }
        }
    }

    private fun requestTile(context: Context) {
        runCatching { TileService.getUpdater(context).requestUpdate(DoseTileService::class.java) }
            .onFailure { Log.w(TAG, "tile update request failed", it) }
    }

    /** Test hook: forget the in-memory state. */
    internal fun resetForTest() = synchronized(lock) {
        snapshot = null
        loaded = false
        persist = PersistPolicy()
        boot = null
        complicationLimiter.reset()
        tileLimiter.reset()
        watchdog?.cancel()
        watchdog = null
    }
}
