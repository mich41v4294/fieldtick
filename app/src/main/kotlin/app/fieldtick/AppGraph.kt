package app.fieldtick

import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.ui.group.PrefsPastGroupRecords
import app.fieldtick.calibration.FileCalibrationStorage
import app.fieldtick.detector.calibration.CalibrationStore
import app.fieldtick.prefs.KnownDetectorStore
import app.fieldtick.prefs.PrefsKnownDetectorStore
import app.fieldtick.prefs.detectorDisplayName
import app.fieldtick.engine.DeviceInfo
import app.fieldtick.data.FieldTickData
import app.fieldtick.engine.android.BarometerSource
import app.fieldtick.audiopulse.FeedbackAction
import app.fieldtick.audiopulse.FeedbackRules
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.android.AudioInputDevices
import app.fieldtick.audiopulse.android.InputKind
import app.fieldtick.audiopulse.android.AudioInputDriver
import app.fieldtick.audiopulse.android.AudioInputSettings
import app.fieldtick.audiopulse.android.AudioInputTransport
import app.fieldtick.audiopulse.android.AudioRecordPcmSource
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.InstalledDrivers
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
import app.fieldtick.printing.BrotherLinks
import app.fieldtick.printing.BrotherPrintController
import app.fieldtick.printing.BrotherPrinterStore
import app.fieldtick.prefs.UiPrefsStore
import app.fieldtick.car.AppCarEnginePort
import app.fieldtick.carapp.androidAutoAlertSink
import app.fieldtick.carapp.androidAutoConnection
import app.fieldtick.car.CarSessionHub
import app.fieldtick.car.CarSuggestionMonitor
import app.fieldtick.car.CarSurveyController
import app.fieldtick.drive.DriveBackup
import app.fieldtick.integrations.IntegrationHub
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.Target.Audio as AudioTarget
import app.fieldtick.usb.UsbDeviceMonitor
import app.fieldtick.lan.LanNetworkMonitor
import app.fieldtick.wear.WearBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import app.fieldtick.model.DoseRateUnit
import kotlinx.coroutines.launch
import app.fieldtick.voice.VoiceControls
import app.fieldtick.voice.VoiceNoteController
import kotlinx.coroutines.flow.Flow
import app.fieldtick.group.GroupRepository
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.port.GroupSettingsPort
import app.fieldtick.groupui.port.GroupUiRepository
import app.fieldtick.groupui.port.LeaderboardSource
import app.fieldtick.ui.group.CoreLeaderboardSource
import app.fieldtick.groupui.port.UnavailableGroupUiRepository
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.GroupMapState
import app.fieldtick.ui.group.CoreGroupUiRepository
import app.fieldtick.ui.records.CoreGroupShareSource
import app.fieldtick.ui.records.GroupShareSource
import app.fieldtick.ui.group.GroupNotificationText
import app.fieldtick.ui.group.GroupNotifier
import app.fieldtick.ui.group.GroupRuntime
import app.fieldtick.ui.group.GroupFeedSink
import app.fieldtick.data.group.createGroupStore
import app.fieldtick.data.storage.FileStore
import app.fieldtick.importer.trip.TripPhotoProcessor
import app.fieldtick.ui.group.GroupBlobApi
import app.fieldtick.ui.group.CoreGroupBlobs
import app.fieldtick.ui.group.GroupFindSync
import app.fieldtick.ui.map.PrefsProposalMemory
import app.fieldtick.ui.group.GroupPowerPort
import app.fieldtick.ui.group.CoreGroupPower
import app.fieldtick.ui.group.NoGroupPower
import app.fieldtick.ui.group.GroupPhotoSender
import app.fieldtick.ui.group.GroupThumbnailer
import app.fieldtick.ui.group.NoGroupBlobs
import app.fieldtick.ui.group.CompositeIntegrationSink
import app.fieldtick.ui.group.UiPrefsGroupSettings
import app.fieldtick.ui.group.mapState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
import app.fieldtick.map.LatLon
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

    /** Brother label printers the user set up (Settings › Printers); kept on the phone only, never backed up or exported. */
    val printerStore: BrotherPrinterStore by lazy { BrotherPrinterStore(app) }

    /** Opens links to printers (raw TCP 9100 / Bluetooth SPP) after the permission checks. */
    val printerLinks: BrotherLinks by lazy { BrotherLinks(app) }

    /** Prints sample labels on Brother printers and remembers the label sheet's choices (see `LocalLabelPrint`). */
    val labelPrint: BrotherPrintController by lazy {
        BrotherPrintController(printerStore, printerLinks, uiPrefs, appScope, openPrintersHandler = { openPrintersHandler })
    }

    /** Set by the navigation host while it is on screen: "Add a printer" in the label sheet opens Settings › Printers. */
    @Volatile var openPrintersHandler: (() -> Unit)? = null

    /** Group mode choices (display name, what is shared, transports), kept in [uiPrefs] (never backed up). */
    open val groupSettings: GroupSettingsPort by lazy { UiPrefsGroupSettings(uiPrefs) }

    /**
     * Group mode as the UI sees it. HOOK: bound to "not ready" until `:core:group`'s repository exists; the adapter
     * (core repository -> [GroupUiRepository]) replaces this one line, nothing else.
     */
    open val groupUi: GroupUiRepository by lazy {
        groupCore?.let { core ->
            CoreGroupUiRepository(core, appScope, transports = groupTransportStatus, currentSessionUuid = { engine.state.value.recording.sessionId?.let { id -> dataAsync().sessions.getSession(id)?.uuid } }, dial = groupRuntime::manualConnect, blobs = groupBlobs,
                onGroupGone = { PrefsProposalMemory.wipeDeclinedDetails(app) },
                past = PrefsPastGroupRecords(app),
                deleteGroupData = groupRuntime::deleteGroupData, stored = groupRuntime::stored,
                archivedGroups = groupRuntime.archivedGroups,
                // Newest first: the first session of each outing is the one "Open my survey record" opens.
                outingSessions = kotlinx.coroutines.flow.flow { emitAll(dataAsync().sessions.observeGroupSessions()) }
                    .map { list -> list.mapNotNull { s -> s.groupOutingId?.let { it to s.id } }.distinctBy { it.first }.toMap() })
        } ?: UnavailableGroupUiRepository
    }

    /**
     * HOOK (group-core / integrator): the engine-backed `:core:group` repository, once its implementation and its
     * `GroupHost` (attached to the survey service) exist. Null keeps every group screen on the "not ready" state.
     */
    open val groupCore: GroupRepository? by lazy {
        runCatching { groupRuntime.engine as GroupRepository }
            .onFailure { android.util.Log.w("FieldTick", "group mode unavailable", it) }.getOrNull()
    }

    /** The real group engine, its transports and their lifecycle (see [GroupRuntime]). */
    open val groupRuntime: GroupRuntime by lazy {
        GroupRuntime(app, appScope, { data }, uiPrefs, currentSessionId = engine.state.map { it.recording.sessionId }.distinctUntilChanged(), photos = { groupPhotoSender })
    }

    /** HOOK: what the transports report (Nearby needs Play services; LAN needs a network). Empty until they are wired. */
    open val groupTransportStatus: Flow<List<TransportStatusUi>> by lazy { runCatching { groupRuntime.transportStatus }.getOrDefault(flowOf(emptyList())) }

    /** Other members' tracks and finds of a group outing for exports and sharing; every public destination goes through its consent rules. */
    /** The photo side of group mode (thumbnails and full photos); [NoGroupBlobs] until the core blob API is wired. */
    open val groupBlobs: GroupBlobApi by lazy { groupCore?.let { CoreGroupBlobs({ groupCore }, { createGroupStore(app, data.database) }) } ?: NoGroupBlobs }

    /** Outing and group leaderboards: stored archives (part of the backup) plus live data while group mode runs. */
    open val leaderboards: LeaderboardSource by lazy {
        CoreLeaderboardSource({ groupCore }, { createGroupStore(app, data.database) }, { dataAsync() })
    }

    /** Makes the small photo copies that travel with a shared find. */
    val groupPhotoSender: GroupPhotoSender by lazy {
        GroupPhotoSender(
            blobs = { groupBlobs }, photoFile = { name -> data.files.photoFile(name).takeIf { FileStore.isSafeName(name) } },
            thumbnailer = GroupThumbnailer { file, edge, quality -> TripPhotoProcessor.prepare(file, edge, quality) },
            outing = { groupCore?.activeOuting?.value?.takeIf { it.participating }?.id },
        )
    }

    /** Group mode counters for the developer panel (Diagnostics, developer mode only). */
    open val groupPower: GroupPowerPort by lazy { groupCore?.let { CoreGroupPower { groupCore } } ?: NoGroupPower }

    /** Feeds the survey into group mode; holds the first send of a new find (quick capture, map) until [GroupFeedSink.release]. */
    val groupFeedSink: GroupFeedSink by lazy { GroupFeedSink({ groupCore as? app.fieldtick.group.GroupFeed }, { data }, appScope, groupPhotoSender) }

    /** Forwards find edits/deletes made in Records and the find detail to the group. */
    open val groupFindSync: GroupFindSync by lazy {
        GroupFindSync(
            { groupCore as? app.fieldtick.group.GroupFeed }, { id -> data.finds.get(id) }, appScope, photos = groupPhotoSender, outing = { groupOutingWindow() },
            held = { groupFeedSink.isHeld(it) }, endHold = { groupFeedSink.drop(it) },
        )
    }
    /** The running outing for the bulk-share confirmation: its start and the uuids of my finds already shared with it. */
    private suspend fun groupOutingWindow(): GroupFindSync.OutingWindow? {
        val core = groupCore ?: return null
        val o = core.activeOuting.value?.takeIf { it.participating } ?: return null
        val g = core.groups.value.firstOrNull { it.group.id == o.group }
        val me = g?.group?.me
        val snap = kotlinx.coroutines.withTimeoutOrNull(3_000) { core.outing(o.id).first() }
        val mine = snap?.finds.orEmpty().filter { it.member == me && !it.deleted }.map { it.findUuid }.toSet()
        // the start is on the starter's clock: the core's 2-minute slack expects the starter's measured offset to be taken off
        val ahead = if (o.startedBy == me) 0L else g?.members?.firstOrNull { it.id == o.startedBy }?.clockOffsetMs ?: 0L
        return GroupFindSync.OutingWindow(o.startMs, mine, ahead)
    }

    open val groupShare: GroupShareSource by lazy { CoreGroupShareSource(core = { groupCore }) }

    /** Friends on the map: positions, tracks, finds, alarms of the running outing (empty without a group core). */
    open val groupMap: Flow<GroupMapState> by lazy {
        val scale = DoseColorScale(backgroundMicroSvH = 0.11)
        groupCore?.let { core -> core.mapState({ System.currentTimeMillis() }, { v -> scale.heatColorArgb(v) }) }
            ?: flowOf(GroupMapState.EMPTY)
    }

    /** The "Group X: 3 of 4 nearby" line of the survey notification; null without a running outing. */
    val groupNotificationLine: StateFlow<String?> by lazy {
        groupUi.liveStrip.map { it?.let { s -> GroupNotificationText.line(app, s) } }
            .stateIn(appScope, SharingStarted.Eagerly, null)
    }

    /** A friend's find (uuid) whose callout the map should open, set by a group-find notification and consumed by the map. */
    val pendingGroupFind = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /** Notifications of group mode; started once at app start when a group core exists. */
    val groupNotifier: GroupNotifier? by lazy {
        groupCore?.let { core ->
            // Friends' finds are announced in the user's own dose-rate unit.
            val unit = java.util.concurrent.atomic.AtomicReference(DoseRateUnit.MICRO_SV_H)
            appScope.launch { runCatchingCancellable { settings.collect { unit.set(it.display.doseRateUnit) } } }
            GroupNotifier(app, core, groupSettings, wear) { unit.get() }
        }
    }

    /** Google Drive backup (installed off the main thread in [FieldTickApp.onCreate]); null in builds without Drive sync. */
    open val drive: DriveBackup? by lazy { DriveSupport.backup(app) }

    /**
     * Every detector driver the app knows, in priority order (first wins a tie between matchers). Adding a
     * detector = one line here (plus its module in settings.gradle.kts and app/build.gradle.kts).
     * Experimental drivers are offered (with an "Experimental" label) unless the user switched experimental
     * detectors off; simulators only in developer mode.
     */
    val drivers: DriverRegistry by lazy { DriverRegistry(DRIVERS()).also { InstalledDrivers.install(it) } }

    init {
        // Code that holds only a stored driver id (session history, integration payloads) reads driver metadata from here.
        drivers
    }

    /** What the last connected detector(s) support, for Settings while disconnected. */
    val knownDetectors: KnownDetectorStore by lazy { PrefsKnownDetectorStore(app) }

    /** The UI name of a connected detector (driver name + model). */
    fun detectorName(d: DeviceInfo): String =
        detectorDisplayName(drivers.byId(d.driverId)?.displayName, d.model)

    /** Mirrors the developer-mode switch (UiPrefs): simulators and debug tools, not experimental detectors. */
    @Volatile var developerMode: Boolean = false

    /** Mirrors the "Experimental detectors" switch (UiPrefs, on by default). */
    @Volatile var experimentalDetectors: Boolean = true

    /** The drivers the user can pick right now; see [visibleTo]. */
    fun visibleDrivers(): DriverRegistry = drivers.visibleTo(experimentalDetectors, developerMode)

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

    /** Processing mode of the audio-input target in use (set when its transport is built); null = not known yet. */
    @Volatile private var activeAudioInputMode: app.fieldtick.audiopulse.InputMode? = null

    /** The session if it has been built (crash records read its log without building it in a crashing process). */
    @Volatile var sessionIfCreated: DeviceSession? = null
        private set

    val session: DeviceSession by lazy {
        val created = DeviceSession(
            app, appScope, drivers = drivers, usbMonitor = usbMonitor,
            lanSocketFactory = { lanNetworkMonitor.socketFactory },
            audioTransportFactory = { target ->
                val saved = target.configId?.let { id -> runCatchingCancellable { dataAsync().detectorConfigs.get(id) }.getOrNull() }
                    ?: runCatchingCancellable { dataAsync().detectorConfigs.get(AudioConfigCodec.DEFAULT_CONFIG_ID) }.getOrNull()
                val settings = saved?.let(AudioConfigCodec::fromCustomConfig) ?: AudioInputSettings(label = target.label)
                activeAudioInputMode = settings.processing.mode
                val device = audioInputDevices.device(target.inputId, target.inputKey)
                    ?: throw DetectorStateException("Selected audio input '${target.inputName}' is not connected")
                val source = AudioRecordPcmSource(app, settings.processing.mode, device)
                AudioInputTransport(source, settings)
            },
        )
        // Start production monitors only after the session exists; callbacks are dispatched to appScope.
        lanNetworkMonitor.start()
        audioInputMonitor
        sessionIfCreated = created
        created
    }

    /** Saves a settings snapshot, releases the detector for its vendor's app and compares on return. */
    val handOff: HandOffCoordinator by lazy { HandOffCoordinator(app, appScope) }
    val wear: WearBridge by lazy { WearBridge(app) }

    val location: LocationTracker by lazy { LocationTracker(app) }

    /** Ticks, speech and earbud buttons (also used by Settings to audition sounds and list TTS voices). */
    val audio: AndroidAudioPort by lazy {
        AndroidAudioPort(app, appScope).also { port ->
            // Never let our ticks feed the audio-pulse input (acoustic pickup of the phone speaker).
            port.tickFeedbackRisk = {
                // Imported names: inside this class `app` is the FieldTickApp property, so a fully
                // qualified `app.fieldtick…` would resolve against it.
                val target = session.state.value.target as? AudioTarget
                target != null &&
                    FeedbackRules.decide(
                        activeAudioInputMode ?: InputMode.ACOUSTIC,
                        audioInputDevices.tickRoute(),
                        target.inputKey == InputKind.BUILT_IN_MIC.key,
                    ) == FeedbackAction.MUTE_TICKS
            }
        }
    }

    /**
     * Voice notes on finds: one recorder and player for the whole process, so a take survives screen changes. While one
     * runs, ticks and routine speech are held back; recording is refused while an audio-input detector uses the microphone.
     */
    open val voiceNotes: VoiceControls by lazy {
        VoiceNoteController(
            app = app,
            scope = appScope,
            data = { dataAsync() },
            setHold = { audio.setVoiceNoteHold(it) },
            microphoneBusy = session.state.map { it.target is AudioTarget }.distinctUntilChanged(),
            busyNow = { session.state.value.target is AudioTarget },
        )
    }

    /** User-visible engine texts (alarm notification / watch card …) in the app locale. */
    val engineTexts: EngineTexts by lazy {
        // Alarm texts follow the user's dose-rate unit (same as the in-app banner); kept fresh from the settings flow.
        appScope.launch { runCatchingCancellable { settings.collect { alarmDoseRateUnit = it.display.doseRateUnit } } }
        ResourceEngineTexts(app) { alarmDoseRateUnit }
    }

    @Volatile private var alarmDoseRateUnit: DoseRateUnit = DoseRateUnit.MICRO_SV_H

    /** Local broadcast API and MQTT / Home Assistant integrations. */
    open val integrations: IntegrationHub by lazy { IntegrationHub(app, appScope, settings = settings) }

    /** The user's in-app energy calibrations per detector (Spectrum › Calibrate energy); read by the engine on every spectrum read. */
    val calibrationStore: CalibrationStore by lazy {
        val storage = FileCalibrationStorage(java.io.File(app.filesDir, "energy-calibration.json"))
        CalibrationStore(storage).also { if (it.loadFailed) storage.setAside() }
    }

    val engine: SurveyEngine by lazy {
        SurveyEngine(
            device = session,
            store = FieldTickStore({ dataAsync() }, BarometerSource(app), inGroupOuting = { groupCore?.activeOuting?.value?.participating == true && uiPrefs.current().groupAutoShareFinds }, findDeleted = { groupFindSync.deleted(it) }),
            audio = audio,
            watch = wear,
            notifier = AndroidAlarmNotifier(app),
            location = AndroidLocationPort(location, appScope),
            phoneBattery = PhoneBatteryMonitor(app),
            clock = SystemSurveyClock,
            parentScope = appScope,
            texts = engineTexts,
            spectrumCalibration = calibrationStore,
            integrations = CompositeIntegrationSink(listOfNotNull(integrations, androidAutoAlertSink(), groupFeedSink)),
        )
    }

    /** Latest positions of moving navigation targets (group members) by id; the Map keeps the open navigation to them current. */
    val navLiveTargets = MutableStateFlow<Map<String, LatLon>>(emptyMap())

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

    /**
     * The car survey session (docs/design/CAR_MODE.md): one per process, used by the phone's car screen and by the
     * Android Auto screens. Built on first use; it never starts anything by itself.
     */
    open val carSession: CarSessionHub by lazy {
        CarSurveyController(
            AppCarEnginePort(
                state = engine.state, commands = commands, data = { dataAsync() }, uiPrefs = uiPrefs,
                speakGuidance = { audio.speakGuidance(it) }, scope = appScope,
            ),
            appScope,
        )
    }

    /** The "Open car mode?" question of the Live screen (docs/design/CAR_MODE.md); only built when the Live screen asks. */
    val carSuggestion: CarSuggestionMonitor by lazy {
        CarSuggestionMonitor(
            state = engine.state, uiPrefs = uiPrefs, scope = appScope,
            carConnection = androidAutoConnection(app),
            uiModeCar = { CarSuggestionMonitor.inCarUiMode(app) },
        )
    }

    open val state: StateFlow<SurveyState> get() = engine.state

    companion object {
        /**
         * The driver list (a function so tests and previews can build their own registry). Order breaks matcher
         * ties. Experimental drivers (KC761, whose advertised name is a guess; Open Gamma; Shproto) are offered
         * while experimental detectors are enabled ([visibleDrivers]).
         */
        val DRIVERS: () -> List<app.fieldtick.detector.DetectorDriver> = {
            listOf(
                RadiacodeDriver(), RaysidDriver(), AtomDriver(), BGeigieDriver(), MultiGeigerDriver(), Kc761Driver(),
                RadProDriver(), GqGmcDriver(), LineGeigerDriver(),
                URadMonitorDriver(), GenericJsonHttpDriver(), AudioInputDriver(),
                OpenGammaDriver(), ShprotoDriver(),
                ScintiCoreDriver(),
                SimulatorDriver { app.fieldtick.protocol.sim.SimulatedRadiacode(app.fieldtick.protocol.sim.Scenarios.appSimulator()) },
                ScintiCoreSimulatorDriver(),
            )
        }
    }
}
