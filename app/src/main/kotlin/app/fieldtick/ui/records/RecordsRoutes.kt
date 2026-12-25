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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.IsotopeHint
import app.fieldtick.signal.spectrum.SourceHint
import app.fieldtick.spectrum.SpectrumActions
import app.fieldtick.spectrum.SpectrumListActions
import app.fieldtick.spectrum.SpectrumListScreen
import app.fieldtick.spectrum.SpectrumScreen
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
) {
    when (tab) {
        RecordsTab.SESSIONS -> SessionsRoute(onOpenSession = onOpenSession, onTabSelected = onTabSelected)
        RecordsTab.ROCKS -> RockRankingRoute(onOpenFind = onOpenFind, onTabSelected = onTabSelected)
        RecordsTab.FINDS -> FindsRoute(onOpenFind = onOpenFind, onOpenRockHelp = onOpenRockHelp, onTabSelected = onTabSelected)
    }
}

@Composable
internal fun SessionsRoute(onOpenSession: (Long) -> Unit, onTabSelected: (RecordsTab) -> Unit) {
    val deps = rememberRecordsDeps()
    val untitled = untitledSessionTitle()
    val vm = viewModel(key = "records-sessions") {
        SessionsViewModel(deps.store, deps.files, deps.appScope, deps.dispatchers, untitled = untitled)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val exportFor by vm.exportFor.collectAsStateWithLifecycle()
    val exporting by vm.exporting.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val open by rememberUpdatedState(onOpenSession)
    val tabs by rememberUpdatedState(onTabSelected)
    val actions = remember(vm) {
        object : SessionsActions by vm {
            override fun onOpen(id: Long) = open(id)
            override fun onTabSelected(tab: RecordsTab) = tabs(tab)
        }
    }
    RecordsHost(deps, snackbar) {
        SessionsScreen(state, actions)
    }
    if (exportFor != null) {
        ExportSheet(hasTrack = true, exporting = exporting, onExport = vm::export, onDismiss = vm::dismissExport)
    }
    RecordsEffects(vm.effects, snackbar, deps.files, onBack = {})
}

@Composable
fun SessionDetailRoute(
    sessionId: Long,
    onBack: () -> Unit,
    onOpenFind: (Long) -> Unit,
    onShowCommunityNearby: ((Double, Double) -> Unit)? = null,
) {
    val deps = rememberRecordsDeps()
    val untitled = untitledSessionTitle()
    val vm = viewModel(key = "records-session-$sessionId") {
        SessionDetailViewModel(sessionId, deps.store, deps.files, deps.appScope, deps.dispatchers, untitled = untitled)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val map by vm.map.collectAsStateWithLifecycle()
    val settings by deps.store.settings.collectAsStateWithLifecycle(AppSettings())
    val snackbar = remember { SnackbarHostState() }
    val back by rememberUpdatedState(onBack)
    val openFind by rememberUpdatedState(onOpenFind)
    val actions = remember(vm) {
        object : SessionDetailActions by vm {
            override fun onBack() = back()
            override fun onOpenFind(id: Long) = openFind(id)
        }
    }
    val mapDescription = stringResource(R.string.rec_map_session_cd)
    RecordsHost(deps, snackbar) {
        SessionDetailScreen(
            state = state,
            actions = actions,
            mapSlot = if (state.hasTrack && map.track.isNotEmpty()) {
                { m ->
                    val c = app.fieldtick.map.GeoBounds.of(map.track.map { app.fieldtick.map.LatLon(it.lat, it.lon) })?.center
                    app.fieldtick.ui.map.WithCommunityNearby(
                        c?.lat, c?.lon, onShowCommunityNearby, m, chipAlignment = Alignment.TopStart,
                    ) { pm ->
                        RecordsMapPreview(
                            settings.map.style, map.track, map.heat, map.finds, map.colorScale, mapDescription, pm,
                            interactive = true, doseUnit = settings.display.doseRateUnit,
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
fun FindsRoute(onOpenFind: (Long) -> Unit, onOpenRockHelp: () -> Unit = {}, onTabSelected: (RecordsTab) -> Unit = {}) {
    val deps = rememberRecordsDeps()
    val vm = viewModel(key = "records-finds") { FindsViewModel(deps.store, deps.files, deps.prefs, deps.appScope, deps.dispatchers) }
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val open by rememberUpdatedState(onOpenFind)
    val rockHelp by rememberUpdatedState(onOpenRockHelp)
    val tabs by rememberUpdatedState(onTabSelected)
    val actions = remember(vm) {
        object : FindsActions by vm {
            override fun onOpen(id: Long) = open(id)
            override fun onOpenRockHelp() = rockHelp()
            override fun onTabSelected(tab: RecordsTab) = tabs(tab)
        }
    }
    RecordsHost(deps, snackbar) {
        FindsScreen(state, actions)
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
        )
    }
    val state by vm.state.collectAsStateWithLifecycle()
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
    val startRock by rememberUpdatedState(onStartRockMeasurement)
    val currentState by rememberUpdatedState(state)
    val noCamera = stringResource(R.string.rec_error_no_camera)
    val actions = remember(vm) {
        object : FindDetailActions by vm {
            override fun onBack() = back()
            override fun onOpenSession(sessionId: Long) = openSession(sessionId)
            override fun onOpenSpectrum(spectrumId: Long) = openSpectrum(spectrumId)
            override fun onStartRockMeasurement() = startRock()
            override fun onNavigate() {
                val f = currentState.find ?: return
                if (f.hasLocation) navigateTo(f.lat!!, f.lon!!, f.name)
            }

            override fun onTakePhoto() {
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
                    }
                }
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
    RecordsHost(deps, snackbar) {
        FindDetailScreen(
            state = state,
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
internal fun RockRankingRoute(onOpenFind: (Long) -> Unit, onTabSelected: (RecordsTab) -> Unit = {}) {
    val deps = rememberRecordsDeps()
    val vm = viewModel(key = "records-rocks") { RockRankingViewModel(deps.store, deps.files, deps.prefs, deps.appScope, deps.dispatchers) }
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val open by rememberUpdatedState(onOpenFind)
    val tabs by rememberUpdatedState(onTabSelected)
    val actions = remember(vm) {
        object : RockRankingActions by vm {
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
fun SpectrumRoute(snapshotId: Long?, onBack: (() -> Unit)?, onOpenSnapshots: () -> Unit) {
    val deps = rememberRecordsDeps()
    val labels = spectrumLabels()
    val vm = viewModel(key = "records-spectrum-${snapshotId ?: "live"}") {
        SpectrumViewModel(snapshotId, deps.store, deps.device, deps.prefs, deps.files, deps.appScope, deps.dispatchers, labels = labels)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val openSnapshots by rememberUpdatedState(onOpenSnapshots)
    val actions = remember(vm) {
        object : SpectrumActions by vm {
            override fun onOpenSnapshots() = openSnapshots()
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
    val vm = viewModel(key = "records-spectrum-list") {
        SpectrumListViewModel(deps.store, deps.prefs, deps.files, deps.appScope, deps.dispatchers, labels)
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
