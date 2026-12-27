package app.fieldtick.ui.map.layers

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Badge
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.map.ui.MapControlMetrics
import app.fieldtick.map.ui.MapMotion

/** What the two layer buttons show (the Map tab's top bar and control column read this). */
internal class LayerButtons(
    val sheet: LayersSheetState,
    val activeCount: Int,
    val baseTile: BaseMapTile,
    /** An enabled base-map layer is failing (the Base map button gets a small dot and says so). */
    val baseError: Boolean,
    /** Landscape / short screens: Base map sits in the top pill instead of the control column. */
    val baseInPill: Boolean,
    val onPress: (LayersPage) -> Unit,
)

@Composable
private fun baseDescription(tile: BaseMapTile, error: Boolean): String {
    val d = stringResource(R.string.ft_map_base_button_desc, tile.title())
    return if (error) stringResource(R.string.ft_map_base_button_error, d) else d
}

/** The Prospecting layers button: filled while its page is open, with the number of overlays that are on as a badge. */
@Composable
internal fun ProspectingButton(buttons: LayerButtons, size: androidx.compose.ui.unit.Dp) {
    val open = buttons.sheet.open && buttons.sheet.page == LayersPage.PROSPECTING
    val offColors = IconButtonDefaults.iconButtonColors()
    val onColors = IconButtonDefaults.filledIconButtonColors()
    val motion = tween<Color>(MapMotion.StateChangeMs, easing = MapMotion.EmphasizedEasing)
    val container by animateColorAsState(if (open) onColors.containerColor else offColors.containerColor, motion, label = "prospectingContainer")
    val content by animateColorAsState(if (open) onColors.contentColor else offColors.contentColor, motion, label = "prospectingContent")
    val description = if (buttons.activeCount > 0) stringResource(R.string.ft_map_prospecting_button_on, buttons.activeCount) else stringResource(R.string.ft_map_prospecting_title)
    IconButton(
        onClick = { buttons.onPress(LayersPage.PROSPECTING) },
        modifier = Modifier.size(size),
        colors = IconButtonDefaults.iconButtonColors(containerColor = container, contentColor = content),
    ) {
        BadgedBox(badge = { if (buttons.activeCount > 0) Badge { Text(buttons.activeCount.toString()) } }) {
            Icon(Icons.Rounded.Tune, contentDescription = description)
        }
    }
}

/** Base map inside the top pill (landscape). */
@Composable
internal fun BaseMapPillButton(buttons: LayerButtons, size: androidx.compose.ui.unit.Dp) {
    val open = buttons.sheet.open && buttons.sheet.page == LayersPage.BASE_MAP
    val offColors = IconButtonDefaults.iconButtonColors()
    val onColors = IconButtonDefaults.filledIconButtonColors()
    val motion = tween<Color>(MapMotion.StateChangeMs, easing = MapMotion.EmphasizedEasing)
    val container by animateColorAsState(if (open) onColors.containerColor else offColors.containerColor, motion, label = "baseContainer")
    val content by animateColorAsState(if (open) onColors.contentColor else offColors.contentColor, motion, label = "baseContent")
    IconButton(
        onClick = { buttons.onPress(LayersPage.BASE_MAP) },
        modifier = Modifier.size(size),
        colors = IconButtonDefaults.iconButtonColors(containerColor = container, contentColor = content),
    ) {
        BadgedBox(badge = { if (buttons.baseError) Badge() }) {
            Icon(Icons.Rounded.Layers, contentDescription = baseDescription(buttons.baseTile, buttons.baseError))
        }
    }
}

/** Base map in the control column (where map apps teach people to look for the map type), same look as the compass. */
@Composable
internal fun BaseMapFab(buttons: LayerButtons, modifier: Modifier = Modifier) {
    val m = MapControlMetrics.of(LocalGloveMode.current)
    val description = baseDescription(buttons.baseTile, buttons.baseError)
    Surface(
        onClick = { buttons.onPress(LayersPage.BASE_MAP) },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 4.dp,
        modifier = modifier.size(m.button).semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center) {
            BadgedBox(badge = { if (buttons.baseError) Badge() }) {
                Icon(Icons.Rounded.Layers, null, Modifier.size(m.icon), tint = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}
