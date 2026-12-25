package app.fieldtick.spectrum

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CompareArrows
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Landscape
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.SourceHint

/**
 * Saved spectrum snapshots: name, date, duration, counts, hint badge and background flag. Tap opens; the
 * compare button selects the snapshot as the overlay on the live spectrum; the overflow menu renames, marks
 * as background, exports or deletes (with confirmation). Stateless apart from open dialogs/menus.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SpectrumListScreen(state: SpectrumListUiState, actions: SpectrumListActions, modifier: Modifier = Modifier) {
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.sp_saved_spectra), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        if (state.items.isNotEmpty()) {
                            Text(
                                pluralStringResource(R.plurals.sp_snapshot_count, state.items.size, state.items.size),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = actions::onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.sp_back)) }
                },
                actions = {
                    IconButton(onClick = actions::onImport) {
                        Icon(Icons.Outlined.FileUpload, contentDescription = stringResource(R.string.sp_import_cd))
                    }
                },
            )
        },
    ) { padding ->
        when {
            state.loading && state.items.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                LoadingIndicator(Modifier.size(64.dp))
            }
            state.items.isEmpty() -> EmptyList(onImport = actions::onImport, modifier = Modifier.fillMaxSize().padding(padding))
            else -> LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(state.items, key = { it.id }) { item ->
                    SnapshotCard(
                        item = item,
                        onOpen = { actions.onOpen(item.id) },
                        onToggleCompare = { actions.onToggleCompare(item.id) },
                        onRename = { renameId = item.id },
                        onSetBackground = { actions.onSetBackground(item.id) },
                        onExport = { actions.onExport(item.id, it) },
                        onDelete = { deleteId = item.id },
                    )
                }
            }
        }
    }
    renameId?.let { id ->
        val item = state.items.firstOrNull { it.id == id }
        if (item == null) renameId = null else RenameDialog(
            current = item.name,
            onDismiss = { renameId = null },
            onRename = { renameId = null; actions.onRename(id, it) },
        )
    }
    deleteId?.let { id ->
        val item = state.items.firstOrNull { it.id == id }
        if (item == null) deleteId = null else AlertDialog(
            onDismissRequest = { deleteId = null },
            icon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
            title = { Text(stringResource(R.string.sp_delete_title, item.name)) },
            text = { Text(stringResource(if (item.isBackground) R.string.sp_delete_background_body else R.string.sp_delete_body)) },
            confirmButton = {
                TextButton(
                    onClick = { deleteId = null; actions.onDelete(id) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.sp_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text(stringResource(R.string.sp_cancel)) } },
        )
    }
}

@Composable
private fun SnapshotCard(
    item: SnapshotItem,
    onOpen: () -> Unit,
    onToggleCompare: () -> Unit,
    onRename: () -> Unit,
    onSetBackground: () -> Unit,
    onExport: (SpectrumExportFormat) -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.red + scheme.surface.green + scheme.surface.blue < 1.2f
    val selected = item.isCompared
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(24.dp),
        color = if (selected) scheme.secondaryContainer else scheme.surfaceContainer,
        border = if (selected) BorderStroke(1.5.dp, scheme.secondary) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            HintBadge(item.hint, item.confidence, dark)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    Fmt.date(item.wallMs, stringResource(R.string.sp_date_pattern), LocalConfiguration.current.locales[0]),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Text(
                    stringResource(R.string.sp_list_meta, Fmt.duration(item.durationS), countsText(item.totalCounts)) +
                        (item.device?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.isBackground || item.isCompared || item.hint != null) {
                    FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (item.isBackground) Tag(Icons.Outlined.Landscape, stringResource(R.string.sp_tag_background), scheme.tertiaryContainer, scheme.onTertiaryContainer)
                        if (item.isCompared) Tag(Icons.Outlined.CompareArrows, stringResource(R.string.sp_tag_comparing), scheme.secondary, scheme.onSecondary)
                        item.hint?.let { h ->
                            if (h != SourceHint.NONE && item.confidence != null && item.confidence != HintConfidence.INSUFFICIENT) {
                                Tag(null, stringResource(hintTitleRes(h)), scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
                                Tag(null, stringResource(confidenceRes(item.confidence)).lowercase(LocalConfiguration.current.locales[0]), Color.Transparent, scheme.onSurfaceVariant, BorderStroke(1.dp, scheme.outlineVariant))
                            }
                        }
                    }
                }
            }
            val compareState = stringResource(if (selected) R.string.sp_tag_comparing else R.string.sp_not_compared)
            IconToggleButton(
                checked = selected,
                onCheckedChange = { onToggleCompare() },
                colors = IconButtonDefaults.iconToggleButtonColors(checkedContentColor = scheme.secondary),
                modifier = Modifier.semantics { stateDescription = compareState },
            ) {
                Icon(Icons.Outlined.CompareArrows, contentDescription = stringResource(if (selected) R.string.sp_stop_comparing else R.string.sp_compare_with_live, item.name))
            }
            Overflow(item, onRename, onSetBackground, onExport, onDelete)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HintBadge(hint: SourceHint?, confidence: HintConfidence?, dark: Boolean) {
    val series = hint?.let { SpectrumColors.hintSeries(it) }
    val c = series?.let { SpectrumColors.seriesColor(it, dark) } ?: MaterialTheme.colorScheme.outline
    val weak = confidence == null || confidence == HintConfidence.INSUFFICIENT || confidence == HintConfidence.LOW
    val cd = hint?.let { stringResource(R.string.sp_hint_badge_cd, stringResource(hintTitleRes(it))) } ?: stringResource(R.string.sp_no_hint)
    Box(
        Modifier
            .size(52.dp)
            .background(c.copy(alpha = if (dark) 0.24f else 0.15f), MaterialShapes.Cookie9Sided.toShape())
            .semantics { contentDescription = cd },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (hint == null || hint == SourceHint.NONE || confidence == HintConfidence.INSUFFICIENT) "—" else Fmt.hintShort(hint),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = if (weak) c.copy(alpha = 0.7f) else c,
            maxLines = 1,
        )
    }
}

@Composable
private fun Tag(icon: androidx.compose.ui.graphics.vector.ImageVector?, text: String, container: Color, content: Color, border: BorderStroke? = null) {
    Surface(shape = CircleShape, color = container, contentColor = content, border = border) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Overflow(
    item: SnapshotItem,
    onRename: () -> Unit,
    onSetBackground: () -> Unit,
    onExport: (SpectrumExportFormat) -> Unit,
    onDelete: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.sp_more_actions, item.name)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(16.dp)) {
            DropdownMenuItem(text = { Text(stringResource(R.string.sp_rename)) }, leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, null) }, onClick = { open = false; onRename() })
            if (!item.isBackground) {
                DropdownMenuItem(text = { Text(stringResource(R.string.sp_use_as_background)) }, leadingIcon = { Icon(Icons.Outlined.Landscape, null) }, onClick = { open = false; onSetBackground() })
            }
            HorizontalDivider()
            for (f in SpectrumExportFormat.entries) {
                DropdownMenuItem(text = { Text(stringResource(R.string.sp_export_format, f.label)) }, leadingIcon = { Icon(Icons.Outlined.FileDownload, null) }, onClick = { open = false; onExport(f) })
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.sp_delete), color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
                onClick = { open = false; onDelete() },
            )
        }
    }
}

@Composable
private fun RenameDialog(current: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.DriveFileRenameOutline, contentDescription = null) },
        title = { Text(stringResource(R.string.sp_rename_title)) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.sp_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = { TextButton(onClick = { onRename(name.trim()) }, enabled = name.isNotBlank() && name.trim() != current) { Text(stringResource(R.string.sp_rename)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.sp_cancel)) } },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun EmptyList(onImport: () -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(120.dp).background(scheme.tertiaryContainer, MaterialShapes.Cookie12Sided.toShape()), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.LibraryBooks, contentDescription = null, tint = scheme.onTertiaryContainer, modifier = Modifier.size(52.dp))
        }
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.sp_list_empty_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.sp_list_empty_body),
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        OutlinedButton(onClick = onImport, shapes = ButtonDefaults.shapes()) {
            Icon(Icons.Outlined.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.sp_import))
        }
    }
}
