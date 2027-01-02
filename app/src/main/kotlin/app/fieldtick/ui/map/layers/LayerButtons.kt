package app.fieldtick.ui.map.layers

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.designsystem.FtBadge
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.map.ui.MapControlMetrics
import app.fieldtick.map.ui.MapMotion

/** What the layers button shows (the Map tab's top bar and control column read this). */
internal class LayerButtons(
    val sheet: LayersSheetState,
    /** Overlays that are on and not hidden by coverage: the same number the sheet header and the legend use. */
    val activeCount: Int,
    val background: BaseMapTile,
    /** An enabled background layer is failing (the button gets a small dot and says so). */
    val error: Boolean,
    val onPress: () -> Unit,
)

@Composable
private fun layersDescription(buttons: LayerButtons): String {
    val d = pluralStringResource(R.plurals.ft_map_layers_button_desc, buttons.activeCount, buttons.background.title(), buttons.activeCount)
    return if (buttons.error) stringResource(R.string.ft_map_layers_button_error, d) else d
}

/** The layers button in the top pill (landscape): filled while the sheet is open, the number of overlays that are on as a badge. */
@Composable
internal fun LayersPillButton(buttons: LayerButtons, size: androidx.compose.ui.unit.Dp) {
    val open = buttons.sheet.open
    val offColors = IconButtonDefaults.iconButtonColors()
    val onColors = IconButtonDefaults.filledIconButtonColors()
    val motion = tween<Color>(MapMotion.StateChangeMs, easing = MapMotion.EmphasizedEasing)
    val container by animateColorAsState(if (open) onColors.containerColor else offColors.containerColor, motion, label = "layersContainer")
    val content by animateColorAsState(if (open) onColors.contentColor else offColors.contentColor, motion, label = "layersContent")
    IconButton(
        onClick = buttons.onPress,
        modifier = Modifier.size(size),
        colors = IconButtonDefaults.iconButtonColors(containerColor = container, contentColor = content),
    ) {
        BadgedBox(badge = { LayersBadge(buttons) }) {
            Icon(Icons.Rounded.Layers, contentDescription = layersDescription(buttons))
        }
    }
}

@Composable
private fun LayersBadge(buttons: LayerButtons) {
    if (buttons.activeCount > 0) FtBadge { Text(buttons.activeCount.toString()) } else if (buttons.error) FtBadge()
}
