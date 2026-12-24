package app.fieldtick.sessions.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.FindComparator
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.FindOrder
import app.fieldtick.sessions.model.FindsUiState
import app.fieldtick.sessions.model.Lists
import app.fieldtick.sessions.model.RockUi
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.photo.PhotoImage
import app.fieldtick.sessions.ui.common.EmptyState
import app.fieldtick.sessions.ui.common.LevelShape
import app.fieldtick.sessions.ui.common.PrivacyIcon
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.levelContentColor
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.theme.LocalDisplayZone

/** Callbacks of [FindsScreen]. */
@Stable
interface FindsActions {
    fun onBack() {}
    fun onOpen(id: Long) {}
    fun onOrderChange(order: FindOrder) {}
    fun onOpenRocks() {}
    /** "How to measure a rock" (standard rock protocol). */
    fun onOpenRockHelp() {}
    fun onOpenSessions() {}
}

/**
 * Leaderboard of finds: sort by newest / peak µSv/h / × background / rock score, photo cards with
 * the rock result, and a Compare mode that puts two finds (yours vs a friend's, RC-110 vs RC-103)
 * side by side in device-independent units.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FindsScreen(state: FindsUiState, actions: FindsActions, modifier: Modifier = Modifier, showBack: Boolean = true) {
    var compareMode by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf<Long>()) }
    var showComparison by rememberSaveable { mutableStateOf(false) }
    val sorted = remember(state.finds, state.order) { Lists.sortFinds(state.finds, state.order) }
    // Drop selections whose finds disappeared (deleted elsewhere).
    val ids = remember(state.finds) { state.finds.mapTo(HashSet()) { it.id } }
    LaunchedEffect(ids) { if (selected.any { it !in ids }) selected = selected.filter { it in ids } }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.st_finds_leaderboard)) },
                subtitle = {
                    if (state.finds.isNotEmpty()) Text(pluralStringResource(R.plurals.st_finds_count, state.finds.size, state.finds.size))
                },
                navigationIcon = { BackButton(if (showBack) actions::onBack else null) },
                actions = {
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
            item(span = { GridItemSpan(maxLineSpan) }, key = "records-destinations") {
                RecordsDestinationSelector(
                    selected = RecordsDestination.FINDS,
                    onFinds = {},
                    onSessions = actions::onOpenSessions,
                    onRocks = actions::onOpenRocks,
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "sort") { SortChips(state.order, state.display.doseUnit, actions::onOrderChange) }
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
                    selecting = compareMode,
                    selected = isSel,
                    onClick = {
                        if (compareMode) {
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
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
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
    return SessionFormat.withSigma(r.netMicroSvH, r.netMicroSvHSigma, locale, doseUnit) + " " + doseUnit.label + " · " + state
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FindCardRow(
    find: FindItem,
    rank: Int?,
    display: SessionsDisplay,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.extraLarge,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.secondary) else null,
        modifier = modifier.fillMaxWidth().semantics {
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
                    Text(findTitle(find), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.size(6.dp))
                    PrivacyIcon(find.isPrivate, Modifier.size(16.dp))
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (find.hasReading) SessionFormat.doseRate(find.headlineDoseRate, locale, display.doseUnit) else "—",
                        style = MaterialTheme.typography.headlineSmall.tabular().copy(fontWeight = FontWeight.Bold),
                        color = levelContentColor(find.level),
                    )
                    Spacer(Modifier.size(4.dp))
                    Text(display.doseUnit.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                    find.headlineRatio?.let {
                        Spacer(Modifier.size(10.dp))
                        Text(SessionFormat.ratio(it, locale), style = MaterialTheme.typography.titleSmall.tabular(), color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(bottom = 3.dp))
                    }
                }
                find.rock?.let { r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Diamond, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.tertiary)
                        Spacer(Modifier.size(4.dp))
                        Text(rockSummary(r, display.doseUnit), style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                }
            }
        }
    }
}
