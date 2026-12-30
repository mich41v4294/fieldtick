package app.fieldtick.sessions.ui

import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.export.ShareTrim
import app.fieldtick.export.TrimSpec
import app.fieldtick.model.UnitFormat
import app.fieldtick.sessions.model.TrimWalk
import app.fieldtick.sessions.model.TrimWalkSource
import app.fieldtick.designsystem.FtBackButton
import app.fieldtick.designsystem.FtSnackbarHost
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingDown
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.VerticalAlignBottom
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.ui.semantics.clearAndSetSemantics
import app.fieldtick.model.profile.ElevationSource
import app.fieldtick.sessions.chart.ProfileAxis
import app.fieldtick.sessions.ui.chart.ElevationProfileChart
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.StickyNote2
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.designsystem.connectedToggleButtonShapes
import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.R
import app.fieldtick.sessions.spectra.LocalSessionTrackColouring
import app.fieldtick.sessions.spectra.SessionTrackColouring
import app.fieldtick.sessions.spectra.SpectrogramBlock
import app.fieldtick.sessions.spectra.TrackColour
import app.fieldtick.sessions.spectra.rememberChain
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.format.ShareText
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.SessionDetailUiState
import app.fieldtick.sessions.model.SessionExportFormat
import app.fieldtick.sessions.model.TripShareOptions
import app.fieldtick.sessions.model.SessionHeader
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.model.TimelineEvent
import app.fieldtick.sessions.model.TimelineKind
import app.fieldtick.sessions.photo.PhotoImage
import app.fieldtick.sessions.playback.LocalSessionPlayback
import app.fieldtick.sessions.playback.PlaybackControls
import app.fieldtick.sessions.playback.PlaybackData
import app.fieldtick.sessions.playback.PlaybackIndex
import app.fieldtick.sessions.playback.PlaybackReadout
import app.fieldtick.sessions.playback.PlaybackScrubber
import app.fieldtick.sessions.playback.PlaybackTicks
import app.fieldtick.sessions.playback.SessionPlayback
import app.fieldtick.sessions.playback.rememberSessionPlayback
import app.fieldtick.sessions.ui.chart.DoseRateChart
import app.fieldtick.sessions.ui.common.LevelBadge
import app.fieldtick.sessions.ui.common.LevelShape
import app.fieldtick.sessions.ui.common.OriginBadge
import app.fieldtick.sessions.ui.common.RecordingPill
import app.fieldtick.sessions.ui.common.SectionTitle
import app.fieldtick.sessions.ui.common.StatTile
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.levelContentColor
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtDoseComparison
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtTonalButton

/** Callbacks of [SessionDetailScreen]; all default to no-ops. */
@Stable
interface SessionDetailActions {
    fun onBack() {}
    fun onRename(name: String, note: String) {}
    fun onSetPrivate(isPrivate: Boolean) {}

    /** Confirmed by the user; the caller deletes and navigates back. */
    fun onDelete(deleteFinds: Boolean) {}
    /** Saves the summed spectrum of the stretch [fromMs]..[toMs] as a spectrum of this walk and opens it in Spectrum (isotope hints, peaks). */
    fun onOpenStretchSpectrum(fromMs: Long, toMs: Long) {}

    /** Exports the walk's spectrogram as a RadiaCode `.rcspg` file. */
    fun onExportSpectrogram() {}

    /** Normal export of the user's own data (exact coordinates), with the sheet's "Trim start and end" choice. */
    fun onExport(format: SessionExportFormat, target: ExportTarget, trim: ShareTrim = ShareTrim.OFF) {}

    /**
     * Export for publishing (Žhavá místa flow): blur by `SharingConfig.publishBlur(blurMeters, exactConfirmed)`
     * (≥ 100 m unless the user confirmed "Exact location" for this share), without serial, notes or private
     * finds, then share.
     */
    fun onExportForSharing(format: SessionExportFormat, blurMeters: Int, exactConfirmed: Boolean = false, trim: ShareTrim = ShareTrim.OFF) {}
    fun onOpenFind(id: Long) {}

    /** "Share location" for the walk's first or last position; the app's sheet offers Google Maps, Mapy.cz, any map app, copy and text. */
    fun onShareLocation(lat: Double, lon: Double, name: String) {}

    /** "Keep" on a friend's find of the group outing: copies it into the user's own finds. */
    fun onKeepGroupFind(findUuid: String) {}

    /** Opens the leaderboards of the group outing this walk belongs to ([outingId] is the outing's hex id). */
    fun onOpenGroupLeaderboard(outingId: String) {}

    /** "Share trip…" for this session: one `.fieldtick` file with its finds (and optionally photos, spectra). */
    fun onShareTrip(options: TripShareOptions) {}

    /** The author name last used for a trip (remembered on the device); blank when none. */
    fun savedTripAuthor(): String = ""

    /** Settings > Sharing > coordinate blur: where the trip sheet's position choice starts (0 = exact). */
    fun savedTripBlurMeters(): Int = 0

    /** Settings > Sharing > "Hide the start and end of shared tracks": where every sheet's trim choice starts. */
    fun savedTrim(): TrimSpec = TrimSpec.OFF

    /** This walk for the sheets' "Trim start and end" slider and map; empty = no control (the Settings rule still applies). */
    suspend fun trimWalks(): List<TrimWalk> = emptyList()

    /** Open [url] (Žhavá místa map) in the browser; the summary is already on the clipboard. */
    fun onOpenUrl(url: String) {}
    fun onBlurChange(meters: Int) {}
}

/**
 * One walk: level hero and stat tiles, the dose-rate envelope chart, the map ([mapSlot]), finds,
 * the event timeline, export and "Share to Žhavá místa". Two columns from 600 dp (landscape/tablet).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SessionDetailScreen(
    state: SessionDetailUiState,
    actions: SessionDetailActions,
    modifier: Modifier = Modifier,
    mapSlot: (@Composable (Modifier) -> Unit)? = null,
    /** The app's map for the share sheets' "Trim start and end" control (null = a plain sketch). */
    trimMapSlot: TrimMapSlot? = null,
) {
    val h = state.header
    var menu by remember { mutableStateOf(false) }
    var showExport by rememberSaveable { mutableStateOf(false) }
    var showTrip by rememberSaveable { mutableStateOf(false) }
    var showZhava by rememberSaveable { mutableStateOf(false) }
    var askPublished by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    // One cursor for the dose chart, the scrubber, the readout, the elevation profile and the map; kept over rotation and process death.
    val playbackData = remember(state.playbackTrack, state.chart, state.events, state.finds, h?.startWallMs, h?.endWallMs, h?.backgroundMicroSvH, state.display.alarms) {
        if (h == null) PlaybackData.EMPTY else playbackDataOf(state, h)
    }
    val playback = rememberSessionPlayback(h?.id ?: 0L, playbackData)
    val chartSink = remember(playback) { { sel: SessionChartSelection? -> playback.seek(sel?.timeMs) } }
    // The spectrum along the walk: the map's "U / Th / K" colouring needs the chain points and the stretches of the own track.
    var colour by rememberSaveable { mutableStateOf(TrackColour.DOSE) }
    val chain by rememberChain(state.spectra, state.playbackTrack)
    val chainStretches = chain.second

    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        snackbarHost = { FtSnackbarHost(snackbar) },
        topBar = {
            AdaptiveTopAppBar(
                title = { Text(h?.let { sessionTitle(it.name, it.startWallMs) } ?: "", maxLines = 2, overflow = TextOverflow.Ellipsis) },
                subtitle = {
                    if (h != null) {
                        Text(
                            SessionFormat.date(h.startWallMs, locale, zone) + " · " + SessionFormat.timeRange(h.startWallMs, h.endWallMs, locale, zone),
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = { FtBackButton(actions::onBack) },
                actions = {
                    if (h != null) {
                        IconButton(onClick = { showExport = true }) { Icon(Icons.Rounded.IosShare, stringResource(R.string.st_export)) }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.st_more)) }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.st_rename)) },
                                    leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                                    onClick = { menu = false; renaming = true },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (h.isPrivate) R.string.st_make_public else R.string.st_make_private)) },
                                    leadingIcon = { Icon(if (h.isPrivate) Icons.Rounded.Public else Icons.Rounded.Lock, null) },
                                    onClick = { menu = false; actions.onSetPrivate(!h.isPrivate) },
                                )
                                if (state.spectra != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.swalk_export)) },
                                        leadingIcon = { Icon(Icons.Rounded.GraphicEq, null) },
                                        onClick = { menu = false; actions.onExportSpectrogram() },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.st_share_zhava)) },
                                    leadingIcon = { Icon(Icons.Rounded.Radar, null) },
                                    onClick = { menu = false; showZhava = true },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.st_delete)) },
                                    leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                                    enabled = !h.isActive,
                                    onClick = { menu = false; deleting = true },
                                )
                            }
                        }
                    }
                },
                scrollBehavior = scroll,
            )
        },
    ) { padding ->
        if (h == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { LoadingIndicator() }
            return@Scaffold
        }
        CompositionLocalProvider(
            // The cursor itself is read by the blocks that draw it (and by the map through LocalSessionPlayback), never
            // provided here: a per-frame value in a composition local would recompose the whole screen while playing.
            LocalSessionChartSelectionSink provides chartSink,
            LocalSessionPlayback provides playback,
            LocalSessionTrackColouring provides SessionTrackColouring(colour, chainStretches),
            LocalSessionPeaks provides remember(state.events) { state.events.mapNotNull { it.peak } },
        ) {
            BoxWithConstraints(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
                val wide = maxWidth >= 600.dp
                val content = PaddingValues(start = 16.dp, end = 16.dp, bottom = padding.calculateBottomPadding() + 24.dp)
                if (wide) {
                    // Side by side: the map and the profile on the left, the chart with its scrubber on the right.
                    Row(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
                        Column(Modifier.weight(1.15f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(content)) {
                            HeaderBlock(h, state, true)
                            MapBlock(state, mapSlot, height = 300, actions = actions)
                            ProfileBlock(state, playback)
                        }
                        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(content)) {
                            ChartBlock(state, playback)
                            SpectraBlock(state, playback, h, colour, { colour = it }, actions)
                            FindsBlock(state.finds, state.display, actions::onOpenFind)
                            state.group?.let { g -> GroupRecordsBlock(g, state.display.doseUnit, actions::onKeepGroupFind, onLeaderboard = { actions.onOpenGroupLeaderboard(g.outingId) }) }
                            TimelineBlock(state.events, state.display, actions::onOpenFind)
                            NoteAndActions(h, onExport = { showExport = true }, onZhava = { showZhava = true })
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(content)) {
                        HeaderBlock(h, state, false)
                        // Map on top, the chart with its scrubber below it (without a track the map is just a note, so it goes last).
                        val hasMap = state.hasTrack && mapSlot != null
                        if (hasMap) MapBlock(state, mapSlot, height = 240, actions = actions)
                        ChartBlock(state, playback)
                        SpectraBlock(state, playback, h, colour, { colour = it }, actions)
                        ProfileBlock(state, playback)
                        if (!hasMap) MapBlock(state, mapSlot, height = 240, actions = actions)
                        FindsBlock(state.finds, state.display, actions::onOpenFind)
                        state.group?.let { g -> GroupRecordsBlock(g, state.display.doseUnit, actions::onKeepGroupFind, onLeaderboard = { actions.onOpenGroupLeaderboard(g.outingId) }) }
                        TimelineBlock(state.events, state.display, actions::onOpenFind)
                        NoteAndActions(h, onExport = { showExport = true }, onZhava = { showZhava = true })
                    }
                }
            }
        }
    }

    if (h != null) {
        // One source of the walk for every sheet's "Trim start and end" slider and map.
        val trimSource: TrimWalkSource = remember(actions) { { actions.trimWalks() } }
        // Close the sheet on choosing: the "Saved" / error snackbar would otherwise stay hidden under its scrim.
        if (showExport) {
            ExportSheet(
                state.hasTrack, state.exporting,
                { format, target, trim -> showExport = false; actions.onExport(format, target, trim) },
                onDismiss = { showExport = false },
                onShareTrip = { showExport = false; showTrip = true },
                groupLines = state.groupShare?.privateLines,
                trimDefault = remember(actions) { actions.savedTrim() },
                trimWalks = trimSource,
                trimMap = trimMapSlot,
            )
        }
        if (showTrip) {
            TripShareSheet(
                sessionCount = 1,
                defaultTitle = sessionTitle(h.name, h.startWallMs),
                initialAuthor = actions.savedTripAuthor(),
                defaultBlurMeters = actions.savedTripBlurMeters(),
                onConfirm = { options -> showTrip = false; actions.onShareTrip(options) },
                onDismiss = { showTrip = false },
                groupPeople = state.group?.members?.size ?: 0,
                groupPublicLines = state.groupShare?.publicLines,
                trimDefault = remember(actions) { actions.savedTrim() },
                trimWalks = trimSource,
                trimMap = trimMapSlot,
            )
        }
        if (showZhava) {
            val title = sessionTitle(h.name, h.startWallMs)
            val labels = sessionLabels()
            val blur = state.display.defaultBlurMeters
            val trimState = rememberShareTrimState(remember(actions) { actions.savedTrim() }, trimSource)
            val walk = trimState.walks?.firstOrNull { !it.isEmpty }
            // A trimmed walk is published from its kept part: times, maximum, dose, distance and the hottest spot. Until that is
            // worked out (or when nothing would be left) nothing can be published.
            val kept = walk?.let { trimState.cut(it).kept }
            val shared = if (kept == null) h else h.copy(
                startWallMs = kept.firstMs, endWallMs = kept.lastMs, maxDoseRate = kept.maxDoseRate, maxCps = kept.maxCps,
                sessionDoseMicroSv = kept.doseMicroSv, distanceM = kept.distanceM,
            )
            val hotLat = if (kept != null) kept.hottestLat else state.hottestLat
            val hotLon = if (kept != null) kept.hottestLon else state.hottestLon
            ZhavaMistaSheet(
                blurMeters = blur,
                onBlurChange = actions::onBlurChange,
                summary = { exact -> ShareText.sessionSummary(shared, title, hotLat, hotLon, blur, zone, labels, exact, doseUnit = state.display.doseUnit) },
                isPrivate = h.isPrivate,
                trimSection = { TrimStartEndSection(trimState, trimMapSlot) },
                // Until the walk is loaded the summary could not follow the trim: nothing is published before that.
                trimBlocked = trimState.walks == null || trimState.blocked,
                onOpenMap = { exact ->
                    // Never flips privacy by itself: ask once the user is back from their form.
                    actions.onOpenUrl(ShareText.zhavaUrl(hotLat, hotLon, blur, exact))
                    if (h.isPrivate) askPublished = true
                    showZhava = false
                },
                onDismiss = { showZhava = false },
                onExportTrack = if (state.hasTrack) ({ exact -> actions.onExportForSharing(SessionExportFormat.RCTRK, blur, exact, trimState.choice) }) else null,
                groupLines = state.groupShare?.publicLines,
                onExportGroupTrack = if (state.hasTrack && state.groupShare?.publicLines?.includedOthers?.isNotEmpty() == true) {
                    { exact -> actions.onExportForSharing(SessionExportFormat.GPX, blur, exact, trimState.choice) }
                } else null,
            )
        }
        if (askPublished) {
            PublishedQuestionDialog(onMarkPublished = { actions.onSetPrivate(false) }, onDismiss = { askPublished = false })
        }
        if (renaming) {
            RenameDialog(stringResource(R.string.st_rename_session), h.name, h.note, { renaming = false }) { n, note ->
                actions.onRename(n, note); renaming = false
            }
        }
        if (deleting) {
            var alsoFinds by rememberSaveable { mutableStateOf(false) }
            FtAlertDialog(
                onDismissRequest = { deleting = false },
                icon = { Icon(Icons.Rounded.Delete, null) },
                title = { Text(stringResource(R.string.st_delete_session_title)) },
                text = {
                    Column {
                        Text(stringResource(R.string.st_delete_session_body))
                        if (state.finds.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 12.dp).toggleable(alsoFinds, role = Role.Checkbox, onValueChange = { alsoFinds = it }),
                            ) {
                                Checkbox(alsoFinds, null, modifier = Modifier.padding(end = 12.dp))
                                Text(stringResource(R.string.st_delete_session_finds))
                            }
                        }
                    }
                },
                confirmButton = { FtDialogConfirmButton(onClick = { deleting = false; actions.onDelete(alsoFinds) }, destructive = true) { Text(stringResource(R.string.st_delete)) } },
                dismissButton = { FtDialogDismissButton(onClick = { deleting = false }) { Text(stringResource(R.string.st_cancel)) } },
            )
        }
    }
}

@Composable
private fun sessionLabels() = ShareText.SessionLabels(
    walk = stringResource(R.string.st_session_fallback, "").trim(),
    max = stringResource(R.string.st_max),
    background = stringResource(R.string.st_background).lowercase(currentLocale()),
    dose = stringResource(R.string.st_session_dose),
    distance = stringResource(R.string.st_distance),
    device = stringResource(R.string.st_device),
    location = stringResource(R.string.st_sum_hottest),
    approx = stringResource(R.string.st_sum_approx),
    map = stringResource(R.string.st_map_title),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeaderBlock(h: SessionHeader, state: SessionDetailUiState, wide: Boolean) {
    val locale = currentLocale()
    val unit = state.display.doseUnit
    // Hero: max dose rate in the fixed level colour with a shape glyph.
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            LevelShape(h.level, size = 64.dp)
            Spacer(Modifier.size(16.dp))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text(stringResource(R.string.st_max), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.Bottom) {
                    val headline = SessionFormat.doseRateMeasure(h.maxDoseRate, locale, unit)
                    Text(
                        headline.value,
                        style = MaterialTheme.typography.displaySmall.tabular().copy(fontWeight = FontWeight.Bold),
                        color = levelContentColor(h.level),
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(headline.unit, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp), softWrap = false, maxLines = 1)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LevelBadge(h.level)
                    h.originLabel?.let { OriginBadge(it) }
                    state.group?.let { g -> app.fieldtick.sessions.ui.common.GroupChip(app.fieldtick.sessions.model.GroupChipUi(g.outingName.ifBlank { g.groupName }, g.members.size)) }
                    h.transport?.let { transport ->
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Text(
                                transport.badge,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                            )
                        }
                    }
                    h.maxRatio?.let {
                        Text(
                            stringResource(R.string.st_times_background, SessionFormat.ratio(it, locale)),
                            style = MaterialTheme.typography.labelLarge.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    if (h.isActive) RecordingPill()
                }
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    val tiles: List<@Composable (Modifier) -> Unit> = listOf(
        { m ->
            // A running session has no end yet: show the elapsed time and keep it ticking.
            val nowMs by androidx.compose.runtime.produceState(System.currentTimeMillis(), h.endWallMs) {
                while (h.endWallMs == null) {
                    value = System.currentTimeMillis()
                    kotlinx.coroutines.delay(1_000)
                }
            }
            val shown = h.endWallMs ?: nowMs
            StatTile(Icons.Rounded.Schedule, stringResource(R.string.st_duration), SessionFormat.duration((shown - h.startWallMs).coerceAtLeast(0)), m)
        },
        { m -> StatTile(Icons.Rounded.DirectionsWalk, stringResource(R.string.st_distance), SessionFormat.distance(h.distanceM, locale), m) },
        { m -> StatTile(Icons.Rounded.Functions, stringResource(R.string.st_session_dose), SessionFormat.doseMeasure(h.sessionDoseMicroSv, locale).value, m, unit = SessionFormat.doseMeasure(h.sessionDoseMicroSv, locale).unit) },
        { m ->
            StatTile(
                Icons.Rounded.WbTwilight, stringResource(R.string.st_background),
                h.backgroundMicroSvH?.let { SessionFormat.doseRate(it, locale, unit) } ?: stringResource(R.string.st_not_captured), m,
                unit = h.backgroundMicroSvH?.let { unit.label },
                supporting = h.backgroundCps?.let { SessionFormat.cps(it, locale) + "\u00A0cps" },
            )
        },
        { m -> StatTile(Icons.Rounded.Bolt, stringResource(R.string.st_max_cps), SessionFormat.cps(h.maxCps, locale), m, unit = "cps") },
        { m ->
            StatTile(
                Icons.Rounded.Tune, stringResource(R.string.st_device), h.deviceModel.ifBlank { UnitFormat.DASH }, m,
                supporting = listOfNotNull(h.deviceSerial.ifBlank { null }, h.firmware.ifBlank { null }?.let { "fw $it" }).joinToString(" · ").ifBlank { null },
            )
        },
    )
    BoxWithConstraints {
    val perRow = if (maxWidth >= 520.dp) 3 else if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.5f) 1 else 2
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.chunked(perRow).forEach { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { it(Modifier.weight(1f).fillMaxHeight()) }
                repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    }
    // Nothing is drawn for a session without a usable dose.
    FtDoseComparison(h.sessionDoseMicroSv, Modifier.padding(top = FtSpacing.s))
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChartBlock(state: SessionDetailUiState, playback: SessionPlayback) {
    var log by rememberSaveable { mutableStateOf(false) }
    val h = state.header ?: return
    SectionTitle(stringResource(R.string.st_chart_title), trailing = {
        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            ToggleButton(
                checked = !log,
                onCheckedChange = { log = false },
                shapes = connectedToggleButtonShapes(index = 0, count = 2, selectedIndex = if (log) 1 else 0),
                modifier = Modifier.heightIn(min = 40.dp),
            ) { Text(stringResource(R.string.st_chart_linear), style = MaterialTheme.typography.labelLarge) }
            ToggleButton(
                checked = log,
                onCheckedChange = { log = true },
                shapes = connectedToggleButtonShapes(index = 1, count = 2, selectedIndex = if (log) 1 else 0),
                modifier = Modifier.heightIn(min = 40.dp),
            ) { Text(stringResource(R.string.st_chart_log), style = MaterialTheme.typography.labelLarge) }
        }
    })
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Column {
            DoseRateChart(
                points = state.chart,
                modifier = Modifier.padding(start = 8.dp, end = 12.dp, top = 12.dp, bottom = if (playback.data.isUsable) 0.dp else 10.dp),
                log = log,
                backgroundMicroSvH = h.backgroundMicroSvH,
                alarms = state.display.alarms,
                doseUnit = state.display.doseUnit,
                findTimes = state.finds.map { it.wallMs },
                fromMs = h.startWallMs,
                toMs = h.endWallMs,
                cursorMs = playback.cursorMs,
                onCursorChange = { playback.seek(it) },
                onScrubbingChange = { playback.scrubbing = it },
            )
            if (playback.data.isUsable) {
                // The slider's track lines up with the chart's plot area (40 dp axis labels, 6 dp right margin), so the
                // chart cursor, the thumb and the ticks share one time axis.
                PlaybackScrubber(playback, Modifier.padding(start = 46.dp, end = 16.dp))
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PlaybackControls(playback)
                    PlaybackReadout(playback, state.display.doseUnit)
                }
            }
        }
    }
}

/** The spectrogram card under the dose chart (only for walks that recorded spectra). */
@Composable
private fun SpectraBlock(
    state: SessionDetailUiState,
    playback: SessionPlayback,
    h: SessionHeader,
    colour: TrackColour,
    onColour: (TrackColour) -> Unit,
    actions: SessionDetailActions,
) {
    val spectra = state.spectra ?: return
    SpectrogramBlock(
        spectra = spectra, playback = playback,
        fromMs = h.startWallMs, toMs = (h.endWallMs ?: spectra.endMs).coerceAtLeast(h.startWallMs + 1),
        hasTrack = state.hasTrack, colour = colour, onColour = onColour,
        onOpenInSpectrum = actions::onOpenStretchSpectrum,
    )
}

private fun playbackDataOf(state: SessionDetailUiState, h: SessionHeader): PlaybackData {
    val index = PlaybackIndex.of(state.playbackTrack, state.chart)
    val start = h.startWallMs
    val end = (h.endWallMs ?: index.lastMs ?: start).coerceAtLeast(start)
    return PlaybackData(
        index = index,
        ticks = PlaybackTicks.build(state.events, state.finds, start, end),
        startMs = start,
        endMs = end,
        alarms = state.display.alarms,
        backgroundMicroSvH = h.backgroundMicroSvH,
    )
}

/** Elevation + dose profile: axis toggle, chart, totals. Absent when the session has no usable altitude. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ProfileBlock(state: SessionDetailUiState, playback: SessionPlayback) {
    val selection = playback.selection
    val onSelectionChange = { sel: SessionChartSelection? -> playback.seek(sel?.timeMs) }
    val ui = state.profile
    if (ui == null) {
        if (state.hasTrack) ProfileEmptyBlock()
        return
    }
    val profile = ui.profile
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val unit = state.display.doseUnit
    var axis by rememberSaveable { mutableStateOf(ProfileAxis.DISTANCE) }
    SectionTitle(stringResource(R.string.st_profile_title), trailing = {
        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            ToggleButton(
                checked = axis == ProfileAxis.DISTANCE,
                onCheckedChange = { axis = ProfileAxis.DISTANCE },
                shapes = connectedToggleButtonShapes(index = 0, count = 2, selectedIndex = if (axis == ProfileAxis.DISTANCE) 0 else 1),
                modifier = Modifier.heightIn(min = 40.dp),
            ) { Text(stringResource(R.string.st_profile_axis_distance), style = MaterialTheme.typography.labelLarge) }
            ToggleButton(
                checked = axis == ProfileAxis.TIME,
                onCheckedChange = { axis = ProfileAxis.TIME },
                shapes = connectedToggleButtonShapes(index = 1, count = 2, selectedIndex = if (axis == ProfileAxis.DISTANCE) 0 else 1),
                modifier = Modifier.heightIn(min = 40.dp),
            ) { Text(stringResource(R.string.st_profile_axis_time), style = MaterialTheme.typography.labelLarge) }
        }
    })
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 8.dp, end = 12.dp, top = 12.dp, bottom = 10.dp)) {
            Row(Modifier.padding(start = 8.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                LegendSwatch(listOf(MaterialTheme.colorScheme.secondary), line = false, stringResource(R.string.st_profile_elevation) + " (m)")
                LegendSwatch(listOf(LevelColors.of(AlarmLevel.NONE), LevelColors.of(AlarmLevel.NOTICE), LevelColors.of(AlarmLevel.WARNING)), line = true, stringResource(R.string.st_chart_title) + " (" + unit.label + ")")
            }
            ElevationProfileChart(
                ui = ui,
                axis = axis,
                selection = selection,
                onSelect = onSelectionChange,
                doseUnit = unit,
                findTimes = state.finds.map { it.wallMs },
            )
            Text(
                stringResource(R.string.st_profile_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, top = 2.dp).clearAndSetSemantics { },
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    val sourceText = when {
        profile.source == ElevationSource.GNSS -> R.string.st_profile_source_gnss
        profile.absolute -> R.string.st_profile_source_baro
        else -> R.string.st_profile_source_baro_relative
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(Icons.AutoMirrored.Rounded.TrendingUp, stringResource(R.string.st_profile_ascent), SessionFormat.elevation(profile.ascentM, locale, withUnit = false), Modifier.weight(1f).fillMaxHeight(), unit = "m")
            StatTile(Icons.AutoMirrored.Rounded.TrendingDown, stringResource(R.string.st_profile_descent), SessionFormat.elevation(profile.descentM, locale, withUnit = false), Modifier.weight(1f).fillMaxHeight(), unit = "m")
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(Icons.Rounded.VerticalAlignBottom, stringResource(R.string.st_profile_lowest), SessionFormat.elevation(profile.minElevationM, locale, withUnit = false), Modifier.weight(1f).fillMaxHeight(), unit = "m")
            StatTile(Icons.Rounded.VerticalAlignTop, stringResource(R.string.st_profile_highest), SessionFormat.elevation(profile.maxElevationM, locale, withUnit = false), Modifier.weight(1f).fillMaxHeight(), unit = "m")
        }
    }
    val peak = profile.maxDosePoint
    Text(
        stringResource(
            R.string.st_profile_max_dose,
            SessionFormat.doseRateWithUnit(peak.doseMaxMicroSvH, locale, unit),
            when (axis) {
                ProfileAxis.DISTANCE -> SessionFormat.distance(peak.distanceM, locale)
                ProfileAxis.TIME -> SessionFormat.time(peak.wallMs, locale, zone)
            },
            SessionFormat.elevation(peak.elevationM, locale),
        ),
        style = MaterialTheme.typography.bodyMedium.tabular(),
        modifier = Modifier.padding(top = 10.dp),
    )
    Text(
        stringResource(sourceText),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp),
    )
}

/** Shown instead of the profile when the track carries no usable altitude: no zeros, no sensor caption. */
@Composable
private fun ProfileEmptyBlock() {
    SectionTitle(stringResource(R.string.st_profile_title))
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Terrain, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column {
                Text(stringResource(R.string.st_profile_none), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.st_profile_none_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun LegendSwatch(colors: List<Color>, line: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // The dose line takes the map's band colours, so its swatch is a short ramp; elevation is one colour.
        val brush = if (colors.size > 1) androidx.compose.ui.graphics.Brush.horizontalGradient(colors) else androidx.compose.ui.graphics.SolidColor(colors.first())
        Box(Modifier.size(if (line) 20.dp else 10.dp, if (line) 4.dp else 10.dp).clip(if (line) MaterialTheme.shapes.extraSmall else CircleShape).background(brush))
        Spacer(Modifier.size(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun MapBlock(state: SessionDetailUiState, mapSlot: (@Composable (Modifier) -> Unit)?, height: Int, actions: SessionDetailActions) {
    SectionTitle(stringResource(R.string.st_map_title))
    val shape = MaterialTheme.shapes.extraLarge
    if (state.hasTrack && mapSlot != null) {
        mapSlot(Modifier.fillMaxWidth().height(height.dp).clip(shape))
        val startName = stringResource(R.string.st_share_start)
        val endName = stringResource(R.string.st_share_end)
        // 12 dp under the map, like a card gap; below it the next section title brings its own 20 dp.
        Row(Modifier.fillMaxWidth().padding(top = FtSpacing.m).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
            val sLat = state.startLat; val sLon = state.startLon
            if (sLat != null && sLon != null) {
                FtTonalButton(onClick = { actions.onShareLocation(sLat, sLon, startName) }, modifier = Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(horizontal = FtSpacing.m, vertical = FtSpacing.s)) {
                    Icon(Icons.Rounded.Share, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text(startName, maxLines = 2, textAlign = TextAlign.Center)
                }
            }
            val eLat = state.endLat; val eLon = state.endLon
            if (eLat != null && eLon != null) {
                FtTonalButton(onClick = { actions.onShareLocation(eLat, eLon, endName) }, modifier = Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(horizontal = FtSpacing.m, vertical = FtSpacing.s)) {
                    Icon(Icons.Rounded.Share, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text(endName, maxLines = 2, textAlign = TextAlign.Center)
                }
            }
        }
    } else {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = shape, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Landscape, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.size(12.dp))
                Text(stringResource(R.string.st_no_track), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun FindsBlock(finds: List<FindItem>, display: SessionsDisplay, onOpen: (Long) -> Unit) {
    SectionTitle(stringResource(R.string.st_finds_title) + if (finds.isNotEmpty()) " · ${finds.size}" else "")
    if (finds.isEmpty()) {
        Text(stringResource(R.string.st_no_finds_in_session), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(end = 8.dp)) {
        items(finds, key = { it.id }) { f -> MiniFindCard(f, display) { onOpen(f.id) } }
    }
}

@Composable
private fun MiniFindCard(f: FindItem, display: SessionsDisplay, onClick: () -> Unit) {
    val locale = currentLocale()
    Surface(onClick = onClick, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.width(156.dp)) {
        Column {
            Box {
                PhotoImage(f.coverPhoto, null, Modifier.fillMaxWidth().height(96.dp), maxSidePx = 400)
                Box(Modifier.padding(6.dp).size(10.dp).background(LevelColors.of(f.level), CircleShape))
            }
            Column(Modifier.padding(10.dp)) {
                Text(findTitle(f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    SessionFormat.doseRateWithUnit(f.peakDoseRate, locale, display.doseUnit),
                    style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.SemiBold),
                    color = levelContentColor(f.level),
                )
                f.ratio?.let { Text(SessionFormat.ratio(it, locale), style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

private fun timelineIcon(k: TimelineKind): ImageVector = when (k) {
    TimelineKind.ALARM -> Icons.Rounded.NotificationsActive
    TimelineKind.ALARM_CLEARED -> Icons.Rounded.NotificationsOff
    TimelineKind.HOTSPOT -> Icons.Rounded.Radar
    TimelineKind.BACKGROUND -> Icons.Rounded.WbTwilight
    TimelineKind.FIND -> Icons.Rounded.Place
    TimelineKind.CONNECTED -> Icons.Rounded.Bluetooth
    TimelineKind.DISCONNECTED -> Icons.Rounded.BluetoothDisabled
    TimelineKind.NOTE -> Icons.Rounded.StickyNote2
    TimelineKind.RECOVERED -> Icons.Rounded.Healing
    TimelineKind.RESUMED -> Icons.Rounded.PlayArrow
    TimelineKind.ROCK -> Icons.Rounded.Diamond
    TimelineKind.DEVICE_EVENT -> Icons.Rounded.Sensors
    TimelineKind.ACK -> Icons.Rounded.NotificationsOff
    TimelineKind.DRIVE -> Icons.Rounded.DirectionsCar
    TimelineKind.REVISIT -> Icons.Rounded.Place
    TimelineKind.IMPORTED -> Icons.Rounded.Event
    TimelineKind.PEAK -> Icons.Rounded.MyLocation
    TimelineKind.HIDDEN, TimelineKind.OTHER -> Icons.Rounded.Event
}

@Composable
private fun timelineLabel(k: TimelineKind): String = stringResource(
    when (k) {
        TimelineKind.ALARM -> R.string.st_ev_alarm
        TimelineKind.ALARM_CLEARED -> R.string.st_ev_alarm_cleared
        TimelineKind.HOTSPOT -> R.string.st_ev_hotspot
        TimelineKind.BACKGROUND -> R.string.st_ev_background
        TimelineKind.FIND -> R.string.st_ev_find
        TimelineKind.CONNECTED -> R.string.st_ev_connected
        TimelineKind.DISCONNECTED -> R.string.st_ev_disconnected
        TimelineKind.NOTE -> R.string.st_ev_note
        TimelineKind.RECOVERED -> R.string.st_ev_recovered
        TimelineKind.RESUMED -> R.string.st_ev_resumed
        TimelineKind.ROCK -> R.string.st_ev_rock
        TimelineKind.DEVICE_EVENT -> R.string.st_ev_device
        TimelineKind.ACK -> R.string.st_ev_ack
        TimelineKind.DRIVE -> R.string.st_ev_drive
        TimelineKind.REVISIT -> R.string.st_ev_revisit
        TimelineKind.IMPORTED -> R.string.st_ev_imported
        TimelineKind.PEAK -> R.string.st_ev_peak
        TimelineKind.HIDDEN, TimelineKind.OTHER -> R.string.st_ev_other
    },
)

/** The detail line of a timeline row. Detector event names are localized; raw keys are never shown. */
@Composable
private fun timelineDetail(kind: TimelineKind, detail: String): String? {
    val known = DeviceEventLabels.resFor(detail)
    return when {
        known != null -> stringResource(known)
        kind == TimelineKind.DEVICE_EVENT -> null
        // An alarm's recorded device name that is not known (or any enum-style key) stays hidden instead of leaking.
        kind == TimelineKind.ALARM && detail.all { it.isUpperCase() || it.isDigit() || it == '_' } -> null
        else -> detail
    }
}

@Composable
private fun TimelineBlock(events: List<TimelineEvent>, display: SessionsDisplay, onOpenFind: (Long) -> Unit) {
    if (events.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    SectionTitle(stringResource(R.string.st_timeline_title))
    val shown = if (expanded || events.size <= COLLAPSED_EVENTS) events else events.take(COLLAPSED_EVENTS)
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp).animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())) {
            shown.forEachIndexed { i, e ->
                val accent = if (e.level >= AlarmLevel.NOTICE) LevelColors.of(e.level) else MaterialTheme.colorScheme.secondary
                val row = Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                Surface(
                    onClick = { e.findId?.let(onOpenFind) },
                    enabled = e.findId != null,
                    color = Color.Transparent,
                    modifier = row,
                ) {
                    Row(Modifier.padding(horizontal = 14.dp).semantics(mergeDescendants = true) {}) {
                        Text(
                            SessionFormat.time(e.wallMs, locale, zone),
                            style = MaterialTheme.typography.labelLarge.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(64.dp).padding(top = 10.dp),
                            maxLines = 1,
                        )
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxHeight()) {
                            Box(Modifier.width(2.dp).height(6.dp).background(if (i == 0) Color.Transparent else MaterialTheme.colorScheme.outlineVariant))
                            Box(
                                Modifier.size(28.dp).background(accent.copy(alpha = 0.16f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) { Icon(timelineIcon(e.kind), null, Modifier.size(16.dp), tint = accent) }
                            Box(Modifier.width(2.dp).weight(1f).background(if (i == shown.lastIndex) Color.Transparent else MaterialTheme.colorScheme.outlineVariant))
                        }
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f).padding(top = 8.dp, bottom = 10.dp)) {
                            Text(timelineLabel(e.kind), style = MaterialTheme.typography.bodyLarge)
                            val detail = listOfNotNull(
                                e.doseRate?.let { SessionFormat.doseRateWithUnit(it, locale, display.doseUnit) },
                                e.detail?.takeIf { it.isNotBlank() }?.let { d -> timelineDetail(e.kind, d) },
                            ).joinToString(" · ")
                            if (detail.isNotEmpty()) {
                                Text(detail, style = MaterialTheme.typography.bodySmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            if (events.size > COLLAPSED_EVENTS) {
                FtTonalButton(onClick = { expanded = !expanded }, modifier = Modifier.padding(start = 82.dp)) {
                    Text(if (expanded) stringResource(R.string.st_show_fewer_events) else stringResource(R.string.st_show_all_events, events.size))
                }
            }
        }
    }
}

private const val COLLAPSED_EVENTS = 6

@Composable
private fun NoteAndActions(h: SessionHeader, onExport: () -> Unit, onZhava: () -> Unit) {
    if (h.note.isNotBlank()) {
        SectionTitle(stringResource(R.string.st_note))
        Text(h.note, style = MaterialTheme.typography.bodyLarge)
    }
    Spacer(Modifier.height(20.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        FilledTonalButton(onClick = onExport, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
            Icon(Icons.Rounded.IosShare, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.st_export), maxLines = 1)
        }
        OutlinedButton(onClick = onZhava, modifier = Modifier.weight(1.4f).heightIn(min = 52.dp)) {
            Icon(Icons.Rounded.Radar, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.st_share_zhava), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Display title of a find: its name or "Find 23 Dec 14:05". */
@Composable
fun findTitle(f: FindItem): String = f.name.trim().ifEmpty {
    stringResource(R.string.st_find_fallback, SessionFormat.shortDay(f.wallMs, currentLocale(), LocalDisplayZone.current))
}
