package app.fieldtick.ui.map.layers

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.remember

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.designsystem.FtBackButton
import app.fieldtick.designsystem.FtMapSheet
import app.fieldtick.designsystem.FtSpacing

/**
 * The map's layer window: the same non-modal pull-down sheet as before (the map stays visible and live behind it), one window for
 * both screens. The header says what the map shows ([subtitle]: "Topo + 3 overlays · 1 not showing here"); on the Advanced screen
 * it carries a back button to the styles. The footer (report a map problem, map data and licences) is on every screen.
 * On wide / landscape screens the caller puts it on the start side (a side sheet) with the same content.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MapLayersSheetHost(
    screen: LayersScreen,
    title: String,
    subtitle: String?,
    onBack: () -> Unit,
    onClose: () -> Unit,
    maxHeight: Dp,
    footer: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    FtMapSheet(
        onClose = onClose,
        maxHeight = maxHeight,
        closeLabel = stringResource(R.string.ft_map_layers_close),
        header = { LayersHeader(screen, title, subtitle, onBack) },
        // Each screen scrolls from its top: a fresh scroll state per screen (the sheet's own would carry the offset over).
        scrollContent = false,
    ) {
        Column(Modifier.verticalScroll(remember(screen) { ScrollState(0) }).padding(bottom = FtSpacing.s)) {
            content()
            footer()
        }
    }
}

@Composable
private fun RowScope.LayersHeader(screen: LayersScreen, title: String, subtitle: String?, onBack: () -> Unit) {
    if (screen == LayersScreen.ADVANCED) FtBackButton(onClick = onBack, contentDescription = stringResource(R.string.ft_map_advanced_back))
    Column(
        Modifier.weight(1f).padding(top = FtSpacing.s, bottom = FtSpacing.xs, start = if (screen == LayersScreen.ADVANCED) 0.dp else FtSpacing.xs).semantics(mergeDescendants = true) { heading() },
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}
