package app.fieldtick.sessions.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.FilterAltOff
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.Catalogue
import app.fieldtick.sessions.model.CatalogueChain
import app.fieldtick.sessions.model.CatalogueControls
import app.fieldtick.sessions.model.CatalogueGroup
import app.fieldtick.sessions.model.CatalogueItem
import app.fieldtick.sessions.model.CatalogueSort
import app.fieldtick.sessions.model.CatalogueUiState
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.photo.PhotoImage
import app.fieldtick.sessions.sheet.MineralCards
import app.fieldtick.sessions.ui.common.EmptyState
import app.fieldtick.sessions.ui.common.VisibilityIcon
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.tabular

/*
 * The rock catalogue: a photo grid of every rock measurement with sort, filters and grouping, a selection mode for
 * compare and the printable mineral sheet. Built to stay smooth with thousands of rocks: a lazy grid with stable keys,
 * thumbnails decoded off the main thread by the shared PhotoLoader (256 / 512 px buckets, cached), and all
 * filter/sort/group work done by the pure functions in [Catalogue] once per change.
 */

/** Label text of a chain filter / group header. */
@Composable
internal fun chainLabel(c: CatalogueChain): String = stringResource(
    when (c) {
        CatalogueChain.URANIUM -> R.string.st_cat_chain_u
        CatalogueChain.THORIUM -> R.string.st_cat_chain_th
        CatalogueChain.POTASSIUM -> R.string.st_cat_chain_k
        CatalogueChain.MIXED -> R.string.st_cat_chain_mixed
        CatalogueChain.OTHER -> R.string.st_cat_chain_other
        CatalogueChain.UNKNOWN -> R.string.st_cat_chain_unknown
    },
)

@Composable
private fun sortLabel(s: CatalogueSort): String = stringResource(
    when (s) {
        CatalogueSort.SCORE -> R.string.st_cat_sort_score
        CatalogueSort.NET_DOSE -> R.string.st_cat_sort_net
        CatalogueSort.RATIO -> R.string.st_cat_sort_ratio
        CatalogueSort.NEWEST -> R.string.st_cat_sort_newest
        CatalogueSort.OLDEST -> R.string.st_cat_sort_oldest
        CatalogueSort.NAME -> R.string.st_cat_sort_name
    },
)

@Composable
private fun groupLabel(g: CatalogueGroup): String = stringResource(
    when (g) {
        CatalogueGroup.NONE -> R.string.st_cat_group_none
        CatalogueGroup.SITE -> R.string.st_cat_group_site
        CatalogueGroup.CHAIN -> R.string.st_cat_group_chain
    },
)

/** Background and content colours of a chain badge. Never the only signal: the glyph text is always shown too. */
@Composable
internal fun chainColors(c: CatalogueChain): Pair<Color, Color> {
    val s = MaterialTheme.colorScheme
    return when (c) {
        CatalogueChain.URANIUM -> s.tertiaryContainer to s.onTertiaryContainer
        CatalogueChain.THORIUM -> s.secondaryContainer to s.onSecondaryContainer
        CatalogueChain.POTASSIUM -> s.primaryContainer to s.onPrimaryContainer
        CatalogueChain.MIXED -> s.primary to s.onPrimary
        CatalogueChain.OTHER, CatalogueChain.UNKNOWN -> s.surfaceContainerHighest to s.onSurfaceVariant
    }
}

/**
 * The catalogue body of the Rocks tab as grid items of the caller's [LazyVerticalGrid] scope would be awkward (it needs
 * its own cell size), so this is a grid of its own. [toggle] is the Ranking / Catalogue switch, shown first.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun RockCatalogueGrid(
    state: CatalogueUiState,
    display: SessionsDisplay,
    /** null = not selecting; a list (possibly empty) = selection mode with those rocks picked. */
    selection: List<String>?,
    onSelectionChange: (List<String>?) -> Unit,
    padding: PaddingValues,
    toggle: @Composable () -> Unit,
    onControls: (CatalogueControls) -> Unit,
    onOpenFind: (Long) -> Unit,
    onStartRockMeasurement: () -> Unit,
    onPrintAll: (List<CatalogueItem>) -> Unit,
    modifier: Modifier = Modifier,
    /** Room kept free at the end of the grid for a floating action button. */
    bottomExtra: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val controls = state.controls
    val sections = remember(state.items, controls) { Catalogue.arrange(state.items, controls) }
    val visibleCount = remember(sections) { sections.sumOf { it.items.size } }
    val sites = remember(state.items) { Catalogue.sites(state.items) }
    val chains = remember(state.items) { Catalogue.chainCounts(state.items) }
    val selecting = selection != null
    val thumbPx = if (LocalDensity.current.density >= 2.2f) 512 else 256
    var menuOpen by remember { mutableStateOf(false) }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(150.dp),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(),
            bottom = padding.calculateBottomPadding() + (if (selecting) 96.dp else 24.dp) + bottomExtra,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "cat-toggle", contentType = "header") { toggle() }
        if (state.items.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "cat-search", contentType = "header") {
                CatalogueSearchField(controls.filter.query) { q -> onControls(controls.copy(filter = controls.filter.copy(query = q))) }
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "cat-chips", contentType = "header") {
                CatalogueChips(controls, chains, sites, onControls)
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "cat-count", contentType = "header") {
                androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                    // No weight: the count keeps its own width and the buttons wrap below it when they do not fit beside it.
                    Text(
                        if (controls.filter.active) stringResource(R.string.st_cat_count_filtered, visibleCount, state.items.size)
                        else pluralStringResource(R.plurals.st_cat_count, state.items.size, state.items.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, end = 8.dp),
                    )
                    androidx.compose.material3.FilledTonalButton(onClick = { onSelectionChange(if (selecting) null else emptyList()) }, enabled = visibleCount > 0) {
                        Text(stringResource(R.string.st_cat_select), maxLines = 1)
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }, enabled = visibleCount > 0) {
                            Icon(Icons.Rounded.MoreVert, stringResource(R.string.st_cat_more))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.st_cat_print_all)) },
                                onClick = { menuOpen = false; onPrintAll(sections.flatMap { it.items }) },
                            )
                        }
                    }
                }
            }
        }
        when {
            state.loading && state.items.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }, key = "cat-loading") {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
            }
            state.items.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }, key = "cat-empty") {
                EmptyState(
                    Icons.Rounded.Diamond,
                    stringResource(R.string.st_cat_empty_title),
                    stringResource(R.string.st_cat_empty_body),
                    action = { androidx.compose.material3.Button(onClick = onStartRockMeasurement) { Text(stringResource(R.string.st_rocks_start)) } },
                )
            }
            visibleCount == 0 -> item(span = { GridItemSpan(maxLineSpan) }, key = "cat-nomatch") {
                EmptyState(
                    Icons.Rounded.FilterAltOff,
                    stringResource(R.string.st_cat_no_match_title),
                    stringResource(R.string.st_cat_no_match_body),
                    action = {
                        androidx.compose.material3.Button(onClick = { onControls(controls.copy(filter = app.fieldtick.sessions.model.CatalogueFilter())) }) {
                            Text(stringResource(R.string.st_cat_filters_clear))
                        }
                    },
                )
            }
        }
        for (section in sections) {
            if (section.chain != null || section.site != null) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "cat-h-${section.chain ?: section.site}", contentType = "section") {
                    val name = section.chain?.let { chainLabel(it) } ?: section.site!!.ifBlank { stringResource(R.string.st_cat_no_site) }
                    Row(Modifier.padding(top = 8.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.semantics { heading() },
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            "${section.items.size}",
                            style = MaterialTheme.typography.labelLarge.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(section.items, key = { it.key }, contentType = { "rock" }) { item ->
                val picked = selection?.contains(item.key) == true
                CatalogueCard(
                    item = item,
                    display = display,
                    thumbPx = thumbPx,
                    selecting = selecting,
                    selected = picked,
                    onClick = {
                        if (selecting) onSelectionChange(toggle(selection.orEmpty(), item.key))
                        else if (item.linked) onOpenFind(item.find.id)
                    },
                    onLongClick = { onSelectionChange(toggle(selection.orEmpty(), item.key)) },
                )
            }
        }
    }
}

/** Adds [key] to the selection, or removes it. */
internal fun toggle(selection: List<String>, key: String): List<String> =
    if (key in selection) selection - key else selection + key

@Composable
private fun CatalogueSearchField(query: String, onChange: (String) -> Unit) {
    TextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text(stringResource(R.string.st_cat_search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Rounded.Close, stringResource(R.string.st_cat_search_clear)) }
        },
        singleLine = true,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

/** Sort and group menus, chain filters, "with photo", "significant only", site filter, clear. */
@Composable
private fun CatalogueChips(
    controls: CatalogueControls,
    chains: Map<CatalogueChain, Int>,
    sites: List<Pair<String, Int>>,
    onControls: (CatalogueControls) -> Unit,
) {
    val f = controls.filter
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
        item(key = "sort") {
            MenuChip(
                label = stringResource(R.string.st_cat_sort) + ": " + sortLabel(controls.sort),
                icon = Icons.Rounded.Sort,
                options = CatalogueSort.entries.map { it to sortLabel(it) },
                selected = controls.sort,
                onPick = { onControls(controls.copy(sort = it)) },
            )
        }
        item(key = "group") {
            MenuChip(
                label = stringResource(R.string.st_cat_group) + ": " + groupLabel(controls.group),
                icon = Icons.Rounded.Layers,
                options = CatalogueGroup.entries.map { it to groupLabel(it) },
                selected = controls.group,
                onPick = { onControls(controls.copy(group = it)) },
            )
        }
        if (sites.size > 1) item(key = "site") {
            val any = stringResource(R.string.st_cat_site_any)
            val all = listOf<Pair<String?, String>>(null to any) + sites.take(40).map { (s, n) -> s to "$s ($n)" }
            MenuChip(
                label = stringResource(R.string.st_cat_filter_site) + ": " + (f.site ?: any),
                icon = Icons.Rounded.Place,
                options = all,
                selected = f.site,
                onPick = { onControls(controls.copy(filter = f.copy(site = it))) },
            )
        }
        items(CatalogueChain.entries.filter { (chains[it] ?: 0) > 0 || it in f.chains }, key = { "chain-$it" }) { c ->
            val on = c in f.chains
            FilterChip(
                selected = on,
                onClick = { onControls(controls.copy(filter = f.copy(chains = if (on) f.chains - c else f.chains + c))) },
                label = { Text(chainLabel(c) + " · " + (chains[c] ?: 0)) },
                leadingIcon = if (on) ({ Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
            )
        }
        item(key = "photo") {
            FilterChip(
                selected = f.withPhotoOnly,
                onClick = { onControls(controls.copy(filter = f.copy(withPhotoOnly = !f.withPhotoOnly))) },
                label = { Text(stringResource(R.string.st_cat_filter_photo)) },
                leadingIcon = if (f.withPhotoOnly) ({ Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
            )
        }
        item(key = "significant") {
            FilterChip(
                selected = f.significantOnly,
                onClick = { onControls(controls.copy(filter = f.copy(significantOnly = !f.significantOnly))) },
                label = { Text(stringResource(R.string.st_cat_filter_significant)) },
                leadingIcon = if (f.significantOnly) ({ Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
            )
        }
        if (f.active) item(key = "clear") {
            AssistChip(
                onClick = { onControls(controls.copy(filter = app.fieldtick.sessions.model.CatalogueFilter())) },
                label = { Text(stringResource(R.string.st_cat_filters_clear)) },
                leadingIcon = { Icon(Icons.Rounded.FilterAltOff, null, Modifier.size(FilterChipDefaults.IconSize)) },
            )
        }
    }
}

/** A chip that opens a menu of [options]; the chosen one is ticked. */
@Composable
private fun <T> MenuChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    options: List<Pair<T, String>>,
    selected: T,
    onPick: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { open = true },
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(icon, null, Modifier.size(FilterChipDefaults.IconSize)) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((value, text) in options) {
                DropdownMenuItem(
                    text = { Text(text) },
                    leadingIcon = if (value == selected) ({ Icon(Icons.Rounded.Done, null) }) else null,
                    onClick = { open = false; onPick(value) },
                )
            }
        }
    }
}

/** One rock of the grid: photo (or chain glyph and value), name, value ± σ with its unit, and a short facts line. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CatalogueCard(
    item: CatalogueItem,
    display: SessionsDisplay,
    thumbPx: Int,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = currentLocale()
    val zone = app.fieldtick.sessions.ui.theme.LocalDisplayZone.current
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    val r = item.rock
    val value = remember(r, display.doseUnit, locale) {
        if (r.backgroundKnown) MineralCards.netText(r.netMicroSvH, r.netMicroSvHSigma, locale, display.doseUnit)
        else SessionFormat.doseRateWithUnit(r.contactMicroSvH, locale, display.doseUnit)
    }
    val name = remember(item, locale, zone) { MineralCards.title(res, item, locale, zone) }
    val hasPhoto = item.photo != null
    val chain = item.chain
    val facts = listOfNotNull(
        SessionFormat.ratio(r.ratio, locale).takeIf { r.ratio != null },
        SessionFormat.date(item.wallMs, locale, zone),
    ).joinToString(" · ")
    val description = stringResource(R.string.st_cat_card_cd, name, value, chainLabel(chain))
    val tileValue = remember(value) { unitOnOwnLine(value) }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .clip(MaterialTheme.shapes.large)
            .combinedClickable(
                onLongClickLabel = stringResource(R.string.st_cat_select),
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .semantics(mergeDescendants = true) {
                contentDescription = description
                role = Role.Button
                this.selected = selected
            },
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                if (hasPhoto) {
                    PhotoImage(item.photo, null, Modifier.fillMaxSize(), maxSidePx = thumbPx)
                } else {
                    ChainPlaceholder(item, tileValue, Modifier.fillMaxSize())
                }
                // The placeholder already shows the chain monogram: a second glyph badge on top of it only collides at large fonts.
                if (hasPhoto) ChainBadge(chain, Catalogue.glyph(item.mainChain), Modifier.align(Alignment.TopStart).padding(8.dp))
                Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    if (selecting) {
                        Icon(
                            if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                            null,
                            Modifier.size(28.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), CircleShape),
                            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else item.visibility?.let { v ->
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)) {
                            VisibilityIcon(v, Modifier.padding(5.dp))
                        }
                    }
                }
            }
            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (hasPhoto) {
                    TileValue(
                        tileValue,
                        style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                Text(facts, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (item.site.isNotBlank()) {
                    Text(item.site, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/**
 * A tile value as "number" + line break + "unit", with a word joiner after the slash so the unit ("μSv/h") can never
 * break inside, whatever the font scale. The unit is whatever follows the last non-breaking space.
 */
internal fun unitOnOwnLine(value: String): String {
    val i = value.lastIndexOf('\u00A0')
    val joined = value.replace("/", "/\u2060")
    if (i < 0) return joined
    val unit = value.substring(i + 1)
    return value.substring(0, i) + "\n" + unit.replace("/", "/\u2060")
}

/** A small pill with the chain glyph ("U", "Th", "K", "U+Th", "?"). */
@Composable
internal fun ChainBadge(chain: CatalogueChain, glyph: String, modifier: Modifier = Modifier) {
    val (bg, fg) = chainColors(chain)
    Surface(shape = CircleShape, color = bg, contentColor = fg, modifier = modifier) {
        Text(
            glyph,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            maxLines = 1,
        )
    }
}

/** Stand-in for a missing photo: the chain glyph in an expressive shape and the measured value, so the tile still tells the story. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChainPlaceholder(item: CatalogueItem, value: String, modifier: Modifier = Modifier) {
    val (bg, fg) = chainColors(item.chain)
    Column(
        modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // Smaller monogram at large fonts so the two value lines still fit the square tile.
        val monogram = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f) 40.dp else 64.dp
        Box(Modifier.size(monogram).background(bg, MaterialShapes.Cookie9Sided.toShape()), contentAlignment = Alignment.Center) {
            Text(
                Catalogue.glyph(item.mainChain), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = fg,
                maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 4.dp),
                autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.titleLarge.fontSize, stepSize = 0.5.sp),
            )
        }
        Spacer(Modifier.size(4.dp))
        TileValue(
            value,
            style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.tertiary,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * A tile value from [unitOnOwnLine]: the number and the unit on their own lines, each on ONE line that shrinks to the tile
 * width instead of wrapping mid-number ("0,42 ± 0,0 / 5") or running the unit off the card at large font scales.
 */
@Composable
private fun TileValue(value: String, style: androidx.compose.ui.text.TextStyle, color: androidx.compose.ui.graphics.Color, textAlign: TextAlign? = null) {
    Column(horizontalAlignment = if (textAlign == TextAlign.Center) Alignment.CenterHorizontally else Alignment.Start) {
        value.split('\n').forEach { line ->
            Text(
                line, style = style, color = color, textAlign = textAlign, maxLines = 1, softWrap = false,
                autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
            )
        }
    }
}

