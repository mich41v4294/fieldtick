package app.fieldtick

import app.fieldtick.prefs.KnownDetectorStore
import app.fieldtick.prefs.PrefsKnownDetectorStore
import app.fieldtick.prefs.detectorDisplayName
import app.fieldtick.engine.DeviceInfo
import app.fieldtick.data.FieldTickData
import app.fieldtick.audiopulse.android.AudioInputDevices
import app.fieldtick.audiopulse.android.AudioInputDriver
import app.fieldtick.audiopulse.android.AudioInputSettings
import app.fieldtick.audiopulse.android.AudioInputTransport
import app.fieldtick.audiopulse.android.AudioRecordPcmSource
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.DetectorStateException
import app.fieldtick.detector.atom.AtomDriver
import app.fieldtick.detector.bgeigie.BGeigieDriver
import app.fieldtick.detector.gqgmc.GqGmcDriver
import app.fieldtick.detector.kc761.Kc761Driver
import app.fieldtick.detector.linegeiger.LineGeigerDriver
import app.fieldtick.detector.lan.GenericJsonHttpDriver
import app.fieldtick.detector.lan.URadMonitorDriver
import app.fieldtick.detector.multigeiger.MultiGeigerDriver
import app.fieldtick.detector.opengamma.OpenGammaDriver
import app.fieldtick.detector.radiacode.RadiacodeDriver
import app.fieldtick.detector.radpro.RadProDriver
import app.fieldtick.detector.raysid.RaysidDriver
import app.fieldtick.detector.radiacode.SimulatorDriver
import app.fieldtick.detector.scinticore.ScintiCoreDriver
import app.fieldtick.detector.scinticore.ScintiCoreSimulatorDriver
import app.fieldtick.ui.connect.AudioConfigCodec
import app.fieldtick.detector.shproto.ShprotoDriver
import app.fieldtick.engine.EngineTexts
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyEngine
import app.fieldtick.engine.SurveyState
import app.fieldtick.engine.SystemSurveyClock
import app.fieldtick.engine.android.AndroidAlarmNotifier
import app.fieldtick.engine.android.AndroidAudioPort
import app.fieldtick.engine.android.AndroidLocationPort
import app.fieldtick.engine.android.FieldTickStore
import app.fieldtick.engine.android.PhoneBatteryMonitor
import app.fieldtick.engine.android.ResourceEngineTexts
import app.fieldtick.location.LocationTracker
import app.fieldtick.prefs.UiPrefsStore
import app.fieldtick.drive.DriveBackup
import app.fieldtick.drive.DriveBackupManager
import app.fieldtick.integrations.IntegrationHub
import app.fieldtick.session.DeviceSession
import app.fieldtick.usb.UsbDeviceMonitor
import app.fieldtick.lan.LanNetworkMonitor
import app.fieldtick.wear.WearBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import app.fieldtick.ui.map.MapFocus
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.withContext
import app.fieldtick.importer.DetectorConfigRegistry
import app.fieldtick.importer.IncomingImportUri
import app.fieldtick.model.AppSettings
import app.fieldtick.map.LidarLayerController
import app.fieldtick.map.MapLayerController
import app.fieldtick.map.MapLayerKind

/**
 * Process-wide singletons (a small service locator; no DI framework). Everything is lazy, so a process
 * started for a broadcast or a watch message only builds what it touches.
 *
 * ViewModels use exactly two things:
 * ```
 * val graph = (application as FieldTickApp).graph
 * val state: StateFlow<SurveyState> = graph.state          // render
 * val commands: SurveyCommands = graph.commands           // act
 * ```
 * plus `graph.data` (repositories) for history screens (sessions, finds, rocks, spectra, settings).
 */
open class AppGraph(private val app: FieldTickApp) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Room + DataStore + files. One instance per process. */
    open val data: FieldTickData by lazy { FieldTickData.get(app) }

    /** [data], created off the main thread (its first creation may apply a staged restore and touch files). */
    suspend fun dataAsync(): FieldTickData = withContext(Dispatchers.IO) { data }

    /** Persisted [AppSettings]; safe to collect from the main thread. */
    open val settings: Flow<AppSettings>
        get() = flow { emitAll(dataAsync().settings.settings) }
            // A broken data layer must not crash every screen: keep retrying with backoff. Never substitute
            // defaults here — an edit on top of them would overwrite the user's alarm ladder when storage recovers
            // (only the app frame falls back to a default theme, see ShellViewModel).
            .retryWhen { cause, attempt ->
                android.util.Log.w("FieldTick", "settings unavailable (attempt $attempt)", cause)
                kotlinx.coroutines.delay((500L * (attempt + 1)).coerceAtMost(5_000))
                true
            }

    /** Persists a settings edit. */
    open suspend fun updateSettings(transform: (AppSettings) -> AppSettings): AppSettings = dataAsync().settings.update(transform)

    /** App-shell preferences (onboarding, TTS engine, developer switches). One instance per process. */
    open val uiPrefs: UiPrefsStore by lazy { UiPrefsStore.get(app) }

    /** Google Drive backup (installed off the main thread in [FieldTickApp.onCreate]). */
    open val drive: DriveBackup by lazy { DriveBackupManager.get(app) }

    /**
     * Every detector driver the app knows, in priority order (first wins a tie between matchers). Adding a
     * detector = one line here (plus its module in settings.gradle.kts and app/build.gradle.kts).
     * Experimental drivers (placeholder protocols) appear in scans and as simulators only in developer mode.
     */
    val drivers: DriverRegistry by lazy { DriverRegistry(DRIVERS()) }

    /** What the last connected detector(s) support, for Settings while disconnected. */
    val knownDetectors: KnownDetectorStore by lazy { PrefsKnownDetectorStore(app) }

    /** The UI name of a connected detector (driver name + model). */
    fun detectorName(d: DeviceInfo): String =
        detectorDisplayName(drivers.byId(d.driverId)?.displayName, d.model)

    /** Mirrors the developer-mode switch (UiPrefs), for scan filtering. */
    @Volatile var developerMode: Boolean = false

    /** The drivers the user can pick right now (experimental ones only in developer mode). */
    fun visibleDrivers(): DriverRegistry = if (developerMode) drivers else drivers.withoutExperimental()

    /** Monitors USB attach/detach events, permissions, and GrapheneOS lock state. */
    val usbMonitor: UsbDeviceMonitor by lazy {
        UsbDeviceMonitor(
            context = app,
            onUsbStateChanged = { attached, blockedWhileLocked, device ->
                session.onUsbAttachChanged(attached = attached, blockedWhileLocked = blockedWhileLocked, device = device)
            },
            log = { session.log(it) },
        )
    }

    /** Audio input devices (USB-C adapter, headset jack, built-in mic) for WP-G. */
    val audioInputDevices: AudioInputDevices by lazy { AudioInputDevices(app) }

    /** Watches Wi-Fi/Ethernet loss and supplies sockets bound to the active LAN network. */
    val lanNetworkMonitor: LanNetworkMonitor by lazy {
        LanNetworkMonitor(app) { available ->
            appScope.launch { session.onNetworkStateChanged(available) }
        }
    }

    /** Audio adapter attach/detach events kick only the selected audio target. */
    val audioInputMonitor: Job by lazy {
        appScope.launch {
            audioInputDevices.changes().collect { devices ->
                session.onAudioInputDevicesChanged(devices)
            }
        }
    }

    val session: DeviceSession by lazy {
        val created = DeviceSession(
            app, appScope, drivers = drivers, usbMonitor = usbMonitor,
            lanSocketFactory = { lanNetworkMonitor.socketFactory },
            audioTransportFactory = { target ->
                val saved = target.configId?.let { id -> runCatching { dataAsync().detectorConfigs.get(id) }.getOrNull() }
                    ?: runCatching { dataAsync().detectorConfigs.get(AudioConfigCodec.DEFAULT_CONFIG_ID) }.getOrNull()
                val settings = saved?.let(AudioConfigCodec::fromCustomConfig) ?: AudioInputSettings(label = target.label)
                val device = audioInputDevices.device(target.inputId, target.inputKey)
                    ?: throw DetectorStateException("Selected audio input '${target.inputName}' is not connected")
                val source = AudioRecordPcmSource(app, settings.processing.mode, device)
                AudioInputTransport(source, settings)
            },
        )
        // Start production monitors only after the session exists; callbacks are dispatched to appScope.
        lanNetworkMonitor.start()
        audioInputMonitor
        created
    }

    /** Saves a settings snapshot, releases the detector for its vendor's app and compares on return. */
    val handOff: HandOffCoordinator by lazy { HandOffCoordinator(app, appScope) }
    val wear: WearBridge by lazy { WearBridge(app) }
    val location: LocationTracker by lazy { LocationTracker(app) }

    /** Ticks, speech and earbud buttons (also used by Settings to audition sounds and list TTS voices). */
    val audio: AndroidAudioPort by lazy { AndroidAudioPort(app, appScope) }

    /** User-visible engine texts (alarm notification / watch card …) in the app locale. */
    val engineTexts: EngineTexts by lazy { ResourceEngineTexts(app) }

    /** Local broadcast API and MQTT / Home Assistant integrations. */
    open val integrations: IntegrationHub by lazy { IntegrationHub(app, appScope, settings = settings) }

    val engine: SurveyEngine by lazy {
        SurveyEngine(
            device = session,
            store = FieldTickStore { dataAsync() },
            audio = audio,
            watch = wear,
            notifier = AndroidAlarmNotifier(app),
            location = AndroidLocationPort(location, appScope),
            phoneBattery = PhoneBatteryMonitor(app),
            clock = SystemSurveyClock,
            parentScope = appScope,
            texts = engineTexts,
            integrations = integrations,
        )
    }

    /** What the Map tab should focus next (navigate-to-find, detector, offline area); consumed by the Map. */
    val mapFocus = MutableStateFlow<MapFocus?>(null)

    /** Optional national LIDAR overlay, shared by the Map tab and offline-region planner. */
    val lidarLayer = LidarLayerController()

    /** Optional global raster layers, shared by the Map tab and offline-region planner. */
    val satelliteLayer = MapLayerController(MapLayerKind.SATELLITE)
    val terrainLayer = MapLayerController(MapLayerKind.TERRAIN)
    val touristLayer = MapLayerController(MapLayerKind.TOURIST)

    /** Extensible registry for custom detector configuration plugins (`fieldtick.detector-config` v1). */
    val detectorConfigRegistry: DetectorConfigRegistry by lazy {
        DetectorConfigRegistry()
    }

    /** Incoming share/open-with URIs held safely until onboarding completes and the Import Hub opens. */
    val pendingImportUris = MutableStateFlow<List<IncomingImportUri>>(emptyList())

    /** Detector settings JSON handed off from the Import Hub to the Detector screen restore-preview flow. */
    val pendingDetectorSettings = MutableStateFlow<Pair<String, String>?>(null)

    open val commands: SurveyCommands by lazy { SurveyController(app, engine) }

    open val state: StateFlow<SurveyState> get() = engine.state

    companion object {
        /**
         * The driver list (a function so tests and previews can build their own registry). Order breaks matcher
         * ties. Experimental drivers (ScintiCore; KC761, whose advertised name is a guess) are offered only in
         * developer mode ([visibleDrivers]).
         */
        val DRIVERS: () -> List<app.fieldtick.detector.DetectorDriver> = {
            listOf(
                RadiacodeDriver(), RaysidDriver(), AtomDriver(), BGeigieDriver(), MultiGeigerDriver(), Kc761Driver(),
                RadProDriver(), GqGmcDriver(), LineGeigerDriver(),
                URadMonitorDriver(), GenericJsonHttpDriver(), AudioInputDriver(),
                OpenGammaDriver(), ShprotoDriver(),
                ScintiCoreDriver(), SimulatorDriver(), ScintiCoreSimulatorDriver(),
            )
        }
    }
}
