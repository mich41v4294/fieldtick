package app.fieldtick.sessions.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import app.fieldtick.designsystem.onSecondaryClick
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import app.fieldtick.designsystem.ftHorizontalEdgeFade
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.UnitFormat
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.FindComparator
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.FindOrder
import app.fieldtick.sessions.model.FindsUiState
import app.fieldtick.sessions.model.LabelRequest
import app.fieldtick.sessions.model.Lists
import app.fieldtick.sessions.model.RockUi
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.photo.PhotoImage
import app.fieldtick.sessions.ui.common.EmptyState
import app.fieldtick.sessions.ui.common.LevelShape
import app.fieldtick.data.db.FindVisibility
import app.fieldtick.sessions.ui.common.VisibilityIcon
import app.fieldtick.sessions.ui.common.visibilityIcon
import app.fieldtick.sessions.ui.common.visibilityLabel
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.levelContentColor
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import app.fieldtick.designsystem.FtTonalButton

/** Callbacks of [FindsScreen]. */
@Stable
interface FindsActions {
    /** Isotope analysis of a stored spectrum (by id) for the label's "radiation chain" line; null = not available. */
    suspend fun spectrumChain(spectrumId: Long): app.fieldtick.signal.spectrum.MainChain? = null
    fun onOpen(id: Long) {}
    fun onOrderChange(order: FindOrder) {}
    /** "How to measure a rock" (standard rock protocol). */
    fun onOpenRockHelp() {}

    /** "Share trip…" for the walks (sessions) the selected finds were recorded in. Opens the trip options sheet. */
    fun onShareTrip(sessionIds: List<Long>) {}

    /** Sets Private / Group / Public on the selected finds. */
    fun onSetVisibility(ids: List<Long>, visibility: FindVisibility) {}

    /** The answer to [FindsUiState.bulkShare]. */
    fun onBulkShareChoice(choice: app.fieldtick.sessions.model.BulkShareChoice) {}

    /** Tapped a peer tab of the Records destination (Sessions / Rocks / Finds). */
    fun onTabSelected(tab: RecordsTab) {}

    /** "Scan label": open the camera scanner for a sample label's QR code. */
    fun onScanLabel() {}

    /** Render, print or share the QR labels chosen in the label sheet. */
    fun onMakeLabels(request: LabelRequest) {}
}

/**
 * Leaderboard of finds: sort by newest / peak µSv/h / × background / rock score, photo cards with
 * the rock result, and a Compare mode that puts two finds (yours vs a friend's, RC-110 vs RC-103)
 * side by side in device-independent units.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FindsScreen(state: FindsUiState, actions: FindsActions, modifier: Modifier = Modifier) {
    var compareMode by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf<Long>()) }
    var showComparison by rememberSaveable { mutableStateOf(false) }
    val sorted = remember(state.finds, state.order) { Lists.sortFinds(state.finds, state.order) }
    // Drop selections whose finds disappeared (deleted elsewhere).
    val ids = remember(state.finds) { state.finds.mapTo(HashSet()) { it.id } }
    LaunchedEffect(ids) { if (selected.any { it !in ids }) selected = selected.filter { it in ids } }
    // Multi-select (long press) → "Share trip…": shares the walks the selected finds were recorded in.
    var tripSelection by rememberSaveable { mutableStateOf<Set<Long>>(emptySet()) }
    val tripSelected = remember(tripSelection, ids) { tripSelection.filter { it in ids } }
    val tripMode = tripSelected.isNotEmpty() && !compareMode
    var showLabels by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = tripMode) { tripSelection = emptySet() }
    state.bulkShare?.let { BulkShareDialog(it, actions::onBulkShareChoice) }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            Column {
                if (tripMode) {
                    val sessionIds = state.finds.filter { it.id in tripSelected }.mapNotNull { it.sessionId }.distinct()
                    AdaptiveTopAppBar(
                        title = { Text(pluralStringResource(R.plurals.st_trip_selected, tripSelected.size, tripSelected.size)) },
                        navigationIcon = {
                            IconButton(onClick = { tripSelection = emptySet() }) {
                                Icon(Icons.Rounded.Close, stringResource(R.string.st_trip_cancel_selection))
                            }
                        },
                        actions = {
                            var visMenu by remember { mutableStateOf(false) }
                            Box {
                                IconButton(onClick = { visMenu = true }) {
                                    Icon(Icons.Rounded.Visibility, stringResource(R.string.st_vis_set_action))
                                }
                                DropdownMenu(expanded = visMenu, onDismissRequest = { visMenu = false }) {
                                    for (v in FindVisibility.entries) {
                                        DropdownMenuItem(
                                            text = { Text(visibilityLabel(v)) },
                                            leadingIcon = { Icon(visibilityIcon(v), null) },
                                            onClick = {
                                                visMenu = false
                                                actions.onSetVisibility(tripSelected.toList(), v)
                                                tripSelection = emptySet()
                                            },
                                        )
                                    }
                                }
                            }
                            // Finds placed on the map outside a walk have no session to share.
                            IconButton(onClick = { showLabels = true }) {
                                Icon(Icons.Rounded.QrCode2, stringResource(R.string.st_labels_action))
                            }
                            IconButton(onClick = { actions.onShareTrip(sessionIds); tripSelection = emptySet() }, enabled = sessionIds.isNotEmpty()) {
                                Icon(Icons.Rounded.IosShare, stringResource(R.string.st_trip_title))
                            }
                        },
                        scrollBehavior = scroll,
                    )
                } else AdaptiveTopAppBar(
                    large = true,
                    title = { Text(stringResource(R.string.st_finds_leaderboard)) },
                    subtitle = {
                        if (state.finds.isNotEmpty() || !state.loading) Text(pluralStringResource(R.plurals.st_finds_count, state.finds.size, state.finds.size))
                    },
                    actions = {
                        IconButton(onClick = actions::onScanLabel) { Icon(Icons.Rounded.QrCodeScanner, stringResource(R.string.st_scan_label)) }
                        IconToggleButton(
                            checked = compareMode,
                            onCheckedChange = { compareMode = it; if (!it) selected = emptyList() },
                            enabled = state.finds.size >= 2,
                        ) {
                            Icon(Icons.Rounded.CompareArrows, stringResource(if (compareMode) R.string.st_exit_compare else R.string.st_compare))
                        }
                        IconButton(onClick = actions::onOpenRockHelp) { Icon(Icons.AutoMirrored.Rounded.HelpOutline, stringResource(R.string.st_rock_help)) }
                    },
                    scrollBehavior = scroll,
                )
                RecordsTabRow(RecordsTab.FINDS, actions::onTabSelected)
            }
        },
        bottomBar = {
            AnimatedVisibility(
                compareMode,
                enter = slideInVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) { it },
                exit = slideOutVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { it },
            ) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp) {
                    Row(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (selected.isEmpty()) stringResource(R.string.st_compare_hint) else stringResource(R.string.st_compare_selected, selected.size),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                        )
                        Button(onClick = { showComparison = true }, enabled = selected.size == 2) {
                            Icon(Icons.Rounded.CompareArrows, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.st_compare_action))
                        }
                    }
                }
            }
        },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(340.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (state.finds.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }, key = "sort") { SortChips(state.order, state.display.doseUnit, actions::onOrderChange) }
            when {
                state.loading && state.finds.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
                }
                state.finds.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(Icons.Rounded.Place, stringResource(R.string.st_finds_empty_title), stringResource(R.string.st_finds_empty_body))
                }
            }
            items(sorted.withIndex().toList(), key = { it.value.id }) { (i, f) ->
                val isSel = f.id in selected
                FindCardRow(
                    find = f,
                    rank = if (Lists.isRanked(f, state.order)) i + 1 else null,
                    display = state.display,
                    selecting = compareMode || tripMode,
                    selected = if (tripMode) f.id in tripSelected else isSel,
                    onLongClick = if (compareMode) null else {
                        { tripSelection = if (f.id in tripSelected) tripSelected.toSet() - f.id else tripSelected.toSet() + f.id }
                    },
                    onClick = {
                        if (tripMode) {
                            tripSelection = if (f.id in tripSelected) tripSelected.toSet() - f.id else tripSelected.toSet() + f.id
                        } else if (compareMode) {
                            selected = when {
                                isSel -> selected - f.id
                                selected.size >= 2 -> listOf(selected.last(), f.id)
                                else -> selected + f.id
                            }
                        } else {
                            actions.onOpen(f.id)
                        }
                    },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }

    if (showLabels) {
        LabelSheet(
            finds = sorted.filter { it.id in tripSelected },
            display = state.display,
            onRequest = { showLabels = false; tripSelection = emptySet(); actions.onMakeLabels(it) },
            onDismiss = { showLabels = false },
            chainFor = actions::spectrumChain,
        )
    }

    val a = state.finds.firstOrNull { it.id == selected.getOrNull(0) }
    val b = state.finds.firstOrNull { it.id == selected.getOrNull(1) }
    if (showComparison && a != null && b != null) {
        ModalBottomSheet(onDismissRequest = { showComparison = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            ComparisonContent(FindComparator.compare(a, b), state.display, Modifier.navigationBarsPadding())
        }
    }
}

@Composable
private fun SortChips(order: FindOrder, doseUnit: DoseRateUnit, onChange: (FindOrder) -> Unit) {
    // Bring the active sort into view: "Rock score" sits off-screen on a phone.
    val listState = rememberLazyListState()
    LaunchedEffect(order) { listState.animateScrollToItem(FindOrder.entries.indexOf(order)) }
    LazyRow(state = listState, modifier = Modifier.ftHorizontalEdgeFade(listState), horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
        items(FindOrder.entries) { o ->
            FilterChip(
                selected = order == o,
                onClick = { onChange(o) },
                label = {
                    Text(
                        stringResource(
                            when (o) {
                                FindOrder.NEWEST -> R.string.st_sort_newest
                                FindOrder.PEAK_DOSE -> R.string.st_sort_peak
                                FindOrder.RATIO -> R.string.st_sort_ratio
                                FindOrder.SCORE -> R.string.st_sort_score
                            },
                            doseUnit.label,
                        ),
                    )
                },
                leadingIcon = if (order == o) ({ Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
            )
        }
    }
}

/** Device/observer line: "Petr · RC-103" or "RC-110". */
@Composable
internal fun whoLine(f: FindItem): String = listOfNotNull(
    f.observer?.takeIf { it.isNotBlank() },
    f.deviceModel.ifBlank { null },
).joinToString(" · ")

/** "1.84 ± 0.06 µSv/h net · Settled". */
@Composable
internal fun rockSummary(r: RockUi, doseUnit: DoseRateUnit): String {
    val locale = currentLocale()
    val state = when {
        !r.backgroundKnown -> stringResource(R.string.st_rock_no_bg)
        r.settled -> stringResource(R.string.st_rock_settled)
        else -> stringResource(R.string.st_rock_cut_short)
    }
    // A normal space before the unit: "1,84 ± 0,06" is already one unbreakable chunk, so the unit may wrap whole.
    return SessionFormat.withSigma(r.netMicroSvH, r.netMicroSvHSigma, locale, doseUnit) + " " + SessionFormat.joinedUnit(doseUnit.label) + " · " + state
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun FindCardRow(
    find: FindItem,
    rank: Int?,
    display: SessionsDisplay,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Long press starts the "Share trip…" selection (null = not offered). */
    onLongClick: (() -> Unit)? = null,
) {
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val selectLabel = stringResource(R.string.st_trip_select)
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.secondary) else null,
        modifier = modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).combinedClickable(
            role = if (selecting) Role.Checkbox else Role.Button,
            onClick = onClick,
            onLongClick = onLongClick,
            onLongClickLabel = if (onLongClick != null) selectLabel else null,
        ).onSecondaryClick(enabled = onLongClick != null) { onLongClick?.invoke() }.semantics {
            if (selecting) {
                this.selected = selected
                role = Role.Checkbox
            }
        },
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                if (find.coverPhoto != null) {
                    PhotoImage(find.coverPhoto, null, Modifier.size(84.dp).clip(MaterialTheme.shapes.large), maxSidePx = 300)
                    if (find.photos.size > 1) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f),
                            modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp),
                        ) {
                            Row(Modifier.padding(horizontal = 5.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.PhotoLibrary, stringResource(R.string.st_photo_count, find.photos.size), Modifier.size(12.dp), tint = Color.White)
                                Text(" ${find.photos.size}", style = MaterialTheme.typography.labelSmall, color = Color.White)
                            }
                        }
                    }
                } else {
                    Box(Modifier.size(84.dp).clip(MaterialTheme.shapes.large), contentAlignment = Alignment.Center) {
                        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxSize()) {}
                        LevelShape(find.level, size = 52.dp)
                    }
                }
                if (selecting && selected) {
                    Icon(
                        Icons.Rounded.CheckCircle, null,
                        Modifier.align(Alignment.TopStart).padding(4.dp).size(24.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (rank != null) {
                        Text(
                            stringResource(R.string.st_rank, rank),
                            style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.size(6.dp))
                    }
                    Text(findTitle(find), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.size(6.dp))
                    VisibilityIcon(find.visibility, Modifier.size(16.dp))
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    val headline = SessionFormat.doseRateMeasure(find.headlineDoseRate, locale, display.doseUnit)
                    Text(
                        if (find.hasReading) headline.value else UnitFormat.DASH,
                        style = MaterialTheme.typography.headlineSmall.tabular().copy(fontWeight = FontWeight.Bold),
                        color = levelContentColor(find.level),
                    )
                    Spacer(Modifier.size(4.dp))
                    Text(if (find.hasReading) headline.unit else display.doseUnit.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp), softWrap = false, maxLines = 1)
                    find.headlineRatio?.let {
                        Spacer(Modifier.size(10.dp))
                        Text(SessionFormat.ratio(it, locale), style = MaterialTheme.typography.titleSmall.tabular(), color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(bottom = 3.dp))
                    }
                }
                find.rock?.let { r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Diamond, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.tertiary)
                        Spacer(Modifier.size(4.dp))
                        Text(rockSummary(r, display.doseUnit), style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.tertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(SessionFormat.date(find.wallMs, locale, zone), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val who = whoLine(find)
                    if (who.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (!find.observer.isNullOrBlank()) Icon(Icons.Rounded.Person, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(who, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    find.originLabel?.let { app.fieldtick.sessions.ui.common.OriginBadge(it) }
                }
            }
        }
    }
}

/**
 * A bulk Group / Public change during a group outing that would send older finds (exact positions) to the outing: Share sends
 * all, Only new sends only the finds of this outing (every level still changes here), Cancel changes nothing.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun BulkShareDialog(prompt: app.fieldtick.sessions.model.BulkSharePrompt, onChoice: (app.fieldtick.sessions.model.BulkShareChoice) -> Unit) {
    val cancel = { onChoice(app.fieldtick.sessions.model.BulkShareChoice.CANCEL) }
    AlertDialog(
        onDismissRequest = cancel,
        icon = { Icon(Icons.Rounded.Visibility, null) },
        title = { Text(stringResource(R.string.st_bulk_share_title)) },
        text = { Text(pluralStringResource(R.plurals.st_bulk_share_text, prompt.olderCount, prompt.olderCount)) },
        confirmButton = {
            // Pill buttons that wrap (large fonts, Czech/Slovak), never hide in an overflow menu: Cancel · Only new · Share.
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FtTonalButton(cancel, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.st_bulk_share_cancel)) }
                androidx.compose.material3.FilledTonalButton({ onChoice(app.fieldtick.sessions.model.BulkShareChoice.ONLY_NEW) }, Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.st_bulk_share_only_new))
                }
                Button({ onChoice(app.fieldtick.sessions.model.BulkShareChoice.SHARE_ALL) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.st_bulk_share_all)) }
            }
        },
    )
}
