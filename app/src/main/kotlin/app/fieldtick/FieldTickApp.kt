package app.fieldtick

import app.fieldtick.prefs.KnownDetector
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.StrictMode
import androidx.annotation.VisibleForTesting
import app.fieldtick.backup.BackupPrefsStore
import app.fieldtick.backup.FolderBackupWorker
import app.fieldtick.drive.DriveBackupManager
import app.fieldtick.detector.linegeiger.LineGeigerDriver
import kotlinx.coroutines.Dispatchers
import app.fieldtick.session.Target
import app.fieldtick.ui.records.SharedRecordsPrefs
import kotlinx.coroutines.launch

/** Application: notification channels, process-wide [graph], data start-up housekeeping. */
class FieldTickApp : Application() {
    private val realGraph by lazy { AppGraph(this) }

    /** Tests may replace the graph (fake survey state/commands) before any screen is composed. */
    @VisibleForTesting
    @Volatile var graphOverride: AppGraph? = null

    val graph: AppGraph get() = graphOverride ?: realGraph

    /** Set once this process tried to resume the remembered detector (cold start or after process death). */
    @Volatile var resumeAttempted = false

    /** Compatibility accessors (older call sites). */
    val appScope get() = graph.appScope
    val session get() = graph.session
    val wear get() = graph.wear

    override fun onCreate() {
        super.onCreate()
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) enableStrictMode()
        createChannels()
        graph.appScope.launch(Dispatchers.IO) {
            // Warm the SharedPreferences the UI reads (remembered detector), so the main thread never waits on disk.
            getSharedPreferences("device", Context.MODE_PRIVATE).all
            getSharedPreferences(SharedRecordsPrefs.FILE, Context.MODE_PRIVATE).all
            // Close sessions left open by a crash, clean transient files — before any survey records.
            runCatching { graph.data.onAppStart() }.onFailure { Log.e(TAG, "data start-up failed", it) }
            // A staged restore was held back (data recorded since it was prepared): say so, don't apply silently.
            runCatching { if (graph.data.restoreBlockedOnStart) notifyRestoreBlocked() }.onFailure { Log.w(TAG, "restore notice", it) }
            // Drive backup: registers itself as the data layer's backup transport and re-applies the schedule.
            runCatching { DriveBackupManager.install(this@FieldTickApp) }.onFailure { Log.w(TAG, "Drive backup unavailable", it) }
            // Build the survey engine (and its DeviceSession/bridges) here rather than on the main thread.
            runCatching {
                graph.engine
                graph.usbMonitor.start()
            }.onFailure { Log.e(TAG, "engine init failed", it) }
            // Integrations (local broadcast API + MQTT / Home Assistant), initialized off the main thread.
            runCatching { graph.integrations.start() }.onFailure { Log.w(TAG, "integrations init failed", it) }
            // A hand-off to the vendor app that was pending when the process died.
            runCatching { graph.handOff.load() }.onFailure { Log.w(TAG, "hand-off state", it) }
            // Backup bookkeeping: start the "never backed up" reminder clock once.
            runCatching { BackupPrefsStore.get(this@FieldTickApp).ensureFirstSeen(System.currentTimeMillis()) }
            // After-session backups (Drive sync, automatic folder), whichever way the recording ended
            // (button, watch, notification, release).
            launch {
                var wasRecording = false
                graph.state.collect { s ->
                    if (wasRecording && !s.recording.active) {
                        runCatching { graph.drive.onSessionEnded() }
                        runCatching {
                            val folder = BackupPrefsStore.get(this@FieldTickApp).current().folder
                            FolderBackupWorker.onSessionEnded(this@FieldTickApp, folder)
                        }.onFailure { Log.w(TAG, "after-session folder backup", it) }
                    }
                    wasRecording = s.recording.active
                }
            }
            // Remember what each connected detector supports (Settings shows availability while disconnected).
            launch {
                graph.state.collect { s ->
                    val d = s.device ?: return@collect
                    val caps = d.capabilities ?: return@collect
                    if (d.storageKey.isBlank()) return@collect
                    runCatching { graph.knownDetectors.remember(KnownDetector(d.storageKey, graph.detectorName(d), d.driverId, caps)) }
                }
            }
            runCatching {
                graph.uiPrefs.prefs.collect { p ->
                    graph.session.rawCapture = p.rawCapture
                    graph.session.experimentalFeatures = p.developerMode
                    graph.developerMode = p.developerMode
                    graph.audio.setTtsEngine(p.ttsEngine)
                }
            }.onFailure { Log.w(TAG, "ui prefs", it) }
        }
        // The map engine (MapLibre native library, ~0.5 s of main-thread disk reads) is initialised lazily by
        // the map composables and OfflineMapManager (FieldTickMaps.ensure), not on every cold start: a service-only
        // start (detector presence, process restart) never needs it.
        // Reconnect immediately when Bluetooth comes back (instead of waiting out the backoff).
        registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                        BluetoothAdapter.STATE_ON -> if (graph.engine.isRunning) graph.engine.onBluetoothStateChanged(true)
                        BluetoothAdapter.STATE_OFF -> if (graph.engine.isRunning) graph.engine.onBluetoothStateChanged(false)
                    }
                }
            },
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
        )
    }

    /** Channels (names follow the locale; re-created on locale change by [onConfigurationChanged]). */
    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_LIVE, getString(R.string.ft_channel_live), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.ft_channel_live_desc)
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALARM, getString(R.string.ft_channel_alarm), NotificationManager.IMPORTANCE_HIGH).apply {
                description = getString(R.string.ft_channel_alarm_desc)
                enableVibration(true)
            },
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        runCatching { createChannels() }
    }

    /** "Backup restore held back" → opens the app (Settings › Backup shows the banner with Apply / Discard). */
    private fun notifyRestoreBlocked() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
        val pi = android.app.PendingIntent.getActivity(
            this, RESTORE_BLOCKED_NOTIFICATION_ID, launch,
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = getString(R.string.ft_restore_blocked_text)
        val n = androidx.core.app.NotificationCompat.Builder(this, CHANNEL_LIVE)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle(getString(R.string.ft_restore_blocked_title))
            .setContentText(text)
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(RESTORE_BLOCKED_NOTIFICATION_ID, n)
    }

    /** Debug builds: log main-thread disk/network access and leaked closeables/activities. */
    private fun enableStrictMode() {
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog().build())
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectActivityLeaks()
                .detectLeakedRegistrationObjects()
                .penaltyLog()
                .build(),
        )
    }

    fun savedTarget(): Target? {
        val p = getSharedPreferences("device", Context.MODE_PRIVATE)
        // "simDriver": which simulator (missing = the RadiaCode one, as stored before the driver layer).
        if (p.getBoolean("sim", false)) return Target.simulatorFor(p.getString("simDriver", null) ?: Target.SIMULATOR_DRIVER)
        if (p.getString("kind", "ble") == "usb") {
            val deviceId = p.getString("usbDeviceId", null) ?: return null
            val driver = p.getString("driver", null) ?: Target.DEFAULT_DRIVER
            return Target.Usb(
                deviceId = deviceId,
                name = p.getString("name", deviceId) ?: deviceId,
                vendorId = p.getInt("usbVid", 0),
                productId = p.getInt("usbPid", 0),
                driverId = driver,
            )
        }
        if (p.getString("kind", null) == "lan") {
            val host = p.getString("host", null) ?: return null
            val port = p.getInt("port", 0)
            val driver = p.getString("driver", null) ?: return null
            val name = p.getString("name", "$host:$port") ?: "$host:$port"
            return Target.Lan(
                host = host,
                port = port,
                name = name,
                driverId = driver,
                url = p.getString("url", null),
                configId = p.getString("configId", null),
                configJson = p.getString("configJson", null),
                configDisplayName = p.getString("configDisplayName", null),
            )
        }
        if (p.getString("kind", null) == "audio") {
            val id = p.getInt("audioInputId", -1)
            val key = p.getString("audioInputKey", null)
            val name = p.getString("audioInputName", null)
            if (key != null && name != null) {
                return Target.Audio(
                    inputId = id,
                    inputKey = key,
                    inputName = name,
                    configId = p.getString("audioConfigId", null),
                    label = p.getString("audioLabel", "").orEmpty(),
                )
            }
        }
        val addr = p.getString("address", null) ?: return null
        val name = p.getString("name", addr) ?: addr
        val driver = p.getString("driver", null)
        if (p.getBoolean("spp", false)) {
            return Target.Spp(
                address = addr,
                name = name,
                driverId = driver ?: LineGeigerDriver.ID,
                configId = p.getString("configId", null),
                configJson = p.getString("configJson", null),
                configDisplayName = p.getString("configDisplayName", null),
            )
        }
        // "driver" missing = RadiaCode (targets remembered before the driver layer).
        return Target.Ble(
            address = addr,
            name = name,
            driverId = driver ?: Target.DEFAULT_DRIVER,
            configId = p.getString("configId", null),
            configJson = p.getString("configJson", null),
            configDisplayName = p.getString("configDisplayName", null),
            bleProfileName = p.getString("bleProfileName", null),
        )
    }

    /** False after "Release detector": don't grab the detector again just because the app opened. */
    var autoResume: Boolean
        get() = getSharedPreferences("device", Context.MODE_PRIVATE).getBoolean("autoResume", false)
        set(v) = getSharedPreferences("device", Context.MODE_PRIVATE).edit().putBoolean("autoResume", v).apply()

    fun saveTarget(t: Target) {
        getSharedPreferences("device", Context.MODE_PRIVATE).edit().apply {
            when (t) {
                is Target.Ble -> putBoolean("sim", false)
                    .putString("kind", "ble")
                    .putBoolean("spp", false)
                    .putString("address", t.address)
                    .putString("name", t.name)
                    .putString("driver", t.driverId)
                    .putString("configId", t.configId)
                    .putString("configJson", t.configJson)
                    .putString("configDisplayName", t.configDisplayName)
                    .putString("bleProfileName", t.bleProfileName)
                    .remove("host")
                    .remove("port")
                    .remove("url")
                is Target.Usb -> putBoolean("sim", false)
                    .putString("kind", "usb")
                    .putBoolean("spp", false)
                    .putString("usbDeviceId", t.deviceId)
                    .putInt("usbVid", t.vendorId)
                    .putInt("usbPid", t.productId)
                    .putString("name", t.name)
                    .putString("driver", t.driverId)
                    .remove("address")
                    .remove("host")
                    .remove("port")
                    .remove("url")
                is Target.Spp -> putBoolean("sim", false)
                    .putString("kind", "ble")
                    .putBoolean("spp", true)
                    .putString("address", t.address)
                    .putString("name", t.name)
                    .putString("driver", t.driverId)
                    .putString("configId", t.configId)
                    .putString("configJson", t.configJson)
                    .putString("configDisplayName", t.configDisplayName)
                    .remove("host")
                    .remove("port")
                    .remove("url")
                is Target.Lan -> putBoolean("sim", false)
                    .putString("kind", "lan")
                    .putBoolean("spp", false)
                    .putString("host", t.host)
                    .putInt("port", t.port)
                    .putString("name", t.name)
                    .putString("driver", t.driverId)
                    .putString("url", t.url)
                    .putString("configId", t.configId)
                    .putString("configJson", t.configJson)
                    .putString("configDisplayName", t.configDisplayName)
                    .remove("address")
                    .remove("bleProfileName")
                Target.Simulator, is Target.DriverSimulator -> putBoolean("sim", true)
                    .putString("simDriver", t.driverId)
                    .remove("kind")
                    .remove("host")
                    .remove("port")
                    .remove("url")
                is Target.Audio -> putBoolean("sim", false)
                    .putString("kind", "audio")
                    .putBoolean("spp", false)
                    .putInt("audioInputId", t.inputId)
                    .putString("audioInputKey", t.inputKey)
                    .putString("audioInputName", t.inputName)
                    .putString("audioConfigId", t.configId)
                    .putString("audioLabel", t.label)
                    .remove("address")
                    .remove("host")
                    .remove("port")
                    .remove("url")
            }
        }.apply()
        when (t) {
            is Target.Ble -> graph.appScope.launch {
                runCatching { graph.data.settings.rememberDevice(t.address, t.name, t.driverId) }
            }
            is Target.Spp -> graph.appScope.launch {
                runCatching { graph.data.settings.rememberDevice(t.address, t.name, t.driverId) }
            }
            else -> Unit
        }
    }

    /**
     * Forgets the remembered detector (Detector → Forget): no target, no auto-resume. Disk IO: call off the main
     * thread. The settings' device memory and the CompanionDeviceManager association are cleared by the caller.
     */
    fun forgetTarget() {
        getSharedPreferences("device", Context.MODE_PRIVATE).edit()
            .remove("address").remove("name").remove("driver")
            .remove("kind").remove("usbDeviceId").remove("usbVid").remove("usbPid").remove("simDriver")
            .remove("host").remove("port").remove("url")
            .remove("configId").remove("configJson").remove("configDisplayName")
            .remove("bleProfileName")
            .remove("audioInputId").remove("audioInputKey").remove("audioInputName")
            .remove("audioConfigId").remove("audioLabel")
            .putBoolean("sim", false).putBoolean("spp", false).putBoolean("autoResume", false)
            .commit()
    }

    /** Drops the simulator as the remembered target (the previous real detector, if any, is remembered again). */
    fun clearSimulatorTarget() {
        getSharedPreferences("device", Context.MODE_PRIVATE).edit().putBoolean("sim", false).commit()
    }

    companion object {
        private const val TAG = "FieldTick"
        const val CHANNEL_LIVE = "live"
        const val CHANNEL_ALARM = "alarm"
        private const val RESTORE_BLOCKED_NOTIFICATION_ID = 0x5E57
    }
}

val Context.app: FieldTickApp get() = applicationContext as FieldTickApp
