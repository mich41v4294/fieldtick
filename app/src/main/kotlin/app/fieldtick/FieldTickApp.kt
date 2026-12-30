package app.fieldtick

import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.protocol.sim.SimulatorOptions
import app.fieldtick.widget.FieldTickWidgetReceiver
import app.fieldtick.prefs.KnownDetector
import android.app.Application
import android.app.NotificationManager
import app.fieldtick.appinfo.AppInfo
import app.fieldtick.net.FieldTickHttp
import app.fieldtick.notify.NotificationChannels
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
import app.fieldtick.capture.AndroidDetectorCapturePort
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.detectoradd.DetectorCaptureEngine
import app.fieldtick.crash.AppCrashReports
import app.fieldtick.crash.CrashReporting
import app.fieldtick.crash.CrashReportsAccess
import app.fieldtick.backup.FolderBackupWorker
import app.fieldtick.ui.checksource.CheckSourceReminderWorker
import app.fieldtick.detector.linegeiger.LineGeigerDriver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import app.fieldtick.session.Target
import app.fieldtick.prefs.KeyValueStore
import app.fieldtick.prefs.PrefsFiles
import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.ui.doselog.DoseLevelNotifier
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Application: notification channels, process-wide [graph], data start-up housekeeping. */
class FieldTickApp : Application() {
    private val realGraphLazy = lazy { AppGraph(this) }
    private val realGraph get() = realGraphLazy.value

    /** Crash records and exit history (local only, see [CrashReporting]). */
    val crashReports: CrashReportsAccess by lazy { AppCrashReports(this, watch = { graph.wear }) }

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
        SurveyPermissions.init(this)
        // The one User-Agent of every third-party request (the shared HTTP client adds it).
        FieldTickHttp.userAgent = AppInfo.of(this).userAgent
        // First thing: record uncaught exceptions of every thread (UI, service, workers) in app-private storage.
        // The graph is only read when it already exists, so a crash during start-up is not made worse by building it.
        runCatching {
            CrashReporting.install(this) {
                if (realGraphLazy.isInitialized()) realGraphLazy.value.sessionIfCreated?.log?.value.orEmpty() else emptyList()
            }
        }
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) enableStrictMode()
        runCatching { createChannels() }.onFailure { Log.w(TAG, "notification channels", it) }
        // Detector request flow: the real (read-only) capture engine.
        DetectorCaptureEngine.factory = { AndroidDetectorCapturePort(it) }
        graph.appScope.launch(Dispatchers.IO) {
            // Group mode builds its engine (database, Keystore) off the main thread. A failure here (Keystore, storage)
            // must not take the whole app down from the app scope: group mode then stays unavailable, the rest works.
            runCatching {
                if (graph.groupCore != null) graph.groupRuntime.start()
                graph.groupNotifier?.start(graph.appScope)
            }.onFailure { if (it is CancellationException) throw it else Log.e(TAG, "group mode start-up failed", it) }
        }
        graph.appScope.launch(Dispatchers.IO) {
            // Personal dose log: one notice per period when a reference level the user set is reached (idle while none is set).
            runCatching {
                val d = graph.data
                DoseLevelNotifier(
                    this@FieldTickApp, d.settings.settings.map { it.doseLog }, { d.doseLog.changes() }, { zone -> d.doseLog.inputs(zone) },
                ).start(graph.appScope)
            }.onFailure { if (it is CancellationException) throw it else Log.w(TAG, "dose level notices unavailable", it) }
        }
        graph.appScope.launch(Dispatchers.IO) {
            // Warm the SharedPreferences the UI reads (remembered detector), so the main thread never waits on disk.
            // Best effort: a failure (e.g. the process or a Robolectric test environment going away under this IO
            // coroutine) must not escape as an uncaught exception from the app scope.
            runCatching {
                deviceStore().all()
                SharedPreferencesKeyValueStore.open(this@FieldTickApp, PrefsFiles.RECORDS_UI).all()
            }.onFailure { Log.w(TAG, "preferences warm-up", it) }
            // Apply the stored experimental-detectors switch before the first (auto-resume) connect builds its driver
            // environment; the long-lived collector further down only keeps it in sync afterwards.
            runCatchingCancellable {
                val p = graph.uiPrefs.prefs.first()
                graph.session.experimentalFeatures = p.experimentalDetectors
                graph.experimentalDetectors = p.experimentalDetectors
                graph.developerMode = p.developerMode
                SimulatorOptions.randomHotspots = p.simulatorHotspots
            }.onFailure { Log.w(TAG, "initial ui prefs", it) }
            // Close sessions left open by a crash, clean transient files — before any survey records.
            runCatchingCancellable { graph.data.onAppStart() }.onFailure { Log.e(TAG, "data start-up failed", it) }
            // A staged restore was held back (data recorded since it was prepared): say so, don't apply silently.
            runCatching { if (graph.data.restoreBlockedOnStart) notifyRestoreBlocked() }.onFailure { Log.w(TAG, "restore notice", it) }
            // Drive backup: registers itself as the data layer's backup transport and re-applies the schedule.
            runCatching { DriveSupport.install(this@FieldTickApp) }.onFailure { Log.w(TAG, "Drive backup unavailable", it) }
            // Widget picker preview drawn by the real layout (Android 15+; older versions use the static preview layout).
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                runCatching { androidx.glance.appwidget.GlanceAppWidgetManager(this@FieldTickApp).setWidgetPreviews(FieldTickWidgetReceiver::class) }
                    .onFailure { Log.w(TAG, "widget preview", it) }
            }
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
            runCatchingCancellable { BackupPrefsStore.get(this@FieldTickApp).ensureFirstSeen(System.currentTimeMillis()) }
            // Check-source reminder (opt-in): schedule or cancel the daily check whenever the switch changes.
            launch {
                graph.uiPrefs.prefs.map { it.checkSourceReminder }.distinctUntilChanged().collect { on ->
                    runCatching { CheckSourceReminderWorker.apply(this@FieldTickApp, on) }
                        .onFailure { Log.w(TAG, "check-source reminder schedule", it) }
                }
            }
            // After-session backups (Drive sync, automatic folder), whichever way the recording ended
            // (button, watch, notification, release).
            launch {
                var wasRecording = false
                graph.state.collect { s ->
                    if (wasRecording && !s.recording.active) {
                        runCatching { graph.drive?.onSessionEnded() }
                        runCatchingCancellable {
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
            runCatchingCancellable {
                graph.uiPrefs.prefs.collect { p ->
                    graph.session.rawCapture = p.rawCapture
                    graph.session.experimentalFeatures = p.experimentalDetectors
                    graph.experimentalDetectors = p.experimentalDetectors
                    graph.developerMode = p.developerMode
                    SimulatorOptions.randomHotspots = p.simulatorHotspots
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

    /**
     * Never called on a device (the process is simply killed). Robolectric calls it when a test's application is torn
     * down: the app-scope coroutines started in [onCreate] (IO warm-up, notifiers, prefs collectors) then stop instead
     * of failing against the removed storage, and a late failure cannot surface in a later test of the same JVM
     * (`UncaughtExceptionsBeforeTest`).
     */
    override fun onTerminate() {
        if (realGraphLazy.isInitialized()) realGraphLazy.value.appScope.cancel()
        graphOverride?.appScope?.cancel()
        super.onTerminate()
    }

    /** Channels and channel groups (names follow the locale; re-run on locale change by [onConfigurationChanged]). */
    private fun createChannels() = NotificationChannels.ensure(this)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        runCatching { createChannels() }
    }

    /** "Backup restore held back" → opens the app (Settings › Backup shows the banner with Apply / Discard). */
    private fun notifyRestoreBlocked() {
        if (!NotificationChannels.canPost(this, NotificationChannels.BACKUP)) return
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
        val pi = android.app.PendingIntent.getActivity(
            this, RESTORE_BLOCKED_NOTIFICATION_ID, launch,
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = getString(R.string.ft_restore_blocked_text)
        val n = androidx.core.app.NotificationCompat.Builder(this, NotificationChannels.BACKUP)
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
        val p = deviceStore()
        // "simDriver": which simulator (missing = the RadiaCode one, as stored before the driver layer).
        if (p.getBoolean("sim", false)) return Target.simulatorFor(p.getString("simDriver", null) ?: Target.SIMULATOR_DRIVER)
        if (p.getString("kind", "ble") == "usb") {
            val deviceId = p.getString("usbDeviceId", null) ?: return null
            val driver = p.getString("driver", null) ?: DEFAULT_DRIVER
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
            driverId = driver ?: DEFAULT_DRIVER,
            configId = p.getString("configId", null),
            configJson = p.getString("configJson", null),
            configDisplayName = p.getString("configDisplayName", null),
            bleProfileName = p.getString("bleProfileName", null),
        )
    }

    /** False after "Release detector": don't grab the detector again just because the app opened. */
    var autoResume: Boolean
        get() = deviceStore().getBoolean("autoResume", false)
        set(v) = deviceStore().edit { putBoolean("autoResume", v) }

    /** The remembered-detector file (`device`). */
    private fun deviceStore(): KeyValueStore = SharedPreferencesKeyValueStore.open(this, PrefsFiles.DEVICE)

    fun saveTarget(t: Target) {
        deviceStore().edit {
            when (t) {
                is Target.Ble -> {
                    putBoolean("sim", false)
                    putString("kind", "ble")
                    putBoolean("spp", false)
                    putString("address", t.address)
                    putString("name", t.name)
                    putString("driver", t.driverId)
                    putString("configId", t.configId)
                    putString("configJson", t.configJson)
                    putString("configDisplayName", t.configDisplayName)
                    putString("bleProfileName", t.bleProfileName)
                    remove("host")
                    remove("port")
                    remove("url")
                }
                is Target.Usb -> {
                    putBoolean("sim", false)
                    putString("kind", "usb")
                    putBoolean("spp", false)
                    putString("usbDeviceId", t.deviceId)
                    putInt("usbVid", t.vendorId)
                    putInt("usbPid", t.productId)
                    putString("name", t.name)
                    putString("driver", t.driverId)
                    remove("address")
                    remove("host")
                    remove("port")
                    remove("url")
                }
                is Target.Spp -> {
                    putBoolean("sim", false)
                    putString("kind", "ble")
                    putBoolean("spp", true)
                    putString("address", t.address)
                    putString("name", t.name)
                    putString("driver", t.driverId)
                    putString("configId", t.configId)
                    putString("configJson", t.configJson)
                    putString("configDisplayName", t.configDisplayName)
                    remove("host")
                    remove("port")
                    remove("url")
                }
                is Target.Lan -> {
                    putBoolean("sim", false)
                    putString("kind", "lan")
                    putBoolean("spp", false)
                    putString("host", t.host)
                    putInt("port", t.port)
                    putString("name", t.name)
                    putString("driver", t.driverId)
                    putString("url", t.url)
                    putString("configId", t.configId)
                    putString("configJson", t.configJson)
                    putString("configDisplayName", t.configDisplayName)
                    remove("address")
                    remove("bleProfileName")
                }
                Target.Simulator, is Target.DriverSimulator -> {
                    putBoolean("sim", true)
                    putString("simDriver", t.driverId)
                    remove("kind")
                    remove("host")
                    remove("port")
                    remove("url")
                }
                is Target.Audio -> {
                    putBoolean("sim", false)
                    putString("kind", "audio")
                    putBoolean("spp", false)
                    putInt("audioInputId", t.inputId)
                    putString("audioInputKey", t.inputKey)
                    putString("audioInputName", t.inputName)
                    putString("audioConfigId", t.configId)
                    putString("audioLabel", t.label)
                    remove("address")
                    remove("host")
                    remove("port")
                    remove("url")
                }
            }
        }
        when (t) {
            is Target.Ble -> graph.appScope.launch {
                runCatchingCancellable { graph.data.settings.rememberDevice(t.address, t.name, t.driverId) }
            }
            is Target.Spp -> graph.appScope.launch {
                runCatchingCancellable { graph.data.settings.rememberDevice(t.address, t.name, t.driverId) }
            }
            else -> Unit
        }
    }

    /**
     * Forgets the remembered detector (Detector → Forget): no target, no auto-resume. Disk IO: call off the main
     * thread. The settings' device memory and the CompanionDeviceManager association are cleared by the caller.
     */
    fun forgetTarget() {
        deviceStore().edit(commit = true) {
            for (key in listOf(
                "address", "name", "driver", "kind", "usbDeviceId", "usbVid", "usbPid", "simDriver", "host", "port", "url",
                "configId", "configJson", "configDisplayName", "bleProfileName",
                "audioInputId", "audioInputKey", "audioInputName", "audioConfigId", "audioLabel",
            )) remove(key)
            putBoolean("sim", false)
            putBoolean("spp", false)
            putBoolean("autoResume", false)
        }
    }

    /** Drops the simulator as the remembered target (the previous real detector, if any, is remembered again). */
    fun clearSimulatorTarget() {
        deviceStore().edit(commit = true) { putBoolean("sim", false) }
    }

    companion object {
        private const val TAG = "FieldTick"
        const val CHANNEL_LIVE = NotificationChannels.LIVE
        const val CHANNEL_ALARM = NotificationChannels.ALARM
        private const val RESTORE_BLOCKED_NOTIFICATION_ID = 0x5E57
    }
}

val Context.app: FieldTickApp get() = applicationContext as FieldTickApp
