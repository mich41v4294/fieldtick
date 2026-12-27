package app.fieldtick.sessions.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import app.fieldtick.designsystem.ftHorizontalEdgeFade
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.Catalogue
import app.fieldtick.sessions.model.CatalogueControls
import app.fieldtick.sessions.model.CatalogueItem
import app.fieldtick.sessions.model.Lists
import app.fieldtick.sessions.model.RockOrder
import app.fieldtick.sessions.model.RockRankingUiState
import app.fieldtick.sessions.model.RockUi
import app.fieldtick.sessions.model.RocksView
import app.fieldtick.sessions.model.SpectrumCurve
import app.fieldtick.sessions.sheet.MineralSheetRequest
import app.fieldtick.sessions.photo.PhotoImage
import app.fieldtick.sessions.ui.common.EmptyState
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import app.fieldtick.designsystem.FtTonalButton

/** Callbacks of [RockRankingScreen]. */
@Stable
interface RockRankingActions {
    fun onOrderChange(order: RockOrder) {}
    fun onOnlySettledChange(onlySettled: Boolean) {}
    fun onOnlyStandardChange(onlyStandard: Boolean) {}

    /** Tapped a measurement linked to a find. */
    fun onOpenFind(findId: Long) {}

    /** Tapped a peer tab of the Records destination (Sessions / Rocks / Finds). */
    fun onTabSelected(tab: RecordsTab) {}

    /** "Start rock measurement" in the empty state: opens the standard rock measurement wizard. */
    fun onStartRockMeasurement() {}

    /** "How to measure a rock" in the empty state. */
    fun onOpenRockHelp() {}

    /** Ranking / Catalogue switch of the Rocks tab. */
    fun onViewChange(view: RocksView) {}

    /** Sort, group or filter of the catalogue changed. */
    fun onCatalogueControls(controls: CatalogueControls) {}

    /** The normalised spectrum of [item] for the compare overlay; null when it has none (or no energy scale). */
    suspend fun spectrumCurve(item: CatalogueItem): SpectrumCurve? = null

    /** Print / share / save the finished mineral sheet. */
    fun onMakeSheet(request: MineralSheetRequest) {}
}

/**
 * Rock measurements ranked by device-independent net µSv/h (score), contact dose, × background or
 * date, with score bars (and ±σ whiskers), detector, settled state and significance.
 */
@Composable
fun RockRankingScreen(state: RockRankingUiState, actions: RockRankingActions, modifier: Modifier = Modifier) {
    // Compare is a full-screen mode of the Rocks tab: it replaces the tab until closed (system Back closes it).
    var compareKeys by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var sheetFor by remember { mutableStateOf<List<CatalogueItem>?>(null) }
    val byKey = remember(state.catalogue.items) { state.catalogue.items.associateBy { it.key } }
    val compareItems = remember(compareKeys, byKey) { compareKeys.mapNotNull { byKey[it] } }
    val comparing = compareItems.size in Catalogue.MIN_COMPARE..Catalogue.MAX_COMPARE
    LaunchedEffect(comparing, compareKeys, state.catalogue.loading) {
        if (!comparing && compareKeys.isNotEmpty() && !state.catalogue.loading) compareKeys = emptyList()
    }
    if (comparing) {
        RockCompareScreen(compareItems, state.display, actions, onClose = { compareKeys = emptyList() }, onSheet = { sheetFor = it }, modifier = modifier)
    } else {
        RockRankingScaffold(state, actions, modifier, onCompare = { compareKeys = it }, onSheet = { sheetFor = it })
    }
    sheetFor?.let { items ->
        MineralSheetSheet(
            items, state.display,
            onRequest = { actions.onMakeSheet(it); sheetFor = null },
            onDismiss = { sheetFor = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RockRankingScaffold(
    state: RockRankingUiState,
    actions: RockRankingActions,
    modifier: Modifier,
    onCompare: (List<String>) -> Unit,
    onSheet: (List<CatalogueItem>) -> Unit,
) {
    var selection by rememberSaveable { mutableStateOf<List<String>?>(null) }
    val catalogueView = state.view == RocksView.CATALOGUE
    // Selection only exists in the catalogue; leaving the view or losing the items drops it.
    val picked = remember(selection, state.catalogue.items) { selection.orEmpty().mapNotNull { k -> state.catalogue.items.firstOrNull { it.key == k } } }
    val sections = remember(state.rocks, state.order, state.onlySettled, state.onlyStandard) {
        Lists.rockSections(state.rocks, state.order, state.onlySettled, state.onlyStandard)
    }
    val rocks = sections.flatMap { it.rocks }
    val hidden = if (state.onlyStandard) Lists.sortRocks(state.rocks, state.order, state.onlySettled).size - rocks.size else 0
    // Bars scale to the best *comparable* result: no-background rocks ("net" is really gross) don't set the scale.
    val scaleSet = if (state.order == RockOrder.SCORE || state.order == RockOrder.NEWEST) rocks.filter { it.backgroundKnown }.ifEmpty { rocks } else rocks
    val best = scaleSet.maxOfOrNull { barValue(it, state.order) } ?: 0.0
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    // "Measure rock" stays on screen once there are rocks (the empty states carry their own start button).
    val showMeasureFab = !(catalogueView && selection != null) && (if (catalogueView) state.catalogue.items.isNotEmpty() else state.rocks.isNotEmpty())
    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        floatingActionButton = {
            if (showMeasureFab) {
                androidx.compose.material3.ExtendedFloatingActionButton(
                    onClick = actions::onStartRockMeasurement,
                    icon = { Icon(Icons.Rounded.Add, null) },
                    text = { Text(stringResource(R.string.st_rocks_measure), maxLines = 1) },
                )
            }
        },
        topBar = {
            Column {
                if (catalogueView && selection != null) {
                    AdaptiveTopAppBar(
                        title = { Text(stringResource(R.string.st_cat_selected, picked.size)) },
                        navigationIcon = {
                            IconButton(onClick = { selection = null }) { Icon(Icons.Rounded.Close, stringResource(R.string.st_cat_selection_clear)) }
                        },
                        actions = {
                            androidx.compose.material3.FilledTonalButton(onClick = { onSheet(picked) }, enabled = picked.isNotEmpty()) { Text(stringResource(R.string.st_cat_sheet), maxLines = 1) }
                            Spacer(Modifier.size(8.dp))
                            Button(
                                onClick = { onCompare(picked.map { it.key }); selection = null },
                                enabled = picked.size in Catalogue.MIN_COMPARE..Catalogue.MAX_COMPARE,
                            ) { Text(stringResource(R.string.st_cat_compare), maxLines = 1) }
                            Spacer(Modifier.size(8.dp))
                        },
                        scrollBehavior = scroll,
                    )
                } else {
                    AdaptiveTopAppBar(
                        large = true,
                        title = { Text(stringResource(if (catalogueView) R.string.st_cat_title else R.string.st_rocks_title)) },
                        scrollBehavior = scroll,
                    )
                }
                RecordsTabRow(RecordsTab.ROCKS, actions::onTabSelected)
            }
        },
    ) { padding ->
        val toggle: @Composable () -> Unit = { RocksViewToggle(state.view, actions::onViewChange) }
        if (catalogueView) {
            androidx.activity.compose.BackHandler(enabled = selection != null) { selection = null }
            RockCatalogueGrid(
                state = state.catalogue,
                display = state.display,
                selection = selection,
                onSelectionChange = { selection = it },
                padding = padding,
                toggle = toggle,
                onControls = actions::onCatalogueControls,
                onOpenFind = actions::onOpenFind,
                onStartRockMeasurement = actions::onStartRockMeasurement,
                bottomExtra = if (showMeasureFab) 72.dp else 0.dp,
                onPrintAll = onSheet,
            )
            return@Scaffold
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(340.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + if (showMeasureFab) 96.dp else 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "rock-view") { toggle() }
            item(span = { GridItemSpan(maxLineSpan) }, key = "rock-sort") { RockChips(state, actions) }
            when {
                state.loading && state.rocks.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
                }
                rocks.isEmpty() && hidden > 0 -> item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(
                        Icons.Rounded.Verified,
                        stringResource(R.string.st_rocks_no_standard_title),
                        stringResource(R.string.st_rocks_hidden_non_standard, hidden),
                        action = { FtTonalButton(onClick = { actions.onOnlyStandardChange(false) }) { Text(stringResource(R.string.st_rocks_show_all)) } },
                    )
                }
                rocks.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(
                        Icons.Rounded.Diamond,
                        stringResource(R.string.st_rocks_empty_title),
                        stringResource(R.string.st_rocks_empty_body),
                        action = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Button(onClick = actions::onStartRockMeasurement) { Text(stringResource(R.string.st_rocks_start)) }
                                FtTonalButton(onClick = actions::onOpenRockHelp) { Text(stringResource(R.string.st_rocks_how_to)) }
                            }
                        },
                    )
                }
            }
            for (section in sections) {
                section.geometry?.let { g ->
                    item(key = "section-$g", span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            stringResource(if (g == Lists.GEOMETRY_OUTCROP) R.string.st_rock_geometry_outcrops else R.string.st_rock_geometry_specimens),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 8.dp, start = 4.dp).semantics { heading() },
                        )
                    }
                }
                // Ranks restart per section: specimens and outcrops are separate leaderboards.
                items(section.rocks.withIndex().toList(), key = { it.value.id }) { (i, r) ->
                    RockRow(
                        rock = r,
                        rank = i + 1,
                        order = state.order,
                        fraction = Lists.barFraction(barValue(r, state.order), best),
                        best = best,
                        doseUnit = state.display.doseUnit,
                        onClick = r.findId?.let { id -> { actions.onOpenFind(id) } },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }
}

private fun barValue(r: RockUi, order: RockOrder): Double = when (order) {
    RockOrder.SCORE, RockOrder.NEWEST -> r.netMicroSvH
    RockOrder.CONTACT_DOSE -> r.contactMicroSvH
    RockOrder.RATIO -> r.ratio ?: 0.0
}

/** Ranking (leaderboard) or Catalogue (photo grid): two views of the same rock measurements. */
@Composable
internal fun RocksViewToggle(view: RocksView, onChange: (RocksView) -> Unit, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.st_cat_view_cd)
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth().semantics { contentDescription = description }) {
        RocksView.entries.forEachIndexed { i, v ->
            SegmentedButton(
                selected = view == v,
                onClick = { onChange(v) },
                shape = SegmentedButtonDefaults.itemShape(i, RocksView.entries.size),
            ) { Text(stringResource(if (v == RocksView.RANKING) R.string.st_cat_view_ranking else R.string.st_cat_view_catalogue), maxLines = 1) }
        }
    }
}

@Composable
private fun RockChips(state: RockRankingUiState, actions: RockRankingActions) {
    val chipState = rememberLazyListState()
    LazyRow(state = chipState, modifier = Modifier.ftHorizontalEdgeFade(chipState), horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
        items(RockOrder.entries) { o ->
            FilterChip(
                selected = state.order == o,
                onClick = { actions.onOrderChange(o) },
                label = {
                    Text(
                        stringResource(
                            when (o) {
                                RockOrder.SCORE -> R.string.st_rock_sort_score
                                RockOrder.CONTACT_DOSE -> R.string.st_rock_sort_contact
                                RockOrder.RATIO -> R.string.st_rock_sort_ratio
                                RockOrder.NEWEST -> R.string.st_rock_sort_newest
                            },
                            state.display.doseUnit.label,
                        ),
                    )
                },
                leadingIcon = if (state.order == o) ({ Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
            )
        }
        item { VerticalDivider(Modifier.height(32.dp).padding(horizontal = 4.dp)) }
        item {
            FilterChip(
                selected = state.onlyStandard,
                onClick = { actions.onOnlyStandardChange(!state.onlyStandard) },
                label = { Text(stringResource(R.string.st_rocks_only_standard)) },
                leadingIcon = { Icon(Icons.Rounded.Verified, null, Modifier.size(FilterChipDefaults.IconSize)) },
            )
        }
        item {
            FilterChip(
                selected = state.onlySettled,
                onClick = { actions.onOnlySettledChange(!state.onlySettled) },
                label = { Text(stringResource(R.string.st_rocks_only_settled)) },
                leadingIcon = { Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RockRow(
    rock: RockUi,
    rank: Int,
    order: RockOrder,
    fraction: Float,
    best: Double,
    doseUnit: DoseRateUnit,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    // Contact dose has no background-subtraction uncertainty of its own. In particular, do not
    // attach the net measurement's σ to a different, gross contact value.
    val contactDose = order == RockOrder.CONTACT_DOSE
    val metricValue = if (contactDose) rock.contactMicroSvH else rock.netMicroSvH
    val metricSigma = if (contactDose) 0.0 else rock.netMicroSvHSigma
    val metricLabel = stringResource(if (contactDose) R.string.st_rock_contact_dose else R.string.st_rock_net_dose)
    val content: @Composable () -> Unit = {
        Row(Modifier.padding(12.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            // Rank in an expressive shape; the podium gets bolder shapes.
            val shape = when (rank) {
                1 -> MaterialShapes.Sunny
                2 -> MaterialShapes.Cookie7Sided
                3 -> MaterialShapes.Cookie6Sided
                else -> MaterialShapes.Circle
            }.toShape()
            val podium = rank <= 3 && order != RockOrder.NEWEST
            Box(
                Modifier.size(44.dp).background(
                    if (podium) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape,
                ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "$rank",
                    style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
                    color = if (podium) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.size(12.dp))
            if (rock.findPhoto != null) {
                PhotoImage(rock.findPhoto, null, Modifier.size(56.dp).clip(MaterialTheme.shapes.medium), maxSidePx = 200)
            } else {
                Box(
                    Modifier.size(56.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.medium),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Diamond, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                androidx.compose.foundation.layout.FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        rock.findName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.st_rock_unnamed, SessionFormat.shortDay(rock.wallMs, locale, zone)),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    RockStateChip(rock)
                }
                Text(
                    metricLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.Bottom) {
                    Text(
                        SessionFormat.withSigma(metricValue, metricSigma, locale, doseUnit),
                        style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                    Text(doseUnit.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 2.dp, end = 6.dp), softWrap = false)
                    Text(SessionFormat.ratio(rock.ratio, locale), style = MaterialTheme.typography.labelLarge.tabular(), modifier = Modifier.padding(bottom = 1.dp))
                }
                ScoreBar(fraction, if (order == RockOrder.SCORE || order == RockOrder.NEWEST) rock.netMicroSvHSigma else 0.0, best)
                Text(
                    listOf(
                        rock.deviceModel.ifBlank { "?" },
                        SessionFormat.sigma(rock.significance, locale),
                        rock.geometry?.let { stringResource(if (it == Lists.GEOMETRY_OUTCROP) R.string.st_rock_geometry_outcrop else R.string.st_rock_geometry_specimen) },
                        SessionFormat.duration((rock.durationS * 1000).toLong()),
                        SessionFormat.date(rock.wallMs, locale, zone),
                    ).filterNotNull().joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    if (onClick != null) {
        Surface(onClick = onClick, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier.fillMaxWidth()) { content() }
    } else {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier.fillMaxWidth()) { content() }
    }
}

/** Bar relative to the best in the list, with a ±1σ whisker when known. */
@Composable
private fun ScoreBar(fraction: Float, sigma: Double, best: Double) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val fill = MaterialTheme.colorScheme.tertiary
    val whisker = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
    Canvas(Modifier.fillMaxWidth().height(8.dp)) {
        val w = size.width
        val h = size.height
        drawRoundRect(track, Offset.Zero, Size(w, h), CornerRadius(h / 2))
        val end = (w * fraction).coerceAtLeast(if (fraction > 0) h else 0f)
        if (end > 0) drawRoundRect(fill, Offset.Zero, Size(end, h), CornerRadius(h / 2))
        if (sigma > 0 && best > 0 && fraction > 0) {
            val s = (sigma / best * w).toFloat()
            drawLine(whisker, Offset((end - s).coerceAtLeast(0f), h / 2), Offset((end + s).coerceAtMost(w), h / 2), 2.dp.toPx())
        }
    }
}
