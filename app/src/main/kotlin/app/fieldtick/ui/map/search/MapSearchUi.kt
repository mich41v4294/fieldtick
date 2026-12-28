package app.fieldtick.ui.map.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.LocationCity
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SquareFoot
import androidx.compose.material.icons.rounded.Construction
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.community.ui.CommunityActions
import app.fieldtick.community.ui.CommunityUiState
import app.fieldtick.community.ui.SearchRow
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.geosearch.Coordinates
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.geosearch.LocalItem
import app.fieldtick.geosearch.OnlinePlace
import app.fieldtick.geosearch.OnlineResult
import app.fieldtick.geosearch.OnlineSearch
import app.fieldtick.geosearch.ResultKind
import app.fieldtick.geosearch.ResultSection
import app.fieldtick.geosearch.SearchRanking
import app.fieldtick.geosearch.SearchResult
import app.fieldtick.map.IndexedCustomLayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import app.fieldtick.designsystem.FtTonalButton

private sealed interface OnlineUi {
    data object Off : OnlineUi
    data object Idle : OnlineUi
    data object Loading : OnlineUi
    data class Done(val places: List<OnlinePlace>) : OnlineUi
    data class Failed(val offline: Boolean) : OnlineUi
}

/**
 * The Map tab's search: one field over my own data (finds, label IDs, imported waypoints, sweep areas, group members, community
 * places), an offline gazetteer (GeoNames: places, mountains, mines), online place search (Photon, when connected and allowed)
 * and typed coordinates / Plus codes. [onPick] receives a result to fly to; community rows go through [communityActions].
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun UnifiedMapSearch(
    local: List<LocalItem>,
    indexed: List<IndexedCustomLayer>,
    community: CommunityUiState,
    communityActions: CommunityActions,
    /** Reference for distances and ranking (map centre, else my position). */
    near: GeoPoint?,
    /** What may go to the online geocoder as a bias: the map centre only, never my position. */
    onlineBias: GeoPoint?,
    onlineEnabled: Boolean,
    onOnlineEnabled: (Boolean) -> Unit,
    onPick: (SearchResult) -> Unit,
    onClose: () -> Unit,
    maxResultsHeight: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val glove = LocalGloveMode.current
    var query by rememberSaveable { mutableStateOf("") }
    val recents = remember { RecentSearches(context) }
    var recent by remember { mutableStateOf(recents.load()) }
    val online = remember { MapSearchSources.online(context) }
    // The query the user submitted with the search key: only that exact text may fall back to Nominatim (no autocomplete there).
    var submitted by rememberSaveable { mutableStateOf<String?>(null) }
    val bias = remember(onlineBias) { onlineBias?.let { GeoPoint(Math.round(it.lat * 10) / 10.0, Math.round(it.lon * 10) / 10.0) } }

    val gazetteer by produceState(app.fieldtick.geosearch.Gazetteer.EMPTY) {
        value = withContext(Dispatchers.IO) { MapSearchSources.gazetteer(context) }
    }
    val q = query.trim()
    val coordinate = remember(q, near) { Coordinates.parse(q, near)?.let { SearchRanking.coordinates(it, near) } }
    val localHits = remember(q, local, near) { SearchRanking.local(local, q, near) }
    val indexedHits by produceState(emptyList<SearchResult>(), q, indexed, near) {
        value = if (q.length < 2 || indexed.isEmpty()) emptyList() else withContext(Dispatchers.IO) {
            SearchRanking.local(MapSearchSources.indexed(indexed, q), q, near, limit = 6)
        }
    }
    // Search, ranking and the "near <town>" context are computed once per result set off the main thread (never in composition).
    val placeHits by produceState(emptyList<SearchResult>(), q, gazetteer, near) {
        value = withContext(Dispatchers.Default) { SearchRanking.places(gazetteer.search(q), near, gazetteer = gazetteer) }
    }
    // Community rows come from the community layers' own search (local suggestions while typing, server on submit).
    LaunchedEffect(q, community.enabled) { if (community.enabled) communityActions.onSearchQuery(query) }
    val communityRows = remember(community.search.local) { community.search.local }

    val onlineUi by produceState<OnlineUi>(if (onlineEnabled) OnlineUi.Idle else OnlineUi.Off, q, onlineEnabled, bias, submitted) {
        if (!onlineEnabled) { value = OnlineUi.Off; return@produceState }
        val explicit = submitted == q && q.length >= 2
        if (q.length < OnlineSearch.MIN_CHARS && !explicit) { value = OnlineUi.Idle; return@produceState }
        value = OnlineUi.Loading
        val r = if (explicit) online.submit(q, bias) else online.typeAhead(q, bias)
        value = when (r) {
            null -> OnlineUi.Idle
            is OnlineResult.Ok -> OnlineUi.Done(r.places)
            is OnlineResult.Failed -> OnlineUi.Failed(r.offline)
        }
    }
    val onlineHits = remember(onlineUi, placeHits) {
        (onlineUi as? OnlineUi.Done)?.let { SearchRanking.online(it.places, placeHits, near) } ?: emptyList()
    }
    val connected = remember(onlineUi) { MapSearchSources.isOnline(context) }

    val pick: (SearchResult) -> Unit = { r ->
        recent = recents.add(if (r.section == ResultSection.COORDINATES) q else r.title)
        onPick(r)
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SearchField(
            query = query,
            onQuery = { query = it },
            onBack = onClose,
            onSubmit = {
                submitted = q
                if (community.enabled) communityActions.onSearchSubmit()
                if (coordinate != null) pick(coordinate)
            },
        )
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shadowElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            LazyColumn(Modifier.heightIn(max = maxResultsHeight), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
                val anyResult = coordinate != null || localHits.isNotEmpty() || indexedHits.isNotEmpty() || communityRows.isNotEmpty() || placeHits.isNotEmpty() || onlineHits.isNotEmpty()
                if (q.length < 2) {
                    item { EmptyState(recent, onRecent = { query = it }, onClear = { recents.clear(); recent = emptyList() }) }
                } else {
                    if (coordinate != null) {
                        item { Header(stringResource(R.string.ms_section_coordinates)) }
                        item { ResultRow(coordinate, onClick = { pick(coordinate) }, glove) }
                    }
                    val mine = localHits + indexedHits
                    if (mine.isNotEmpty() || communityRows.isNotEmpty()) {
                        item { Header(stringResource(R.string.ms_section_local)) }
                        items(mine, key = { it.key }) { r -> ResultRow(r, onClick = { pick(r) }, glove) }
                        items(communityRows.take(6), key = { "cm${it.sourceId}${it.kind}${it.id}" }) { row ->
                            CommunityResultRow(row, glove) {
                                recent = recents.add(row.title)
                                communityActions.onSearchRow(row)
                                onClose()
                            }
                        }
                    }
                    if (placeHits.isNotEmpty()) {
                        item { Header(stringResource(R.string.ms_section_places)) }
                        items(placeHits, key = { it.key }) { r -> ResultRow(r, onClick = { pick(r) }, glove) }
                    }
                    if (onlineHits.isNotEmpty()) {
                        item { Header(stringResource(R.string.ms_section_online)) }
                        items(onlineHits, key = { it.key }) { r -> ResultRow(r, onClick = { pick(r) }, glove) }
                    }
                    item { OnlineStatus(onlineUi, connected, q.length, anyResult, onSubmit = { submitted = q }) }
                }
                item { HorizontalDivider(Modifier.padding(vertical = 4.dp)) }
                item { OnlineSwitch(onlineEnabled, onOnlineEnabled) }
                item {
                    Text(
                        stringResource(R.string.ms_attribution),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, onBack: () -> Unit, onSubmit: () -> Unit) {
    val glove = LocalGloveMode.current
    val focus = remember { FocusRequester() }
    val inPreview = LocalInspectionMode.current
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth().heightIn(min = if (glove) 64.dp else 56.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = onBack, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.ms_close))
            }
            TextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text(stringResource(R.string.ms_hint), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.weight(1f).focusRequester(focus),
            )
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQuery("") }, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.ms_clear))
                }
            }
        }
    }
    if (!inPreview) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

@Composable
private fun Header(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
    )
}

@Composable
private fun EmptyState(recent: List<String>, onRecent: (String) -> Unit, onClear: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        if (recent.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ms_recent), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f).semantics { heading() })
                FtTonalButton(onClick = onClear) { Text(stringResource(R.string.ms_recent_clear)) }
            }
            for (r in recent) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { onRecent(r) }.padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(16.dp))
                    Text(r, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
        }
        Text(stringResource(R.string.ms_empty_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
        for (id in listOf(R.string.ms_example_place, R.string.ms_example_label, R.string.ms_example_coords, R.string.ms_example_plus)) {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(id), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OnlineStatus(ui: OnlineUi, connected: Boolean, queryLength: Int, anyResult: Boolean, onSubmit: () -> Unit) {
    when {
        ui is OnlineUi.Loading -> Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            LoadingIndicator(Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.ms_online_loading), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ui is OnlineUi.Failed && ui.offline || ui !is OnlineUi.Off && !connected -> Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.CloudOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.ms_offline_badge), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ui is OnlineUi.Failed -> Text(stringResource(R.string.ms_online_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        ui is OnlineUi.Idle && queryLength in 2 until OnlineSearch.MIN_CHARS -> Unit
        ui is OnlineUi.Off && !anyResult -> Text(stringResource(R.string.ms_no_results_online_off), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        !anyResult && ui is OnlineUi.Done -> Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
            Text(stringResource(R.string.ms_no_results), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FtTonalButton(onClick = onSubmit) { Text(stringResource(R.string.ms_try_again_nominatim)) }
        }
        !anyResult && ui is OnlineUi.Idle -> Text(stringResource(R.string.ms_no_results), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
    }
}

@Composable
private fun OnlineSwitch(enabled: Boolean, onChange: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().toggleable(value = enabled, role = Role.Switch, onValueChange = onChange).heightIn(min = 56.dp).padding(horizontal = 24.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ms_online_switch), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = null)
        }
        Text(stringResource(R.string.ms_online_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ResultRow(r: SearchResult, onClick: () -> Unit, glove: Boolean) {
    val kind = kindLabel(r.kind)
    val distance = r.distanceM?.let { formatDistance(it) }
    // "Village · CZ · near Ostrov · 6.1 km": the nearest larger town tells several places of one name apart.
    val near = r.near?.let { stringResource(R.string.ms_near, it) }
    val subtitle = listOfNotNull(kind, r.subtitle.takeIf { it.isNotBlank() }, near, distance).joinToString(" · ")
    val share = stringResource(R.string.ms_share)
    val goTo = stringResource(R.string.ms_go_to)
    val shareLocationSheet = app.fieldtick.ui.location.LocalShareLocation.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (glove) 64.dp else 56.dp)
            .clickable(onClickLabel = if (r.section == ResultSection.COORDINATES) goTo else null, role = Role.Button, onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KindBadge(r.kind)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (r.section == ResultSection.COORDINATES) stringResource(R.string.ms_go_to_title, r.title) else r.title,
                style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = { shareLocationSheet(app.fieldtick.ui.location.ShareLocationRequest(r.lat, r.lon, r.title)) }, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
            Icon(Icons.Rounded.Share, share, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CommunityResultRow(row: SearchRow, glove: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (glove) 64.dp else 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KindBadge(ResultKind.COMMUNITY)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(row.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(kindLabel(ResultKind.COMMUNITY), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun KindBadge(kind: ResultKind) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(40.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(kindIcon(kind), null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

private fun kindIcon(k: ResultKind): ImageVector = when (k) {
    ResultKind.COORDINATES -> Icons.Rounded.MyLocation
    ResultKind.FIND -> Icons.Rounded.Diamond
    ResultKind.SESSION -> Icons.Rounded.History
    ResultKind.AREA -> Icons.Rounded.SquareFoot
    ResultKind.WAYPOINT -> Icons.Rounded.Flag
    ResultKind.MEMBER -> Icons.Rounded.Groups
    ResultKind.COMMUNITY -> Icons.Rounded.Public
    ResultKind.CITY -> Icons.Rounded.LocationCity
    ResultKind.TOWN -> Icons.Rounded.LocationCity
    ResultKind.VILLAGE -> Icons.Rounded.Home
    ResultKind.MOUNTAIN -> Icons.Rounded.Landscape
    ResultKind.MINE -> Icons.Rounded.Construction
    ResultKind.PLACE -> Icons.Rounded.Place
}

@Composable
private fun kindLabel(k: ResultKind): String = stringResource(
    when (k) {
        ResultKind.COORDINATES -> R.string.ms_kind_coordinates
        ResultKind.FIND -> R.string.ms_kind_find
        ResultKind.SESSION -> R.string.ms_kind_session
        ResultKind.AREA -> R.string.ms_kind_area
        ResultKind.WAYPOINT -> R.string.ms_kind_waypoint
        ResultKind.MEMBER -> R.string.ms_kind_member
        ResultKind.COMMUNITY -> R.string.ms_kind_community
        ResultKind.CITY -> R.string.ms_kind_city
        ResultKind.TOWN -> R.string.ms_kind_town
        ResultKind.VILLAGE -> R.string.ms_kind_village
        ResultKind.MOUNTAIN -> R.string.ms_kind_mountain
        ResultKind.MINE -> R.string.ms_kind_mine
        ResultKind.PLACE -> R.string.ms_kind_place
    },
)

internal fun formatDistance(m: Double, locale: Locale = Locale.getDefault()): String = when {
    m < 1_000 -> String.format(locale, "%d\u00A0m", (Math.round(m / 10.0) * 10).coerceAtLeast(10))
    m < 10_000 -> String.format(locale, "%.1f\u00A0km", m / 1_000)
    else -> String.format(locale, "%d\u00A0km", Math.round(m / 1_000))
}
