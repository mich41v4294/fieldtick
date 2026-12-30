package app.fieldtick.sessions.ui

import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtBackButton
import app.fieldtick.designsystem.FtSnackbarHost
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import app.fieldtick.model.UnitFormat
import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.MainChain
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AddAPhoto
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.export.ZhavaMista
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.sessions.R
import app.fieldtick.sessions.card.FindCardRequest
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.format.ShareText
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.FindDetailUiState
import app.fieldtick.sessions.model.FindExportFormat
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.LabelRequest
import app.fieldtick.sessions.model.PhotoRef
import app.fieldtick.sessions.model.RockUi
import app.fieldtick.sessions.photo.PhotoImage
import app.fieldtick.sessions.ui.common.LevelBadge
import app.fieldtick.sessions.ui.common.LevelShape
import app.fieldtick.sessions.ui.common.OriginBadge
import app.fieldtick.sessions.ui.common.SectionTitle
import app.fieldtick.sessions.ui.common.Stat
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.levelContentColor
import app.fieldtick.sessions.ui.common.readableColor
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.common.visibilityLabel
import app.fieldtick.data.db.FindVisibility
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import kotlinx.coroutines.launch
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

/** Callbacks of [FindDetailScreen]; all default to no-ops. */
@Stable
interface FindDetailActions : VoiceNoteActions {
    /** Isotope analysis of a stored spectrum (by id) for the label's "radiation chain" line; null = not available. */
    suspend fun spectrumChain(spectrumId: Long): app.fieldtick.signal.spectrum.MainChain? = null
    fun onBack() {}

    /** Launch `ActivityResultContracts.TakePicture` into `FileStore.newPhotoFile()`, then `FindRepository.addPhoto`. */
    fun onTakePhoto() {}

    /** Launch the photo picker; copy the picked image into the photo dir, then `addPhoto`. */
    fun onPickPhoto() {}
    fun onRemovePhoto(photo: PhotoRef) {}
    fun onRename(name: String, note: String) {}
    fun onSetPrivate(isPrivate: Boolean) {}

    /** Private / Group / Public. A change from Group to Private withdraws the find from the group. */
    fun onSetVisibility(visibility: FindVisibility) {}
    fun onBlurChange(meters: Int) {}

    /** Render with `FindCardSharing.render`, write a PNG and share it; then `FindRepository.markShared`. */
    fun onShareCard(request: FindCardRequest) {}

    /** Open [url] (Žhavá místa map); the summary is already on the clipboard. */
    fun onOpenUrl(url: String) {}
    /**
     * Export the find. A SHARE is a publish: blur by `SharingConfig.publishBlur(blurMeters, exactConfirmed)`
     * (≥ 100 m unless the user confirmed the exact location for this share) and drop private details.
     */
    fun onExport(format: FindExportFormat, target: ExportTarget, blurMeters: Int, exactConfirmed: Boolean = false) {}
    fun onNavigate() {}

    /** "Share location": the app opens its sheet (Google Maps, Mapy.cz, any map app, copy, text); it asks exact or approximate for a find. */
    fun onShareLocation() {}

    /** Render, print or share the QR label made in the label sheet. */
    fun onMakeLabels(request: LabelRequest) {}
    fun onOpenSpectrum(spectrumId: Long) {}
    fun onOpenSession(sessionId: Long) {}

    /** Starts the guided rock measurement and links its result to this find. */
    fun onStartRockMeasurement() {}

    /** Confirmed by the user; the caller deletes and navigates back. */
    fun onDelete() {}
}

/**
 * A find: photo gallery, readings, rock measurement, spectrum hint, location ([mapSlot]),
 * privacy + coordinate blur, and sharing (photo card, summary, Žhavá místa, GPX/KML).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FindDetailScreen(
    state: FindDetailUiState,
    actions: FindDetailActions,
    modifier: Modifier = Modifier,
    mapSlot: (@Composable (Modifier) -> Unit)? = null,
) {
    val f = state.find
    var menu by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var showCard by rememberSaveable { mutableStateOf(false) }
    var showZhava by rememberSaveable { mutableStateOf(false) }
    var showLabel by rememberSaveable { mutableStateOf(false) }
    var askPublished by rememberSaveable { mutableStateOf(false) }
    val guard = rememberExactLocationGuard()
    var removing by remember { mutableStateOf<PhotoRef?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copy = rememberCopier()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val locale = currentLocale()
    val zone = LocalDisplayZone.current

    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        snackbarHost = { FtSnackbarHost(snackbar) },
        topBar = {
            AdaptiveTopAppBar(
                title = { Text(f?.let { findTitle(it) } ?: stringResource(R.string.st_find_title), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                subtitle = { if (f != null) Text(SessionFormat.dateTime(f.wallMs, locale, zone), maxLines = 1) },
                navigationIcon = { FtBackButton(actions::onBack) },
                actions = {
                    if (f != null) {
                        IconButton(onClick = { editing = true }) { Icon(Icons.Rounded.Edit, stringResource(R.string.st_edit_find)) }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.st_more)) }
                            DropdownMenu(menu, { menu = false }) {
                                for (fmt in FindExportFormat.entries) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.st_export_find) + " · " + fmt.name) },
                                        leadingIcon = { Icon(Icons.Rounded.Route, null) },
                                        enabled = f.hasLocation,
                                        onClick = {
                                            menu = false
                                            guard.run(state.blurMeters) { exact -> actions.onExport(fmt, ExportTarget.SHARE, state.blurMeters, exact) }
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.st_delete)) },
                                    leadingIcon = { Icon(Icons.Rounded.Delete, null) },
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
        if (f == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { LoadingIndicator() }
            return@Scaffold
        }
        val copiedMsg = stringResource(R.string.st_copied)
        val summaryLabels = zhavaLabels()
        val onCopy = {
            guard.run(state.blurMeters) { exact ->
                copy(f.name, ShareText.findSummary(f, state.blurMeters, zone, summaryLabels, exactConfirmed = exact, doseUnit = state.display.doseUnit))
                scope.launch { snackbar.showSnackbar(copiedMsg) }
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            val wide = maxWidth >= 600.dp
            val pad = PaddingValues(start = 16.dp, end = 16.dp, bottom = padding.calculateBottomPadding() + 24.dp)
            if (wide) {
                Row(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(pad)) {
                        Gallery(f, actions, onRemove = { removing = it }, height = 240)
                        ValuesBlock(f, state, actions)
                        RockBlock(f.rock, state.otherRocks.size, state.display.doseUnit, actions::onStartRockMeasurement)
                    }
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(pad)) {
                        state.voice?.let { VoiceNotesBlock(it, actions) }
                        ShareBlock(f, onCard = { showCard = true }, onCopy = onCopy, onZhava = { showZhava = true })
                        LabelBlock(f) { showLabel = true }
                        SpectrumBlock(state, actions)
                        LocationBlock(f, mapSlot, actions)
                        PrivacyBlock(f, state.blurMeters, actions)
                        NoteBlock(f)
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pad)) {
                    Gallery(f, actions, onRemove = { removing = it }, height = 260)
                    ValuesBlock(f, state, actions)
                    state.voice?.let { VoiceNotesBlock(it, actions) }
                    ShareBlock(f, onCard = { showCard = true }, onCopy = onCopy, onZhava = { showZhava = true })
                    LabelBlock(f) { showLabel = true }
                    RockBlock(f.rock, state.otherRocks.size, state.display.doseUnit, actions::onStartRockMeasurement)
                    SpectrumBlock(state, actions)
                    LocationBlock(f, mapSlot, actions)
                    PrivacyBlock(f, state.blurMeters, actions)
                    NoteBlock(f)
                }
            }
        }
    }

    if (f != null) {
        if (showLabel) {
            LabelSheet(
                finds = listOf(f),
                display = state.display,
                onRequest = { showLabel = false; actions.onMakeLabels(it) },
                onDismiss = { showLabel = false },
                chainFor = actions::spectrumChain,
            )
        }
        val blocked = state.groupShare?.takeIf { !it.publicAllowed }?.let { stringResource(R.string.st_grp_find_blocked, it.memberName) }
        if (showCard) ShareCardSheet(f, state.display, state.blurMeters, state.placeName, actions::onShareCard, { showCard = false }, blockedMessage = blocked)
        if (showZhava) {
            val labels = zhavaLabels()
            ZhavaMistaSheet(
                blurMeters = state.blurMeters,
                onBlurChange = actions::onBlurChange,
                summary = { exact -> ShareText.findSummary(f, state.blurMeters, zone, labels, exactConfirmed = exact, doseUnit = state.display.doseUnit) },
                isPrivate = f.isPrivate,
                onOpenMap = { exact ->
                    // Never flips privacy by itself: ask once the user is back from their form.
                    actions.onOpenUrl(ShareText.zhavaUrl(f.lat, f.lon, state.blurMeters, exact))
                    if (f.isPrivate) askPublished = true
                    showZhava = false
                },
                onDismiss = { showZhava = false },
                blockedMessage = blocked,
            )
        }
        if (askPublished) {
            PublishedQuestionDialog(onMarkPublished = { actions.onSetPrivate(false) }, onDismiss = { askPublished = false })
        }
        if (editing) {
            RenameDialog(stringResource(R.string.st_edit_find), f.name, f.note, { editing = false }) { n, note ->
                actions.onRename(n, note); editing = false
            }
        }
        if (deleting) {
            FtAlertDialog(
                onDismissRequest = { deleting = false },
                icon = { Icon(Icons.Rounded.Delete, null) },
                title = { Text(stringResource(R.string.st_delete_find_title)) },
                text = { Text(stringResource(R.string.st_delete_find_body)) },
                confirmButton = { FtDialogConfirmButton(onClick = { deleting = false; actions.onDelete() }, destructive = true) { Text(stringResource(R.string.st_delete)) } },
                dismissButton = { FtDialogDismissButton(onClick = { deleting = false }) { Text(stringResource(R.string.st_cancel)) } },
            )
        }
        removing?.let { p ->
            FtAlertDialog(
                onDismissRequest = { removing = null },
                title = { Text(stringResource(R.string.st_remove_photo_title)) },
                confirmButton = { FtDialogConfirmButton(onClick = { actions.onRemovePhoto(p); removing = null }, destructive = true) { Text(stringResource(R.string.st_delete)) } },
                dismissButton = { FtDialogDismissButton(onClick = { removing = null }) { Text(stringResource(R.string.st_cancel)) } },
            )
        }
    }
}

@Composable
private fun zhavaLabels() = ZhavaMista.Labels(
    find = stringResource(R.string.st_find_title),
    background = stringResource(R.string.st_background).lowercase(currentLocale()),
    device = stringResource(R.string.st_device),
    measured = stringResource(R.string.st_sum_measured),
    location = stringResource(R.string.st_location),
    approx = stringResource(R.string.st_sum_approx),
    map = stringResource(R.string.st_map_title),
    note = stringResource(R.string.st_note),
)

@Composable
private fun Gallery(f: FindItem, actions: FindDetailActions, onRemove: (PhotoRef) -> Unit, height: Int) {
    val total = f.photos.size
    val removeButtonSize = LocalMinimumInteractiveComponentSize.current
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(top = 8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        itemsIndexed(f.photos, key = { _, p -> p.path }) { i, p ->
            Box {
                PhotoImage(
                    p, stringResource(R.string.st_photo_cd, i + 1, total),
                    (if (total == 1) Modifier.fillParentMaxWidth(0.64f) else Modifier.width(height.dp)).height(height.dp).clip(MaterialTheme.shapes.extraLarge),
                    maxSidePx = 1080,
                )
                FilledTonalIconButton(
                    onClick = { onRemove(p) },
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(removeButtonSize),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)),
                ) { Icon(Icons.Rounded.Close, stringResource(R.string.st_remove_photo), Modifier.size(18.dp)) }
            }
        }
        item(key = "add") {
            if (total == 0) {
                // No photo yet: the tile takes the whole row (no fixed width leaving a gap), buttons full width.
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillParentMaxWidth().height(height.dp),
                ) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            stringResource(R.string.st_no_photos),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        val wide = Modifier.widthIn(max = 320.dp).fillMaxWidth().heightIn(min = 48.dp)
                        FilledTonalButton(onClick = actions::onTakePhoto, modifier = wide) {
                            Icon(Icons.Rounded.AddAPhoto, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.st_take_photo), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(onClick = actions::onPickPhoto, modifier = wide) {
                            Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.st_pick_photo), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            } else {
                // Next to photos: a narrow tile of two stacked buttons, icon above a label that may wrap (no "Take…").
                Column(Modifier.height(height.dp).width(AddTileWidth), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val tall = Modifier.fillMaxWidth().weight(1f)
                    val shape = MaterialTheme.shapes.extraLarge
                    val padding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    FilledTonalButton(onClick = actions::onTakePhoto, modifier = tall, shape = shape, contentPadding = padding) {
                        AddPhotoLabel(Icons.Rounded.AddAPhoto, stringResource(R.string.st_take_photo))
                    }
                    OutlinedButton(onClick = actions::onPickPhoto, modifier = tall, shape = shape, contentPadding = padding) {
                        AddPhotoLabel(Icons.Rounded.PhotoLibrary, stringResource(R.string.st_pick_photo))
                    }
                }
            }
        }
    }
}

private val AddTileWidth = 132.dp

@Composable
private fun AddPhotoLabel(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, null, Modifier.size(24.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ValuesBlock(f: FindItem, state: FindDetailUiState, actions: FindDetailActions) {
    val locale = currentLocale()
    val unit = state.display.doseUnit
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LevelShape(f.level, size = 60.dp)
                Spacer(Modifier.size(16.dp))
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text(
                        stringResource(R.string.st_peak_dose_rate),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(verticalAlignment = Alignment.Bottom) {
                        val headline = SessionFormat.doseRateMeasure(f.headlineDoseRate, locale, unit)
                        Text(
                            if (f.hasReading) headline.value else UnitFormat.DASH,
                            style = MaterialTheme.typography.displaySmall.tabular().copy(fontWeight = FontWeight.Bold),
                            color = levelContentColor(f.level),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(if (f.hasReading) headline.unit else unit.label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
                    }
                    if (f.hasReading) {
                        LevelBadge(f.level)
                    } else {
                        Text(stringResource(R.string.st_placed_on_map), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.size(14.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat(stringResource(R.string.st_ratio), SessionFormat.ratio(f.headlineRatio, locale))
                Stat(stringResource(R.string.st_peak_cps), if (f.hasReading) SessionFormat.cps(f.peakCps, locale) else UnitFormat.DASH, unit = "cps")
                val who = whoLine(f)
                if (who.isNotBlank()) Stat(stringResource(R.string.st_device), who)
            }
            f.originLabel?.let { OriginBadge(it, Modifier.padding(top = 10.dp)) }
            f.sessionId?.let { sessionId ->
                // Keep the link available for imported/legacy rows whose session was deleted or whose
                // name is blank. The id is a stable fallback; the route still owns navigation.
                val sessionLabel = f.sessionName?.takeIf { it.isNotBlank() } ?: "#$sessionId"
                FtTonalButton(onClick = { actions.onOpenSession(sessionId) }) {
                    Text(
                        stringResource(R.string.st_session_link, sessionLabel),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShareBlock(f: FindItem, onCard: () -> Unit, onCopy: () -> Unit, onZhava: () -> Unit) {
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onCard, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Icon(Icons.Rounded.Share, null, Modifier.size(20.dp)); Spacer(Modifier.size(10.dp))
            Text(stringResource(R.string.st_share_card), style = MaterialTheme.typography.titleSmall)
        }
        // Large fonts: stack the two buttons so "Kopírovat" never breaks mid-word.
        val stacked = LocalDensity.current.fontScale > 1.15f
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (stacked) 1 else 2) {
            OutlinedButton(onClick = onCopy, modifier = (if (stacked) Modifier.fillMaxWidth() else Modifier.weight(1f)).heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp))
                Text(stringResource(R.string.st_copy_summary), maxLines = 2, textAlign = TextAlign.Center)
            }
            OutlinedButton(onClick = onZhava, enabled = f.hasLocation, modifier = (if (stacked) Modifier.fillMaxWidth() else Modifier.weight(1f)).heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.Radar, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp))
                Text(stringResource(R.string.st_open_zhava), maxLines = 2, textAlign = TextAlign.Center)
            }
        }
        if (!f.hasLocation) {
            Text(
                stringResource(R.string.st_zhava_needs_location),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The find's printed label ID and the "Make label" action (QR sample label). */
@Composable
private fun LabelBlock(f: FindItem, onMake: () -> Unit) {
    if (!app.fieldtick.qr.label.LabelContent.canLabel(f.uuid)) return
    val id = remember(f.uuid) { app.fieldtick.qr.LabelId.fromUuid(f.uuid.trim().lowercase()) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        // Large fonts: the button drops under the ID instead of squeezing it into a column of 3 characters.
        val stacked = LocalDensity.current.fontScale > 1.15f
        val button: @Composable (Modifier) -> Unit = { m ->
            FilledTonalButton(onClick = onMake, modifier = m.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.st_label_make), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        val cd = stringResource(R.string.st_label_id_cd, id)
        val idColumn: @Composable (Modifier) -> Unit = { m ->
            Column(m.semantics(mergeDescendants = true) { contentDescription = cd }) {
                Text(stringResource(R.string.st_label_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(id, style = MaterialTheme.typography.titleMedium.tabular(), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontWeight = FontWeight.Bold)
            }
        }
        if (stacked) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.QrCode2, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.size(14.dp))
                    idColumn(Modifier.weight(1f))
                }
                button(Modifier.align(Alignment.End))
            }
        } else {
            Row(Modifier.padding(start = 18.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.QrCode2, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.size(14.dp))
                idColumn(Modifier.weight(1f))
                button(Modifier)
            }
        }
    }
}

@Composable
private fun RockBlock(rock: RockUi?, older: Int, doseUnit: DoseRateUnit, onStartRockMeasurement: () -> Unit) {
    val locale = currentLocale()
    SectionTitle(stringResource(R.string.st_rock_title))
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        if (rock == null) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Diamond, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.size(12.dp))
                    Text(
                        stringResource(R.string.st_rock_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
                MeasureRockButton(onStartRockMeasurement)
            }
            return@Surface
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val large = LocalDensity.current.fontScale >= 1.5f
            // At large fonts the pairs stack into one column: two weighted columns cut the values ("1,84 ±").
            StatPair(large, verticalAlignment = Alignment.CenterVertically) {
                Stat(
                    stringResource(R.string.st_rock_net),
                    SessionFormat.withSigma(rock.netMicroSvH, rock.netMicroSvHSigma, locale, doseUnit),
                    unit = doseUnit.label,
                    emphasized = true,
                    valueColor = MaterialTheme.colorScheme.tertiary,
                    modifier = if (large) Modifier else Modifier.weight(1f),
                )
                RockStateChip(rock)
            }
            StatPair(large) {
                Stat(
                    stringResource(R.string.st_ratio),
                    rock.ratio?.let { r -> "×" + (rock.ratioSigma?.let { SessionFormat.withSigma(r, it, locale) } ?: SessionFormat.ratio(r, locale).removePrefix("×")) } ?: SessionFormat.DASH,
                    if (large) Modifier else Modifier.weight(1f),
                )
                Stat(stringResource(R.string.st_rock_significance), SessionFormat.sigma(rock.significance, locale), if (large) Modifier else Modifier.weight(1f))
            }
            StatPair(large) {
                Stat(stringResource(R.string.st_rock_gross), SessionFormat.cps(rock.grossCps, locale), if (large) Modifier else Modifier.weight(1f), unit = "cps")
                Stat(stringResource(R.string.st_rock_duration), SessionFormat.duration((rock.durationS * 1000).toLong()), if (large) Modifier else Modifier.weight(1f))
            }
            Text(
                stringResource(R.string.st_rock_net_explain),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MainChain.fromStored(rock.isotopeHint, rock.hintConfidence)?.let { chain ->
                Text(analysisLine(chain), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.st_spectrum_hint_indicative),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                stringResource(
                    R.string.st_cmp_sensitivity,
                    rock.deviceModel.ifBlank { "?" },
                    SessionFormat.cps(rock.cpsPerMicroSvH / doseUnit.fromMicroSvH(1.0), locale),
                    doseUnit.label,
                ) +
                    if (older > 0) " · " + pluralStringResource(R.plurals.st_rock_older, older, older) else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!rock.compliant) MeasureRockButton(onStartRockMeasurement)
        }
    }
}

@Composable
private fun MeasureRockButton(onStartRockMeasurement: () -> Unit) {
    FilledTonalButton(
        onClick = onStartRockMeasurement,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Icon(Icons.Rounded.Diamond, null, Modifier.size(18.dp))
        Spacer(Modifier.size(8.dp))
        Text(stringResource(R.string.st_rock_measure))
    }
}

@Composable
internal fun RockStateChip(rock: RockUi) {
    val (text, accent) = when {
        rock.compliant -> "✓ " + stringResource(R.string.st_rock_standard) to app.fieldtick.designsystem.LevelColors.calm
        !rock.backgroundKnown -> stringResource(R.string.st_rock_no_bg) to MaterialTheme.colorScheme.error
        rock.settled -> stringResource(R.string.st_rock_settled) to MaterialTheme.colorScheme.primary
        else -> stringResource(R.string.st_rock_cut_short) to MaterialTheme.colorScheme.secondary
    }
    val container = accent.copy(
        alpha = if (MaterialTheme.colorScheme.surface.luminance() < 0.4f) 0.30f else 0.14f,
    ).compositeOver(MaterialTheme.colorScheme.surfaceContainerLow)
    val content = readableColor(accent, container)
    Surface(shape = MaterialTheme.shapes.small, color = container) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = content,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun SpectrumBlock(state: FindDetailUiState, actions: FindDetailActions) {
    val s = state.spectrum ?: return
    SectionTitle(stringResource(R.string.st_spectrum))
    Surface(
        onClick = { actions.onOpenSpectrum(s.spectrumId) },
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Insights, null, tint = MaterialTheme.colorScheme.tertiary)
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                // The rock card already prints the same "Analysis: …" line when the hint was stored with the measurement.
                val analysisAbove = state.find?.rock?.let { MainChain.fromStored(it.isotopeHint, it.hintConfidence) } != null
                Text(
                    (if (analysisAbove) null else s.chain?.let { analysisLine(it) } ?: s.hint) ?: stringResource(R.string.st_spectrum_open),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    SessionFormat.duration((s.realTimeS * 1000).toLong()) + " · " + stringResource(R.string.st_spectrum_hint_indicative),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, stringResource(R.string.st_spectrum_open), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "Analysis: U-238 series · medium confidence": the main chain of the spectrum, always indicative. */
@Composable
private fun analysisLine(chain: MainChain): String {
    val res = LocalContext.current.resources
    val confidence = stringResource(
        when (chain.confidence) {
            HintConfidence.HIGH -> R.string.st_analysis_conf_high
            HintConfidence.MEDIUM -> R.string.st_analysis_conf_medium
            else -> R.string.st_analysis_conf_low
        },
    )
    return stringResource(R.string.st_analysis_line, BrotherTexts.chainName(res, chain), confidence)
}

@Composable
private fun LocationBlock(f: FindItem, mapSlot: (@Composable (Modifier) -> Unit)?, actions: FindDetailActions) {
    SectionTitle(stringResource(R.string.st_location))
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Column {
            if (f.hasLocation && mapSlot != null) {
                mapSlot(Modifier.fillMaxWidth().height(200.dp).clip(MaterialTheme.shapes.extraLarge))
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (f.hasLocation) {
                    // Coordinates get the full width so they never wrap, even at 360 dp or a large font.
                    Text(SessionFormat.latLon(f.lat!!, f.lon!!), style = MaterialTheme.typography.bodyLarge.tabular())
                    val extra = listOfNotNull(
                        f.accuracyM?.let { stringResource(R.string.st_accuracy, it.toInt().toString()) },
                        f.altitudeM?.let { "▲ ${it.toInt()} m" },
                    ).joinToString(" · ")
                    if (extra.isNotEmpty()) Text(extra, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(stringResource(R.string.st_no_location), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = actions::onNavigate, enabled = f.hasLocation, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Navigation, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.st_navigate), maxLines = 1)
                    }
                    IconButton(onClick = actions::onShareLocation, enabled = f.hasLocation, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Share, stringResource(R.string.st_share_location))
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivacyBlock(f: FindItem, blurMeters: Int, actions: FindDetailActions) {
    SectionTitle(stringResource(R.string.st_privacy))
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.st_vis_title), style = MaterialTheme.typography.labelLarge)
            val levels = FindVisibility.entries
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                levels.forEachIndexed { i, v ->
                    SegmentedButton(
                        selected = f.visibility == v,
                        onClick = { actions.onSetVisibility(v) },
                        shape = SegmentedButtonDefaults.itemShape(i, levels.size),
                        // The check on the selected segment is enough; per-level icons made "Shareable"/"Zdieľateľné" clip at 360 dp.
                        label = { Text(visibilityLabel(v), maxLines = 1, style = MaterialTheme.typography.labelMedium) },
                    )
                }
            }
            Text(
                stringResource(
                    when (f.visibility) {
                        FindVisibility.PRIVATE -> R.string.st_privacy_private_body
                        FindVisibility.GROUP -> R.string.st_privacy_group_body
                        FindVisibility.PUBLIC -> R.string.st_privacy_public_body
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(stringResource(R.string.st_blur_title), style = MaterialTheme.typography.labelLarge)
            BlurSelector(blurMeters, actions::onBlurChange)
        }
    }
}

@Composable
private fun NoteBlock(f: FindItem) {
    if (f.note.isBlank()) return
    SectionTitle(stringResource(R.string.st_note))
    Text(f.note, style = MaterialTheme.typography.bodyLarge)
}

/** Two stats side by side, or one under the other ([stacked], at large font scales). */
@Composable
private fun StatPair(stacked: Boolean, verticalAlignment: Alignment.Vertical = Alignment.Top, content: @Composable () -> Unit) {
    if (stacked) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    else Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = verticalAlignment) { content() }
}
