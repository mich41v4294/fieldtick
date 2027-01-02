package app.fieldtick.ui.map.layers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Save
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.fieldtick.R
import app.fieldtick.designsystem.FtAction
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtButtonKind
import app.fieldtick.designsystem.FtButtonRow
import app.fieldtick.designsystem.FtContentRow
import app.fieldtick.designsystem.FtNavRow
import app.fieldtick.designsystem.FtRowGroup
import app.fieldtick.designsystem.FtRowIcon
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtStatusChip
import app.fieldtick.designsystem.FtStyleCard
import app.fieldtick.designsystem.FtTag
import app.fieldtick.designsystem.FtTextField
import app.fieldtick.designsystem.FtTone
import app.fieldtick.designsystem.FtValueRow
import app.fieldtick.map.layers.LayerCatalog
import app.fieldtick.map.layers.LayerId
import app.fieldtick.map.layers.LayerReport
import app.fieldtick.map.layers.LayerStyle
import app.fieldtick.map.layers.LayerStyles
import app.fieldtick.designsystem.FtSectionHeader
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions

/** What the Styles screen shows (all derived by the caller from the status engine and the prefs). */
internal class StylesModel(
    /** Built-in styles first, then the user's. */
    val styles: List<LayerStyle>,
    val activeId: String?,
    /** Differences between the map and the active style (only what the user can see). */
    val changes: Int,
    val report: LayerReport,
    val communityNames: Map<LayerId, String>,
    val canSaveMore: Boolean,
) {
    val active: LayerStyle? get() = styles.firstOrNull { it.id == activeId }
}

internal class StyleActions(
    val onApply: (LayerStyle) -> Unit,
    val onReset: () -> Unit,
    /** Saves the map as a new user style with this name. */
    val onSave: (String) -> Unit,
    val onRename: (String, String) -> Unit,
    val onDelete: (String) -> Unit,
    val onAdvanced: () -> Unit,
)

@Composable
internal fun styleTitle(style: LayerStyle): String = styleNameRes(style.id)?.let { stringResource(it) } ?: style.name

private sealed interface StyleDialog {
    data object Save : StyleDialog
    data class Rename(val id: String) : StyleDialog
    data class Delete(val id: String) : StyleDialog
}

/** The home of the layers sheet: curated styles as cards, "Save current", what the map shows right now, and the way to Advanced. */
@Composable
internal fun StylesPage(m: StylesModel, a: StyleActions) {
    var dialog by remember { mutableStateOf<StyleDialog?>(null) }
    Column(Modifier.padding(bottom = FtSpacing.m), verticalArrangement = Arrangement.spacedBy(FtSpacing.m)) {
        StyleCards(m, a, onSaveCurrent = { dialog = StyleDialog.Save })
        ActiveStyleActions(m, a, onRename = { dialog = StyleDialog.Rename(it) }, onDelete = { dialog = StyleDialog.Delete(it) }, onSave = { dialog = StyleDialog.Save })
        RightNow(m, a)
    }
    when (val d = dialog) {
        StyleDialog.Save -> NameDialog(R.string.ft_map_style_save_title, stringResource(R.string.ft_map_style_default_name), { dialog = null }) { a.onSave(it); dialog = null }
        is StyleDialog.Rename -> NameDialog(R.string.ft_map_style_rename_title, m.styles.firstOrNull { it.id == d.id }?.name.orEmpty(), { dialog = null }) { a.onRename(d.id, it); dialog = null }
        is StyleDialog.Delete -> FtAlertDialog(
            onDismissRequest = { dialog = null },
            title = stringResource(R.string.ft_map_style_delete_title, m.styles.firstOrNull { it.id == d.id }?.name.orEmpty()),
            confirmLabel = stringResource(R.string.ft_map_style_delete),
            onConfirm = { a.onDelete(d.id); dialog = null },
            dismissLabel = stringResource(R.string.ft_map_cancel),
            destructive = true,
        )
        null -> Unit
    }
}

@Composable
private fun StyleCards(m: StylesModel, a: StyleActions, onSaveCurrent: () -> Unit) {
    val columns = if (LocalDensity.current.fontScale >= 1.5f) 1 else 2
    // One list of cards; the last entry (null) is "Save current", until the limit of user styles is reached.
    val entries: List<LayerStyle?> = m.styles + if (m.canSaveMore) listOf(null) else emptyList()
    Column(Modifier.padding(horizontal = FtSpacing.l), verticalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
        for (row in entries.chunked(columns)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
                for (style in row) {
                    if (style == null) SaveCurrentCard(onSaveCurrent, Modifier.weight(1f)) else StyleCard(style, m, a, Modifier.weight(1f))
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun StyleCard(style: LayerStyle, m: StylesModel, a: StyleActions, modifier: Modifier) {
    val bg = stringResource(BaseMapTile.forLayer(style.background).titleRes())
    val count = LayerStyles.layerCount(style)
    val icons = LayerCatalog.styled.filter { it.id in style.layers }.map { it.id.icon() }.take(6)
    val selected = style.id == m.activeId
    FtStyleCard(
        title = styleTitle(style),
        summary = stringResource(R.string.ft_map_style_summary, bg, pluralStringResource(R.plurals.ft_map_layers_count, count, count)),
        icon = styleIcon(style.id),
        layerIcons = icons,
        selected = selected,
        selectedDescription = stringResource(R.string.ft_map_tile_selected),
        onClick = { a.onApply(style) },
        modifier = modifier,
        badge = if (selected && m.changes > 0) pluralStringResource(R.plurals.ft_map_style_changes, m.changes, m.changes) else null,
    )
}

@Composable
private fun SaveCurrentCard(onClick: () -> Unit, modifier: Modifier) {
    FtStyleCard(
        title = stringResource(R.string.ft_map_style_save_current),
        summary = stringResource(R.string.ft_map_style_save_current_hint),
        icon = Icons.Rounded.Add,
        layerIcons = emptyList(),
        selected = false,
        selectedDescription = stringResource(R.string.ft_map_tile_selected),
        onClick = onClick,
        modifier = modifier,
    )
}

/** Under the cards: reset / save when the map moved away from the active style, rename / delete for a user style. */
@Composable
private fun ActiveStyleActions(m: StylesModel, a: StyleActions, onRename: (String) -> Unit, onDelete: (String) -> Unit, onSave: () -> Unit) {
    val active = m.active ?: return
    val changed = buildList {
        if (m.changes > 0) {
            add(FtAction(stringResource(R.string.ft_map_style_reset), a.onReset, FtButtonKind.Tonal, Icons.Rounded.Restore))
            if (m.canSaveMore) add(FtAction(stringResource(R.string.ft_map_style_save_mine), onSave, FtButtonKind.Outlined, Icons.Rounded.Save))
        }
    }
    val manage = if (active.builtIn) emptyList() else listOf(
        FtAction(stringResource(R.string.ft_map_style_rename), { onRename(active.id) }, FtButtonKind.Text, Icons.Rounded.Edit),
        FtAction(stringResource(R.string.ft_map_style_delete), { onDelete(active.id) }, FtButtonKind.Text, Icons.Rounded.Delete),
    )
    // Two rows, so the two that matter most (reset, save) never share an overflow menu with rename and delete.
    if (changed.isNotEmpty()) FtButtonRow(changed, Modifier.padding(horizontal = FtSpacing.l))
    if (manage.isNotEmpty()) FtButtonRow(manage, Modifier.padding(horizontal = FtSpacing.l))
}

/** "Right now": the background, the overlays that are on, and which of them show nothing here; then the way into Advanced. */
@Composable
private fun RightNow(m: StylesModel, a: StyleActions) {
    val report = m.report
    val bgName = stringResource(BaseMapTile.forLayer(report.background).titleRes())
    val onLayers = report.onLayers
    val names = onLayers.take(3).map { layerName(it.def.id, m.communityNames) }
    val summary = when {
        onLayers.isEmpty() -> stringResource(R.string.ft_map_overlays_none)
        onLayers.size > names.size -> stringResource(R.string.ft_map_overlays_more, names.joinToString(", "), onLayers.size - names.size)
        else -> names.joinToString(", ")
    }
    Column(Modifier.padding(horizontal = FtSpacing.l)) {
        FtRowGroup(header = null) {
            row { s ->
                FtValueRow(
                    title = stringResource(R.string.ft_map_section_background),
                    value = bgName,
                    onClick = a.onAdvanced,
                    shapes = s,
                    leading = { FtRowIcon(report.background.icon()) },
                )
            }
            row { s ->
                FtNavRow(
                    title = stringResource(R.string.ft_map_overlays_row),
                    summary = summary,
                    onClick = a.onAdvanced,
                    shapes = s,
                    leading = { FtRowIcon(Icons.Rounded.Layers) },
                    trailing = { FtTag(stringResource(R.string.ft_map_overlays_on, onLayers.size), tone = FtTone.Neutral) },
                    below = if (report.notShowing.isEmpty()) null else ({
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs), verticalArrangement = Arrangement.spacedBy(FtSpacing.xs), modifier = Modifier.padding(top = FtSpacing.xs)) {
                            for (e in report.notShowing) {
                                FtStatusChip(stringResource(R.string.ft_map_status_chip, layerName(e.def.id, m.communityNames), e.reasonText(m.communityNames).orEmpty()), FtTone.Warn)
                            }
                        }
                    }),
                )
            }
        }
    }
    Column(Modifier.padding(horizontal = FtSpacing.l)) {
        FtRowGroup {
            row { s ->
                FtNavRow(
                    title = stringResource(R.string.ft_map_advanced_title),
                    summary = stringResource(R.string.ft_map_advanced_summary),
                    onClick = a.onAdvanced,
                    shapes = s,
                )
            }
        }
    }
}

@Composable
private fun NameDialog(titleRes: Int, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(titleRes),
        confirmLabel = stringResource(R.string.ft_map_style_save),
        onConfirm = { onConfirm(name) },
        confirmEnabled = name.isNotBlank(),
        dismissLabel = stringResource(R.string.ft_map_cancel),
    ) {
        FtTextField(
            value = name,
            onValueChange = { name = it.take(LayerStyles.MAX_NAME_LENGTH) },
            label = { androidx.compose.material3.Text(stringResource(R.string.ft_map_style_name)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
