package app.fieldtick.ui.records

import android.content.ActivityNotFoundException
import android.content.Context
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.model.AppSettings
import app.fieldtick.sessions.card.FindCardSharing
import app.fieldtick.sessions.ui.ExportSheet
import app.fieldtick.sessions.ui.FindDetailActions
import app.fieldtick.sessions.ui.FindDetailScreen
import app.fieldtick.sessions.ui.FindsActions
import app.fieldtick.sessions.ui.FindsScreen
import app.fieldtick.sessions.ui.RockRankingActions
import app.fieldtick.sessions.ui.RockRankingScreen
import app.fieldtick.sessions.ui.RecordsTab
import app.fieldtick.sessions.ui.SessionDetailActions
import app.fieldtick.sessions.ui.SessionDetailScreen
import app.fieldtick.sessions.ui.SessionsActions
import app.fieldtick.sessions.ui.SessionsScreen
import app.fieldtick.sessions.ui.TripShareSheet
import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.IsotopeHint
import app.fieldtick.signal.spectrum.SourceHint
import app.fieldtick.spectrum.SpectrumActions
import app.fieldtick.spectrum.SpectrumListActions
import app.fieldtick.spectrum.SpectrumListScreen
import app.fieldtick.spectrum.SpectrumScreen
import app.fieldtick.voice.MicrophoneMessage
import app.fieldtick.voice.openMicrophoneSettings
import app.fieldtick.voice.rememberMicrophoneGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/*
 * Routes of the records area (sessions, finds, rock ranking, spectra). The navigation shell calls these;
 * each one owns its ViewModel (keyed by id), executes effects (share / save / browser) with the Activity,
 * and overlays a snackbar host. Signatures are a contract with the shell — do not change them.
 */

// =================================================================================================
// Records destination (Sessions / Rocks / Finds peer tabs)
// =================================================================================================

/** The sessions list's title of an unnamed session ("Walk Wed 23 Dec", localized), for export file names. */
@Composable
private fun untitledSessionTitle(): (Long) -> String {
    val pattern = stringResource(app.fieldtick.sessions.R.string.st_session_fallback)
    val locale = LocalConfiguration.current.locales.get(0) ?: Locale.ROOT
    return remember(pattern, locale) {
        { ms -> String.format(locale, pattern, app.fieldtick.sessions.format.SessionFormat.shortDay(ms, locale, java.time.ZoneId.systemDefault())) }
    }
}

/**
 * The Records bottom-bar destination: one Material 3 tab row (Sessions / Rocks / Finds) over one stack.
 * [tab] and [onTabSelected] live in the navigator, so the selected peer tab survives detail pushes,
 * bottom-tab switches and process death; detail back lands on it. Each tab keeps its own ViewModel
 * (keyed below), so switching tabs preserves its state.
 */
@Composable
fun RecordsRoute(
    tab: RecordsTab,
    onTabSelected: (RecordsTab) -> Unit,
    onOpenSession: (Long) -> Unit,
    onOpenFind: (Long) -> Unit,
    onOpenRockHelp: () -> Unit = {},
    onOpenRockWizard: () -> Unit = {},
    onScanLabel: () -> Unit = {},
    onOpenDoseLog: () -> Unit = {},
) {
    when (tab) {
        RecordsTab.SESSIONS -> SessionsRoute(onOpenSession = onOpenSession, onTabSelected = onTabSelected, onOpenDoseLog = onOpenDoseLog)
        RecordsTab.ROCKS -> RockRankingRoute(
            onOpenFind = onOpenFind,
            onTabSelected = onTabSelected,
            onOpenRockWizard = onOpenRockWizard,
            onOpenRockHelp = onOpenRockHelp,
        )
        RecordsTab.FINDS -> FindsRoute(onOpenFind = onOpenFind, onOpenRockHelp = onOpenRockHelp, onTabSelected = onTabSelected, onScanLabel = onScanLabel)
    }
}

@Composable
internal fun SessionsRoute(onOpenSession: (Long) -> Unit, onTabSelected: (RecordsTab) -> Unit, onOpenDoseLog: () -> Unit = {}) {
    val deps = rememberRecordsDeps()
    val context = LocalContext.current
    val appVersion = remember(context) { TripSharePrefs.appVersion(context) }
    val untitled = untitledSessionTitle()
    val vm = viewModel(key = "records-sessions-${LocalConfiguration.current.locales.toLanguageTags()}") {
        SessionsViewModel(deps.store, deps.files, deps.appScope, deps.dispatchers, untitled = untitled, appVersion = appVersion, groupRecords = deps.groupRecords)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val exportFor by vm.exportFor.collectAsStateWithLifecycle()
    val exporting by vm.exporting.collectAsStateWithLifecycle()
    val tripFor by vm.tripFor.collectAsStateWithLifecycle()
    val shareSettings by deps.store.settings.collectAsStateWithLifecycle(AppSettings())
    val snackbar = remember { SnackbarHostState() }
    val open by rememberUpdatedState(onOpenSession)
    val tabs by rememberUpdatedState(onTabSelected)
    val doseLog by rememberUpdatedState(onOpenDoseLog)
    val actions = remember(vm) {
        object : SessionsActions by vm {
            override fun onOpenDoseLog() = doseLog()
            override fun onOpen(id: Long) = open(id)
            override fun onTabSelected(tab: RecordsTab) = tabs(tab)
        }
    }
    RecordsHost(deps, snackbar) {
        SessionsScreen(state, actions)
    }
    if (exportFor != null) {
        val id = exportFor
        ExportSheet(
            hasTrack = true, exporting = exporting, onExport = { f, t, trim -> vm.export(f, t, trim) }, onDismiss = vm::dismissExport,
            onShareTrip = vm::openTripFromExport,
            trimDefault = remember { trimDefaultOf(shareSettings) },
            trimWalks = remember(id) { { vm.trimWalks(listOfNotNull(id)) } },
            trimMap = trimMapSlot(shareSettings),
        )
    }
    tripFor?.let { ids ->
        val picked = state.items.filter { it.id in ids }
        val locale = LocalConfiguration.current.locales.get(0) ?: Locale.ROOT
        val defaultTitle = when {
            picked.size == 1 -> picked.first().let { it.name.trim().ifEmpty { untitled(it.startWallMs) } }
            picked.isEmpty() -> ""
            else -> stringResource(
                app.fieldtick.sessions.R.string.st_trip_default_title,
                app.fieldtick.sessions.format.SessionFormat.shortDay(picked.minOf { it.startWallMs }, locale, java.time.ZoneId.systemDefault()),
            )
        }
        TripShareSheet(
            sessionCount = ids.size,
            defaultTitle = defaultTitle,
            initialAuthor = remember(context) { TripSharePrefs.author(context) },
            defaultBlurMeters = shareSettings.sharing.blurMeters.coerceAtLeast(0),
            onConfirm = { options -> TripSharePrefs.saveAuthor(context, options.author); vm.shareTrip(ids, options) },
            onDismiss = vm::dismissTrip,
            groupPeople = picked.mapNotNull { it.group?.people }.maxOrNull() ?: 0,
            trimDefault = remember { trimDefaultOf(shareSettings) },
            trimWalks = remember(ids) { { vm.trimWalks(ids) } },
            trimMap = trimMapSlot(shareSettings),
        )
    }
    RecordsEffects(vm.effects, snackbar, deps.files, onBack = {})
}

@Composable
fun SessionDetailRoute(
    sessionId: Long,
    onBack: () -> Unit,
    onOpenFind: (Long) -> Unit,
    onShowCommunityNearby: ((Double, Double) -> Unit)? = null,
    onOpenGroupLeaderboard: ((outingId: String) -> Unit)? = null,
    /** Opens a saved spectrum (a stretch of the walk saved from its spectrogram). */
    onOpenSpectrum: (Long) -> Unit = {},
) {
    val deps = rememberRecordsDeps()
    val context = LocalContext.current
    val appVersion = remember(context) { TripSharePrefs.appVersion(context) }
    val untitled = untitledSessionTitle()
    val vm = viewModel(key = "records-session-$sessionId-${LocalConfiguration.current.locales.toLanguageTags()}") {
        SessionDetailViewModel(sessionId, deps.store, deps.files, deps.appScope, deps.dispatchers, untitled = untitled, appVersion = appVersion, groupShare = deps.groupShare, groupRecords = deps.groupRecords)
    }
    val baseState by vm.state.collectAsStateWithLifecycle()
    // Who a share of this session's group outing includes (members who have not allowed public sharing are left out).
    val groupShare by produceState<app.fieldtick.sessions.model.GroupShareUi?>(null, sessionId) {
        deps.store.observeSession(sessionId).map { it?.groupOutingId }.distinctUntilChanged().collectLatest { outing ->
            value = outing?.let { deps.groupShare.snapshot(it) }?.let(GroupShare::ui)
        }
    }
    val state = remember(baseState, groupShare) { baseState.copy(groupShare = groupShare) }
    val map by vm.map.collectAsStateWithLifecycle()
    val settings by deps.store.settings.collectAsStateWithLifecycle(AppSettings())
    val settingsNow by rememberUpdatedState(settings)
    val snackbar = remember { SnackbarHostState() }
    val back by rememberUpdatedState(onBack)
    val openFind by rememberUpdatedState(onOpenFind)
    val openBoard by rememberUpdatedState(onOpenGroupLeaderboard)
    val shareLocation by rememberUpdatedState(app.fieldtick.ui.location.LocalShareLocation.current)
    val sessionPrivate by rememberUpdatedState(state.header?.isPrivate ?: true)
    val openSpectrum by rememberUpdatedState(onOpenSpectrum)
    val stretchScope = rememberCoroutineScope()
    val resourcesNow by rememberUpdatedState(androidx.compose.ui.platform.LocalResources.current)
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val localeNow by rememberUpdatedState(locale)
    val actions = remember(vm) {
        object : SessionDetailActions by vm {
            override fun onOpenStretchSpectrum(fromMs: Long, toMs: Long) {
                stretchScope.launch {
                    val zone = java.time.ZoneId.systemDefault()
                    val title = app.fieldtick.sessions.format.SessionFormat.timeRange(fromMs, toMs, localeNow, zone)
                    val id = vm.saveStretchSpectrum(fromMs, toMs, resourcesNow.getString(R.string.rec_stretch_spectrum_name, title))
                    if (id != null) openSpectrum(id)
                }
            }
            override fun onBack() = back()
            override fun onOpenFind(id: Long) = openFind(id)
            override fun onOpenGroupLeaderboard(outingId: String) { openBoard?.invoke(outingId) }
            override fun onShareLocation(lat: Double, lon: Double, name: String) {
                // The start of a walk is often home: a private session asks exact or approximate.
                val privacy = if (sessionPrivate) app.fieldtick.ui.location.LocationPrivacy.FIND_PRIVATE else app.fieldtick.ui.location.LocationPrivacy.FIND_PUBLIC
                shareLocation(app.fieldtick.ui.location.ShareLocationRequest(lat, lon, name, privacy))
            }
            override fun savedTripAuthor(): String = TripSharePrefs.author(context)
            override fun savedTripBlurMeters(): Int = settingsNow.sharing.blurMeters.coerceAtLeast(0)
            override fun savedTrim(): app.fieldtick.export.TrimSpec = trimDefaultOf(settingsNow)
            override fun onShareTrip(options: app.fieldtick.sessions.model.TripShareOptions) {
                TripSharePrefs.saveAuthor(context, options.author)
                vm.onShareTrip(options)
            }
        }
    }
    val mapDescription = stringResource(R.string.rec_map_session_cd)
    RecordsHost(deps, snackbar) {
        SessionDetailScreen(
            state = state,
            actions = actions,
            trimMapSlot = trimMapSlot(settings),
            mapSlot = if (state.hasTrack && app.fieldtick.sessions.model.trackHasExtent(map.track.map { it.lat to it.lon })) {
                { m ->
                    val c = app.fieldtick.map.GeoBounds.of(map.track.map { app.fieldtick.map.LatLon(it.lat, it.lon) })?.center
                    app.fieldtick.ui.map.WithCommunityNearby(
                        c?.lat, c?.lon, onShowCommunityNearby, m, chipAlignment = Alignment.TopStart,
                    ) { pm ->
                        RecordsMapPreview(
                            settings.map.style, map.track, map.heat, map.finds, map.colorScale, mapDescription, pm,
                            interactive = true, doseUnit = settings.display.doseRateUnit, friendTracks = map.friendTracks,
                        )
                    }
                }
            } else {
                null
            },
        )
    }
    RecordsEffects(vm.effects, snackbar, deps.files, onBack = onBack)
}

// =================================================================================================
// Records detail (pushed on the Records stack)
// =================================================================================================

@Composable
fun FindsRoute(onOpenFind: (Long) -> Unit, onOpenRockHelp: () -> Unit = {}, onTabSelected: (RecordsTab) -> Unit = {}, onScanLabel: () -> Unit = {}) {
    val deps = rememberRecordsDeps()
    val context = LocalContext.current
    val appVersion = remember(context) { TripSharePrefs.appVersion(context) }
    val untitled = untitledSessionTitle()
    val vm = viewModel(key = "records-finds") {
        FindsViewModel(deps.store, deps.files, deps.prefs, deps.appScope, deps.dispatchers, untitled = untitled, appVersion = appVersion)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val tripFor by vm.tripFor.collectAsStateWithLifecycle()
    val shareSettings by deps.store.settings.collectAsStateWithLifecycle(AppSettings())
    val snackbar = remember { SnackbarHostState() }
    val open by rememberUpdatedState(onOpenFind)
    val rockHelp by rememberUpdatedState(onOpenRockHelp)
    val tabs by rememberUpdatedState(onTabSelected)
    val scanLabel by rememberUpdatedState(onScanLabel)
    val actions = remember(vm) {
        object : FindsActions by vm {
            override fun onScanLabel() = scanLabel()
            override fun onOpen(id: Long) = open(id)
            override fun onOpenRockHelp() = rockHelp()
            override fun onTabSelected(tab: RecordsTab) = tabs(tab)
        }
    }
    RecordsHost(deps, snackbar) {
        FindsScreen(state, actions)
    }
    tripFor?.let { ids ->
        val locale = LocalConfiguration.current.locales.get(0) ?: Locale.ROOT
        val first = state.finds.filter { it.sessionId in ids }.minOfOrNull { it.wallMs }
        TripShareSheet(
            sessionCount = ids.size,
            defaultTitle = first?.let {
                stringResource(
                    app.fieldtick.sessions.R.string.st_trip_default_title,
                    app.fieldtick.sessions.format.SessionFormat.shortDay(it, locale, java.time.ZoneId.systemDefault()),
                )
            } ?: "",
            initialAuthor = remember(context) { TripSharePrefs.author(context) },
            defaultBlurMeters = shareSettings.sharing.blurMeters.coerceAtLeast(0),
            onConfirm = { options -> TripSharePrefs.saveAuthor(context, options.author); vm.shareTrip(ids, options) },
            onDismiss = vm::dismissTrip,
            trimDefault = remember { trimDefaultOf(shareSettings) },
            trimWalks = remember(ids) { { vm.trimWalks(ids) } },
            trimMap = trimMapSlot(shareSettings),
        )
    }
    RecordsEffects(vm.effects, snackbar, deps.files, onBack = {})
}

@Composable
fun FindDetailRoute(
    findId: Long,
    onBack: () -> Unit,
    onOpenSession: (Long) -> Unit,
    onOpenSpectrum: (Long) -> Unit,
    onNavigateTo: (lat: Double, lon: Double, name: String) -> Unit,
    onShowCommunityNearby: ((Double, Double) -> Unit)? = null,
    onStartRockMeasurement: () -> Unit = {},
) {
    val deps = rememberRecordsDeps()
    val appContext = LocalContext.current.applicationContext
    val vm = viewModel(key = "records-find-$findId") {
        FindDetailViewModel(
            findId, deps.store, deps.files, deps.appScope, deps.dispatchers,
            renderCard = { FindCardSharing.render(it, deps.contentResolver) },
            hintText = { hintText(appContext, it) },
            voice = deps.voice,
            groupShare = deps.groupShare,
        )
    }
    val baseState by vm.state.collectAsStateWithLifecycle()
    // A find kept from a friend: public destinations need that friend's consent.
    val findGroupShare by produceState<app.fieldtick.sessions.model.FindGroupShareUi?>(null, findId) {
        deps.store.observeFind(findId).map { Triple(it?.find?.originTripUuid, it?.find?.originLabel, it?.find?.uuid) }.distinctUntilChanged().collectLatest { (key, label, uuid) ->
            value = GroupShare.findNotice(deps.groupShare, key, label, uuid)
        }
    }
    val state = remember(baseState, findGroupShare) { baseState.copy(groupShare = findGroupShare) }
    val voiceState by vm.voiceState.collectAsStateWithLifecycle()
    val mapFind by vm.mapFind.collectAsStateWithLifecycle()
    val settings by deps.store.settings.collectAsStateWithLifecycle(AppSettings())
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    // The camera app may kill our process: keep the target file across recreation.
    var pendingPhoto by rememberSaveable { mutableStateOf<String?>(null) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        pendingPhoto?.let { vm.onPhotoCaptured(File(it), ok) }
        pendingPhoto = null
    }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            val resolver = context.contentResolver
            vm.onPhotoPicked(runCatching { resolver.getType(uri) }.getOrNull()) { resolver.openInputStream(uri) }
        }
    }

    val back by rememberUpdatedState(onBack)
    val openSession by rememberUpdatedState(onOpenSession)
    val openSpectrum by rememberUpdatedState(onOpenSpectrum)
    val navigateTo by rememberUpdatedState(onNavigateTo)
    val shareLocation by rememberUpdatedState(app.fieldtick.ui.location.LocalShareLocation.current)
    val startRock by rememberUpdatedState(onStartRockMeasurement)
    val currentState by rememberUpdatedState(state)
    val noCamera = stringResource(R.string.rec_error_no_camera)
    val micNeeded = stringResource(R.string.rec_voice_permission_needed)
    val micBlocked = stringResource(R.string.rec_voice_permission_blocked)
    val micSettings = stringResource(R.string.rec_voice_open_settings)
    val micAllowed = stringResource(R.string.rec_voice_permission_granted)
    val micGate = rememberMicrophoneGate { message ->
        scope.launch {
            when (message) {
                MicrophoneMessage.NEEDED -> snackbar.showSnackbar(micNeeded)
                MicrophoneMessage.ALLOWED -> snackbar.showSnackbar(micAllowed)
                MicrophoneMessage.BLOCKED -> {
                    val r = snackbar.showSnackbar(micBlocked, actionLabel = micSettings)
                    if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) openMicrophoneSettings(context)
                }
            }
        }
    }
    val cameraOff = stringResource(R.string.lbl_camera_off_photo)
    // The app declares CAMERA (QR label scanner). From then on the platform throws SecurityException when the camera
    // app is started without the permission, so "Take photo" asks for it first (and says what to do when refused).
    val launchCapture: () -> Unit = {
        scope.launch {
            // File creation (mkdirs) and the FileProvider URI (canonical paths) touch the disk: not on main.
            val (file, uri) = withContext(Dispatchers.IO) {
                runCatching { deps.files.newPhotoFile("find").let { it to deps.files.uriFor(it) } }.getOrNull()
            } ?: return@launch
            pendingPhoto = file.absolutePath
            try {
                takePicture.launch(uri)
            } catch (e: ActivityNotFoundException) {
                withContext(Dispatchers.IO) { file.delete() }
                pendingPhoto = null
                snackbar.showSnackbar(noCamera)
            } catch (e: SecurityException) {
                withContext(Dispatchers.IO) { file.delete() }
                pendingPhoto = null
                snackbar.showSnackbar(cameraOff)
            }
        }
    }
    val cameraGate = app.fieldtick.ui.permissions.rememberPermissionGate()
    val actions = remember(vm) {
        object : FindDetailActions by vm {
            override fun onVoiceRecordStart() = micGate.run { vm.onVoiceRecordStart() }
            override fun onBack() = back()
            override fun onOpenSession(sessionId: Long) = openSession(sessionId)
            override fun onOpenSpectrum(spectrumId: Long) = openSpectrum(spectrumId)
            override fun onStartRockMeasurement() = startRock()
            override fun onNavigate() {
                val f = currentState.find ?: return
                val lat = f.lat ?: return
                val lon = f.lon ?: return
                if (f.hasLocation) navigateTo(lat, lon, f.name)
            }

            override fun onShareLocation() {
                val f = currentState.find ?: return
                val lat = f.lat ?: return
                val lon = f.lon ?: return
                // A Private or Group find asks exact-or-approximate (exact preselected); a Public one follows the sharing blur.
                val privacy = if (f.isPrivate) app.fieldtick.ui.location.LocationPrivacy.FIND_PRIVATE else app.fieldtick.ui.location.LocationPrivacy.FIND_PUBLIC
                shareLocation(app.fieldtick.ui.location.ShareLocationRequest(lat, lon, f.name.ifBlank { null }, privacy))
            }

            override fun onTakePhoto() {
                // The camera permission is asked here, at the first photo, after a short explanation.
                cameraGate.require(
                    app.fieldtick.ui.permissions.JitFeature.CAMERA,
                    onDenied = { scope.launch { snackbar.showSnackbar(cameraOff) } },
                ) { launchCapture() }
            }

            override fun onPickPhoto() {
                try {
                    pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                } catch (e: ActivityNotFoundException) {
                    scope.launch { snackbar.showSnackbar(noCamera) }
                }
            }
        }
    }
    val mapDescription = stringResource(R.string.rec_map_find_cd)
    // A link to a find that does not exist (deleted elsewhere): say so and leave instead of an empty page.
    // A find that disappears after having been shown is handled by the delete flow itself.
    var seenFind by rememberSaveable { mutableStateOf(false) }
    val findGone = stringResource(R.string.rec_find_gone)
    val awaitShown = app.fieldtick.ui.nav.LocalAwaitPageShown.current
    LaunchedEffect(state.find, state.loading) {
        if (state.find != null) seenFind = true
        else if (!state.loading && !seenFind) {
            // Not while the page is still sliding in: leaving in the frame that transition ends crashes NavDisplay.
            awaitShown()
            android.widget.Toast.makeText(context, findGone, android.widget.Toast.LENGTH_SHORT).show()
            back()
        }
    }
    RecordsHost(deps, snackbar) {
        FindDetailScreen(
            state = if (voiceState != null) state.copy(voice = voiceState) else state,
            actions = actions,
            mapSlot = mapFind?.let { f ->
                { m ->
                    app.fieldtick.ui.map.WithCommunityNearby(f.lat, f.lon, onShowCommunityNearby, m) { pm ->
                        RecordsMapPreview(
                            settings.map.style, emptyList(), emptyList(), listOf(f),
                            app.fieldtick.map.DoseColorScale(alarm = settings.alarm), mapDescription, pm,
                        )
                    }
                }
            },
        )
    }
    RecordsEffects(vm.effects, snackbar, deps.files, onBack = onBack)
}

@Composable
internal fun RockRankingRoute(
    onOpenFind: (Long) -> Unit,
    onTabSelected: (RecordsTab) -> Unit = {},
    onOpenRockWizard: () -> Unit = {},
    onOpenRockHelp: () -> Unit = {},
) {
    val deps = rememberRecordsDeps()
    val vm = viewModel(key = "records-rocks") { RockRankingViewModel(deps.store, deps.files, deps.prefs, deps.appScope, deps.dispatchers, createSavedStateHandle()) }
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val open by rememberUpdatedState(onOpenFind)
    val tabs by rememberUpdatedState(onTabSelected)
    val wizard by rememberUpdatedState(onOpenRockWizard)
    val help by rememberUpdatedState(onOpenRockHelp)
    val actions = remember(vm) {
        object : RockRankingActions by vm {
            override fun onStartRockMeasurement() = wizard()
            override fun onOpenRockHelp() = help()
            override fun onOpenFind(findId: Long) = open(findId)
            override fun onTabSelected(tab: RecordsTab) = tabs(tab)
        }
    }
    RecordsHost(deps, snackbar) { RockRankingScreen(state, actions) }
    RecordsEffects(vm.effects, snackbar, deps.files, onBack = {})
}

// =================================================================================================
// Spectrum
// =================================================================================================

@Composable
private fun spectrumLabels() = SpectrumLabels(
    current = stringResource(R.string.rec_spectrum_current),
    background = stringResource(R.string.rec_spectrum_background),
    snapshotPrefix = stringResource(R.string.rec_spectrum_prefix),
    locale = LocalConfiguration.current.locales.get(0) ?: Locale.ROOT,
    datePattern = stringResource(R.string.rec_spectrum_name_pattern),
)

/** [snapshotId] null = the connected detector's live spectrum; otherwise a saved snapshot. */
@Composable
fun SpectrumRoute(snapshotId: Long?, onBack: (() -> Unit)?, onOpenSnapshots: () -> Unit, onOpenCalibration: () -> Unit = {}) {
    val deps = rememberRecordsDeps()
    val labels = spectrumLabels()
    val vm = viewModel(key = "records-spectrum-${snapshotId ?: "live"}-${labels.locale.toLanguageTag()}") {
        SpectrumViewModel(snapshotId, deps.store, deps.device, deps.prefs, deps.files, deps.appScope, deps.dispatchers, labels = labels)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val openSnapshots by rememberUpdatedState(onOpenSnapshots)
    val openCalibration by rememberUpdatedState(onOpenCalibration)
    val actions = remember(vm) {
        object : SpectrumActions by vm {
            override fun onOpenSnapshots() = openSnapshots()
            override fun onOpenCalibration() = openCalibration()
        }
    }
    // Poll the detector only while the screen is visible.
    LifecycleStartEffect(vm) {
        vm.setVisible(true)
        onStopOrDispose { vm.setVisible(false) }
    }
    BackHandler(enabled = onBack != null) { onBack?.invoke() }
    RecordsHost(deps, snackbar) { SpectrumScreen(state, actions, onBack = onBack) }
    RecordsEffects(vm.effects, snackbar, deps.files, onBack = { onBack?.invoke() })
}

@Composable
fun SpectrumListRoute(onBack: () -> Unit, onOpenSnapshot: (Long) -> Unit) {
    val deps = rememberRecordsDeps()
    val labels = spectrumLabels()
    val appContext = LocalContext.current.applicationContext
    val vm = viewModel(key = "records-spectrum-list-${labels.locale.toLanguageTag()}") {
        SpectrumListViewModel(
            deps.store, deps.prefs, deps.files, deps.appScope, deps.dispatchers, labels,
            importStrings = app.fieldtick.importer.ContextImportStrings(appContext),
        )
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val back by rememberUpdatedState(onBack)
    val open by rememberUpdatedState(onOpenSnapshot)
    val context = LocalContext.current
    // Import spectra exported by this app or other tools (RadiaCode/BecqMoni XML, ANSI N42.42).
    val spectrumPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val resolver = context.contentResolver
            val displayName = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "spectrum"
            vm.onSpectrumFilePicked(displayName) { runCatching { resolver.openInputStream(uri) }.getOrNull() }
        }
    }
    val actions = remember(vm, spectrumPicker) {
        object : SpectrumListActions by vm {
            override fun onBack() = back()
            override fun onOpen(id: String) { id.toLongOrNull()?.let(open) }
            override fun onImport() {
                // Providers report spectrum XML under several MIME types (or octet-stream); the file
                // content decides the format, never the declared type.
                spectrumPicker.launch(
                    arrayOf("application/xml", "text/xml", "application/octet-stream", "*/*"),
                )
            }
        }
    }
    RecordsHost(deps, snackbar) { SpectrumListScreen(state, actions) }
    RecordsEffects(vm.effects, snackbar, deps.files, onBack = onBack)
}

// =================================================================================================

/** "Uranium series · medium confidence" in the app language. */
internal fun hintText(context: Context, h: IsotopeHint): String? {
    val name = when (h.hint) {
        SourceHint.NONE -> return context.getString(R.string.rec_hint_none)
        SourceHint.POTASSIUM -> R.string.rec_hint_potassium
        SourceHint.URANIUM -> R.string.rec_hint_uranium
        SourceHint.THORIUM -> R.string.rec_hint_thorium
        SourceHint.URANIUM_THORIUM -> R.string.rec_hint_uranium_thorium
        SourceHint.CESIUM_137 -> R.string.rec_hint_cesium
    }
    val conf = when (h.confidence) {
        HintConfidence.INSUFFICIENT -> return context.getString(R.string.rec_hint_insufficient)
        HintConfidence.LOW -> R.string.rec_conf_low
        HintConfidence.MEDIUM -> R.string.rec_conf_medium
        HintConfidence.HIGH -> R.string.rec_conf_high
    }
    return context.getString(R.string.rec_hint_format, context.getString(name), context.getString(conf))
}

/** Settings › Sharing › "Hide the start and end of shared tracks": where every sheet's trim choice starts. */
internal fun trimDefaultOf(settings: AppSettings): app.fieldtick.export.TrimSpec =
    app.fieldtick.export.TrimSpec.of(settings.sharing.trimStartEndMeters, settings.sharing.trimStartEndMinutes)

/** The share sheets' trim map: the app's MapLibre preview with the cut parts and new ends ([TrimMapPreview]). */
@Composable
internal fun trimMapSlot(settings: AppSettings): app.fieldtick.sessions.ui.TrimMapSlot {
    val style = settings.map.style
    val alarm = settings.alarm
    return remember(style, alarm) {
        { walks, modifier -> TrimMapPreview(style, walks, app.fieldtick.map.DoseColorScale(alarm = alarm), modifier) }
    }
}
