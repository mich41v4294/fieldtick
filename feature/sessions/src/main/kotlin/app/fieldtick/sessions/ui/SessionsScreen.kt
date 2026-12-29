package app.fieldtick.sessions.ui

import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtSnackbarHost
import androidx.compose.animation.animateContentSize
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import app.fieldtick.designsystem.onSecondaryClick
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import app.fieldtick.designsystem.ftHorizontalEdgeFade
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Hiking
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.Lists
import app.fieldtick.sessions.model.SessionFilter
import app.fieldtick.sessions.model.SessionListItem
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.model.SessionsUiState
import app.fieldtick.sessions.ui.common.EmptyState
import app.fieldtick.sessions.ui.common.LevelShape
import app.fieldtick.sessions.ui.common.OriginBadge
import app.fieldtick.sessions.ui.common.PrivacyIcon
import app.fieldtick.sessions.ui.common.RecordingPill
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.levelContentColor
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import kotlinx.coroutines.launch
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/** Callbacks of [SessionsScreen]; every method has a no-op default. */
@Stable
interface SessionsActions {
    fun onOpen(id: Long) {}
    fun onQueryChange(query: String) {}
    fun onFilterChange(filter: SessionFilter) {}
    fun onRename(id: Long, name: String, note: String) {}
    fun onSetPrivate(id: Long, isPrivate: Boolean) {}

    /** Called after the undo window has passed (or the screen left). Never called for the active session. */
    fun onDelete(id: Long, deleteFinds: Boolean) {}
    fun onExport(id: Long) {}

    /** "Share trip…" for one or several sessions (multi-select, or the export sheet). Opens the trip options sheet. */
    fun onShareTrip(ids: List<Long>) {}

    /** Tapped a peer tab of the Records destination (Sessions / Rocks / Finds). */
    fun onTabSelected(tab: RecordsTab) {}

    /** Opens the personal dose log (totals per day, month and year). */
    fun onOpenDoseLog() {}
}

/** Display title of a session: its name or "Walk Wed 23 Dec". */
@Composable
fun sessionTitle(name: String, startWallMs: Long): String =
    name.trim().ifEmpty {
        stringResource(R.string.st_session_fallback, SessionFormat.shortDay(startWallMs, currentLocale(), LocalDisplayZone.current))
    }

/**
 * List of recorded walks, grouped by month, with search, quick filters, swipe-to-delete with undo,
 * rename and privacy actions.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
fun SessionsScreen(
    state: SessionsUiState,
    actions: SessionsActions,
    modifier: Modifier = Modifier,
) {
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val res = LocalResources.current
    val currentActions by rememberUpdatedState(actions)

    // Deletions wait for the undo window; committed on timeout or when the screen goes away.
    var pending by remember { mutableStateOf(mapOf<Long, Boolean>()) }
    val committed = remember { HashSet<Long>() }
    fun commit(id: Long, finds: Boolean) {
        if (committed.add(id)) currentActions.onDelete(id, finds)
    }
    val pendingNow by rememberUpdatedState(pending)
    DisposableEffect(Unit) {
        onDispose { pendingNow.forEach { (id, f) -> commit(id, f) } }
    }
    fun requestDelete(item: SessionListItem, deleteFinds: Boolean) {
        if (item.isActive) {
            scope.launch { snackbar.showSnackbar(res.getString(R.string.st_cannot_delete_active)) }
            return
        }
        pending = pending + (item.id to deleteFinds)
        scope.launch {
            val r = snackbar.showSnackbar(
                res.getString(R.string.st_session_deleted),
                actionLabel = res.getString(R.string.st_undo),
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            if (r == SnackbarResult.ActionPerformed) pending = pending - item.id else commit(item.id, deleteFinds)
        }
    }

    val filtered = remember(state.items, state.query, state.filter, locale, zone) {
        Lists.filterSessions(state.items, state.query, state.filter, locale, zone)
    }
    val visible = filtered.filter { it.id !in pending }
    // Sessions waiting in the undo window already count as gone: header and empty states follow what is shown.
    val remainingCount = state.items.count { it.id !in pending }
    val sections = remember(visible, locale, zone) { Lists.groupByMonth(visible, locale, zone) }

    var renaming by remember { mutableStateOf<SessionListItem?>(null) }
    var deleting by remember { mutableStateOf<SessionListItem?>(null) }

    // Multi-select (long press) → "Share trip…". Ids of sessions that vanished (deleted) drop out by themselves.
    var selection by rememberSaveable { mutableStateOf<Set<Long>>(emptySet()) }
    val selected = remember(selection, state.items, pending) { selection.filter { id -> state.items.any { it.id == id } && id !in pending } }
    val selectionMode = selected.isNotEmpty()
    BackHandler(enabled = selectionMode) { selection = emptySet() }

    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        snackbarHost = { FtSnackbarHost(snackbar) },
        topBar = {
            Column {
                if (selectionMode) {
                    AdaptiveTopAppBar(
                        title = { Text(pluralStringResource(R.plurals.st_trip_selected, selected.size, selected.size)) },
                        navigationIcon = {
                            IconButton(onClick = { selection = emptySet() }) {
                                Icon(Icons.Rounded.Close, stringResource(R.string.st_trip_cancel_selection))
                            }
                        },
                        actions = {
                            IconButton(onClick = { actions.onShareTrip(selected); selection = emptySet() }) {
                                Icon(Icons.Rounded.IosShare, stringResource(R.string.st_trip_title))
                            }
                        },
                        scrollBehavior = scroll,
                    )
                } else {
                    AdaptiveTopAppBar(
                        large = true,
                        title = { Text(stringResource(R.string.st_sessions_title), modifier = Modifier.semantics { heading() }) },
                        subtitle = {
                            // Always present once loaded, so the bar keeps the same height for an empty list.
                            if (remainingCount > 0 || !state.loading) Text(pluralStringResource(R.plurals.st_sessions_count, remainingCount, remainingCount))
                        },
                        actions = {
                            IconButton(onClick = actions::onOpenDoseLog) { Icon(Icons.Rounded.BarChart, stringResource(R.string.st_dose_log)) }
                        },
                        scrollBehavior = scroll,
                    )
                }
                RecordsTabRow(RecordsTab.SESSIONS, actions::onTabSelected)
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp),
        ) {
            item(key = "search") {
                SearchField(state.query, actions::onQueryChange, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            item(key = "filters") {
                FilterRow(state.filter, actions::onFilterChange)
            }
            when {
                state.loading && state.items.isEmpty() -> item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
                }
                remainingCount == 0 -> item(key = "empty") {
                    EmptyState(Icons.Rounded.Hiking, stringResource(R.string.st_sessions_empty_title), stringResource(R.string.st_sessions_empty_body))
                }
                visible.isEmpty() -> item(key = "nomatch") {
                    EmptyState(Icons.Rounded.SearchOff, stringResource(R.string.st_sessions_no_match_title), stringResource(R.string.st_sessions_no_match_body))
                }
            }
            for (section in sections) {
                stickyHeader(key = "h-${section.key}") {
                    Text(
                        section.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                    )
                }
                items(section.items, key = { it.id }) { item ->
                    SwipeableSessionRow(
                        item = item,
                        display = state.display,
                        onOpen = { actions.onOpen(item.id) },
                        onSwipeDelete = { requestDelete(item, false) },
                        onRename = { renaming = item },
                        onTogglePrivate = { actions.onSetPrivate(item.id, !item.isPrivate) },
                        onDelete = { if (item.isActive) requestDelete(item, false) else deleting = item },
                        onExport = { actions.onExport(item.id) },
                        selectionMode = selectionMode,
                        selected = item.id in selected,
                        onToggleSelect = { selection = if (item.id in selected) selected.toSet() - item.id else selected.toSet() + item.id },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }

    renaming?.let { s ->
        RenameDialog(
            title = stringResource(R.string.st_rename_session),
            initialName = s.name,
            initialNote = s.note,
            onDismiss = { renaming = null },
            onSave = { n, note -> actions.onRename(s.id, n, note); renaming = null },
        )
    }
    deleting?.let { s ->
        var alsoFinds by rememberSaveable { mutableStateOf(false) }
        FtAlertDialog(
            onDismissRequest = { deleting = null },
            icon = { Icon(Icons.Rounded.Delete, null) },
            title = { Text(stringResource(R.string.st_delete_session_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.st_delete_session_body))
                    if (s.findCount > 0) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 12.dp).toggleable(alsoFinds, role = Role.Checkbox, onValueChange = { alsoFinds = it }),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(alsoFinds, null, modifier = Modifier.padding(end = 12.dp))
                            Text(stringResource(R.string.st_delete_session_finds))
                        }
                    }
                }
            },
            confirmButton = {
                FtDialogConfirmButton(onClick = { requestDelete(s, alsoFinds); deleting = null }, destructive = true) { Text(stringResource(R.string.st_delete)) }
            },
            dismissButton = { FtDialogDismissButton(onClick = { deleting = null }) { Text(stringResource(R.string.st_cancel)) } },
        )
    }
}

/**
 * Medium flexible (expressive) app bar normally; a compact single-row bar when the window is short
 * (landscape phone), so content keeps most of the height.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AdaptiveTopAppBar(
    title: @Composable () -> Unit,
    subtitle: @Composable () -> Unit = {},
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    scrollBehavior: androidx.compose.material3.TopAppBarScrollBehavior,
    large: Boolean = false,
) {
    val heightDp = with(androidx.compose.ui.platform.LocalDensity.current) {
        androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height.toDp()
    }
    if (heightDp < 600.dp) {
        androidx.compose.material3.TopAppBar(
            title = {
                Column {
                    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalTextStyle provides MaterialTheme.typography.titleMedium) { title() }
                    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalTextStyle provides MaterialTheme.typography.labelMedium) { subtitle() }
                }
            },
            navigationIcon = navigationIcon,
            actions = actions,
            scrollBehavior = scrollBehavior,
        )
    } else if (large) {
        LargeFlexibleTopAppBar(
            title = title,
            subtitle = subtitle,
            navigationIcon = navigationIcon,
            actions = actions,
            scrollBehavior = scrollBehavior,
        )
    } else {
        androidx.compose.material3.MediumFlexibleTopAppBar(
            title = title,
            subtitle = subtitle,
            navigationIcon = navigationIcon,
            actions = actions,
            scrollBehavior = scrollBehavior,
        )
    }
}

@Composable
internal fun BackButton(onBack: (() -> Unit)?) {
    if (onBack != null) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.st_back))
        }
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    TextField(
        value = query,
        onValueChange = onChange,
        modifier = modifier.fillMaxWidth(),
        placeholder = { Text(stringResource(R.string.st_search_sessions)) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Rounded.Close, stringResource(R.string.st_clear_search)) }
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

@Composable
private fun FilterRow(selected: SessionFilter, onChange: (SessionFilter) -> Unit) {
    val listState = rememberLazyListState()
    LaunchedEffect(selected) { listState.animateScrollToItem(SessionFilter.entries.indexOf(selected)) }
    LazyRow(
        state = listState,
        modifier = Modifier.ftHorizontalEdgeFade(listState),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(SessionFilter.entries) { f ->
            val label = stringResource(
                when (f) {
                    SessionFilter.ALL -> R.string.st_filter_all
                    SessionFilter.WITH_FINDS -> R.string.st_filter_with_finds
                    SessionFilter.ELEVATED -> R.string.st_filter_elevated
                    SessionFilter.SHARED -> R.string.st_filter_shared
                },
            )
            FilterChip(
                selected = selected == f,
                onClick = { onChange(if (selected == f && f != SessionFilter.ALL) SessionFilter.ALL else f) },
                label = { Text(label) },
                leadingIcon = if (selected == f) {
                    { Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }
                } else {
                    null
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableSessionRow(
    item: SessionListItem,
    display: SessionsDisplay,
    onOpen: () -> Unit,
    onSwipeDelete: () -> Unit,
    onRename: () -> Unit,
    onTogglePrivate: () -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val swipe = rememberSwipeToDismissBoxState()
    val scope = rememberCoroutineScope()
    SwipeToDismissBox(
        state = swipe,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 5.dp),
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = !item.isActive && !selectionMode,
        onDismiss = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) onSwipeDelete()
            scope.launch { swipe.reset() }
        },
        backgroundContent = {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer, MaterialTheme.shapes.large).padding(horizontal = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(Icons.Rounded.Delete, stringResource(R.string.st_delete), tint = MaterialTheme.colorScheme.onErrorContainer)
            }
        },
    ) {
        SessionRow(
            item, display, onOpen, onRename, onTogglePrivate, onDelete, onExport,
            selectionMode = selectionMode, selected = selected, onToggleSelect = onToggleSelect,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionRow(
    item: SessionListItem,
    display: SessionsDisplay,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onTogglePrivate: () -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit,
    modifier: Modifier = Modifier,
    /** True while any row is selected: a tap toggles the selection instead of opening the session. */
    selectionMode: Boolean = false,
    selected: Boolean = false,
    /** Long press starts the selection (null = no selection support, e.g. previews). */
    onToggleSelect: (() -> Unit)? = null,
) {
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    var menu by remember { mutableStateOf(false) }
    val renameLabel = stringResource(R.string.st_rename)
    val privacyLabel = stringResource(if (item.isPrivate) R.string.st_make_public else R.string.st_make_private)
    val deleteLabel = stringResource(R.string.st_delete)
    val selectLabel = stringResource(R.string.st_trip_select)
    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .combinedClickable(
                role = Role.Button,
                onClick = { if (selectionMode && onToggleSelect != null) onToggleSelect() else onOpen() },
                onLongClick = onToggleSelect,
                onLongClickLabel = selectLabel,
            )
            .onSecondaryClick(enabled = onToggleSelect != null) { onToggleSelect?.invoke() }
            .semantics {
                this.selected = selected
                customActions = listOfNotNull(
                    CustomAccessibilityAction(renameLabel) { onRename(); true },
                    CustomAccessibilityAction(privacyLabel) { onTogglePrivate(); true },
                    CustomAccessibilityAction(deleteLabel) { onDelete(); true },
                    onToggleSelect?.let { toggle -> CustomAccessibilityAction(selectLabel) { toggle(); true } },
                )
            },
    ) {
        Row(Modifier.padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
            if (selectionMode) {
                Checkbox(checked = selected, onCheckedChange = null, modifier = Modifier.padding(end = 10.dp, top = 10.dp))
            }
            LevelShape(item.level, size = 44.dp)
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f).animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        sessionTitle(item.name, item.startWallMs),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.size(6.dp))
                    PrivacyIcon(item.isPrivate, Modifier.size(16.dp))
                }
                // Unbreakable segments in a flow row: wrapping happens between segments, so a separator never dangles at a line end.
                val whenParts = listOfNotNull(
                    SessionFormat.shortDay(item.startWallMs, locale, zone),
                    SessionFormat.timeRange(item.startWallMs, item.endWallMs, locale, zone),
                    item.durationMs?.let { SessionFormat.duration(it) },
                ).map { it.replace(' ', '\u00A0') }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (part in whenParts) Text(part, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.size(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (item.isActive) RecordingPill()
                    Text(
                        SessionFormat.doseRateWithUnit(item.maxDoseRate, locale, display.doseUnit) +
                            (item.maxRatio?.let { "  " + SessionFormat.ratio(it, locale) } ?: ""),
                        style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.SemiBold),
                        color = levelContentColor(item.level),
                    )
                    Metric(Icons.Rounded.DirectionsWalk, SessionFormat.distance(item.distanceM, locale))
                    Metric(null, "Σ " + SessionFormat.doseMeasure(item.sessionDoseMicroSv, locale))
                    if (item.findCount > 0) Metric(Icons.Rounded.Place, pluralStringResource(R.plurals.st_finds_count, item.findCount, item.findCount))
                    if (item.deviceModel.isNotBlank()) Metric(null, item.deviceModel)
                    item.originLabel?.let { OriginBadge(it) }
                    item.group?.let { app.fieldtick.sessions.ui.common.GroupChip(it) }
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.st_more)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(renameLabel) }, leadingIcon = { Icon(Icons.Rounded.Edit, null) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(
                        text = { Text(privacyLabel) },
                        leadingIcon = { Icon(if (item.isPrivate) Icons.Rounded.Public else Icons.Rounded.Lock, null) },
                        onClick = { menu = false; onTogglePrivate() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.st_export)) },
                        leadingIcon = { Icon(Icons.Rounded.IosShare, null) },
                        onClick = { menu = false; onExport() },
                    )
                    DropdownMenuItem(
                        text = { Text(deleteLabel) },
                        leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                        enabled = !item.isActive,
                        onClick = { menu = false; onDelete() },
                    )
                }
            }
        }
    }
}

@Composable
private fun Metric(icon: ImageVector?, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.size(3.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/** Name + note editor used for sessions and finds. */
@Composable
internal fun RenameDialog(
    title: String,
    initialName: String,
    initialNote: String,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    var note by rememberSaveable { mutableStateOf(initialNote) }
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.widthIn(max = 480.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.st_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    note, { note = it },
                    label = { Text(stringResource(R.string.st_note)) },
                    placeholder = { Text(stringResource(R.string.st_session_note_hint)) },
                    minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { FtDialogConfirmButton(onClick = { onSave(name.trim(), note.trim()) }) { Text(stringResource(R.string.st_save)) } },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.st_cancel)) } },
    )
}
