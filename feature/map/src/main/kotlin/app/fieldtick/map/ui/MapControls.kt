package app.fieldtick.map.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.map.Attribution
import app.fieldtick.map.BaseMap
import app.fieldtick.map.MapOrientation
import app.fieldtick.map.R
import androidx.compose.ui.res.stringResource

/**
 * Glove-friendly vertical floating toolbar: zoom in/out, follow-me, north-up ⇄ heading-up.
 * Buttons are 56 dp (72 dp in glove mode) — well above the 48 dp minimum.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MapControls(
    controller: SurveyMapController,
    followPosition: Boolean,
    hasPosition: Boolean,
    onFollowPositionChange: (Boolean) -> Unit,
    orientation: MapOrientation,
    onOrientationChange: (MapOrientation) -> Unit,
    gloveMode: Boolean,
    modifier: Modifier = Modifier,
) {
    val size = if (gloveMode) 72.dp else 56.dp
    val iconSize = if (gloveMode) 34.dp else 28.dp
    val followState = stringResource(if (followPosition) R.string.map_following else R.string.map_not_following)
    val orientationState = stringResource(
        if (orientation == MapOrientation.HEADING_UP) R.string.map_heading_up else R.string.map_north_up,
    )
    val orientationLabel = stringResource(R.string.map_orientation)
    VerticalFloatingToolbar(expanded = true, modifier = modifier) {
        FilledTonalIconButton(
            onClick = { controller.zoomIn() },
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(size),
        ) { Icon(MapIcons.Add, contentDescription = stringResource(R.string.map_zoom_in), modifier = Modifier.size(iconSize)) }
        FilledTonalIconButton(
            onClick = { controller.zoomOut() },
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(size),
        ) { Icon(MapIcons.Remove, contentDescription = stringResource(R.string.map_zoom_out), modifier = Modifier.size(iconSize)) }
        FilledIconToggleButton(
            checked = followPosition,
            onCheckedChange = onFollowPositionChange,
            enabled = hasPosition,
            shapes = IconButtonDefaults.toggleableShapes(),
            modifier = Modifier
                .size(size)
                .semantics { stateDescription = followState },
        ) {
            Icon(
                if (followPosition) MapIcons.MyLocation else MapIcons.LocationSearching,
                contentDescription = stringResource(R.string.map_follow),
                modifier = Modifier.size(iconSize),
            )
        }
        val headingUp = orientation == MapOrientation.HEADING_UP
        FilledIconToggleButton(
            checked = headingUp,
            onCheckedChange = { onOrientationChange(if (it) MapOrientation.HEADING_UP else MapOrientation.NORTH_UP) },
            shapes = IconButtonDefaults.toggleableShapes(),
            modifier = Modifier
                .size(size)
                .semantics { stateDescription = orientationState },
        ) {
            CompassNeedle(
                bearingDeg = controller.bearingDeg,
                modifier = Modifier
                    .size(iconSize)
                    .semantics { contentDescription = orientationLabel },
            )
        }
    }
}

/** Red/grey needle pointing to map north (rotates with the camera). */
@Composable
internal fun CompassNeedle(bearingDeg: Double, modifier: Modifier = Modifier) {
    val onColor = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier.rotate(-bearingDeg.toFloat())) {
        val w = size.width
        val h = size.height
        val north = Path().apply { moveTo(w / 2, 0f); lineTo(w * 0.72f, h / 2); lineTo(w * 0.28f, h / 2); close() }
        val south = Path().apply { moveTo(w / 2, h); lineTo(w * 0.72f, h / 2); lineTo(w * 0.28f, h / 2); close() }
        drawPath(north, Color(0xFFD93025))
        drawPath(south, onColor)
        drawCircle(Color.White, radius = w * 0.08f, center = Offset(w / 2, h / 2))
    }
}

/**
 * Always-visible provider attribution (required by OpenFreeMap/OSM ODbL, CC BY 4.0 for the
 * orthophotos). Tap for the full list with links.
 */
@Composable
fun AttributionBar(baseMap: BaseMap, modifier: Modifier = Modifier, extra: List<Attribution> = emptyList()) {
    var open by rememberSaveable { mutableStateOf(false) }
    val all = extra + baseMap.attributions
    val showSources = stringResource(R.string.map_show_sources)
    Surface(
        modifier = modifier
            .widthIn(max = 320.dp)
            .clickable(onClickLabel = showSources) { open = true },
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Text(
            all.joinToString("  ") { it.text },
            style = MaterialTheme.typography.labelSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
    if (open) {
        val uri = LocalUriHandler.current
        AlertDialog(
            onDismissRequest = { open = false },
            confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.map_close)) } },
            title = { Text(stringResource(R.string.map_data_title)) },
            text = {
                Column {
                    Text(stringResource(baseMap.description), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                    for (a in all) {
                        TextButton(
                            onClick = { runCatching { uri.openUri(a.url) } },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(a.text, modifier = Modifier.fillMaxWidth()) }
                    }
                }
            },
        )
    }
}
