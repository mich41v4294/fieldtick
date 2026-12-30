package app.fieldtick.map.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.map.Attribution
import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoMath
import app.fieldtick.map.MapOrientation
import app.fieldtick.map.MapPalette
import app.fieldtick.map.R
import kotlin.math.abs

/**
 * Sizes of the floating map controls. Every target is at least 48 dp; glove mode goes to 64–72 dp
 * and opens up the gaps so a gloved thumb never hits the neighbour.
 */
data class MapControlMetrics(
    /** Zoom buttons and the compass. */
    val button: Dp,
    /** The locate / follow FAB. */
    val fab: Dp,
    val icon: Dp,
    /** Between the buttons of one group (zoom + / −). */
    val innerGap: Dp,
    /** Between groups (compass, zoom, locate). */
    val groupGap: Dp,
) {
    companion object {
        fun of(gloveMode: Boolean) =
            if (gloveMode) MapControlMetrics(button = 64.dp, fab = 72.dp, icon = 30.dp, innerGap = 12.dp, groupGap = 20.dp)
            else MapControlMetrics(button = 48.dp, fab = 56.dp, icon = 24.dp, innerGap = 8.dp, groupGap = 16.dp)
    }
}

/**
 * Motion for small state changes of the map chrome (colour swaps between picked buttons): the
 * Material 3 Expressive *emphasized* easing curve over a short duration, so tapping between the
 * locate / near-me / layers buttons never flashes an un-animated new colour.
 */
object MapMotion {
    /** The M3 Expressive "emphasized" easing curve. */
    val EmphasizedEasing: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** Short duration for a simple state change (colour, icon swap). */
    const val StateChangeMs = 200
}

/** Whether the compass should show: the map is rotated away from north, or heading-up is on. */
fun mapIsRotated(bearingDeg: Double, orientation: MapOrientation): Boolean =
    orientation == MapOrientation.HEADING_UP || abs(GeoMath.relativeDeg(bearingDeg, 0.0)) > 1.0

/**
 * The map's floating controls, top to bottom: compass (only while the map is rotated), the zoom
 * group, and the locate / follow FAB. Separate groups with clear gaps instead of one fused pill.
 */
@Composable
fun MapControls(
    controller: SurveyMapController,
    followPosition: Boolean,
    hasPosition: Boolean,
    onFollowPositionChange: (Boolean) -> Unit,
    orientation: MapOrientation,
    onOrientationChange: (MapOrientation) -> Unit,
    gloveMode: Boolean,
    modifier: Modifier = Modifier,
    showZoom: Boolean = true,
) {
    val m = MapControlMetrics.of(gloveMode)
    Column(modifier, horizontalAlignment = Alignment.End) {
        MapCompassButton(controller, orientation, onOrientationChange, gloveMode, Modifier.padding(bottom = m.groupGap))
        if (showZoom) {
            MapZoomGroup(controller, gloveMode)
            Spacer(Modifier.size(m.groupGap))
        }
        MapLocateButton(followPosition, hasPosition, onFollowPositionChange, orientation, onOrientationChange, gloveMode)
    }
}

/** Zoom in / out as a vertical Material 3 Expressive floating toolbar with a divider between. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MapZoomGroup(controller: SurveyMapController, gloveMode: Boolean, modifier: Modifier = Modifier) {
    val m = MapControlMetrics.of(gloveMode)
    VerticalFloatingToolbar(
        expanded = true,
        // As wide as the locate FAB below it, so the column reads as one aligned stack.
        modifier = modifier.width(m.fab),
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
            toolbarContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        contentPadding = PaddingValues(4.dp),
        expandedShadowElevation = 4.dp,
    ) {
        IconButton(
            onClick = { controller.zoomIn() },
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(m.button),
        ) { Icon(MapIcons.Add, contentDescription = stringResource(R.string.mp_zoom_in), modifier = Modifier.size(m.icon)) }
        Box(Modifier.width(m.button).padding(vertical = m.innerGap / 2), contentAlignment = Alignment.Center) {
            HorizontalDivider(Modifier.size(width = m.button * 0.5f, height = 1.dp), color = MaterialTheme.colorScheme.outlineVariant)
        }
        IconButton(
            onClick = { controller.zoomOut() },
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(m.button),
        ) { Icon(MapIcons.Remove, contentDescription = stringResource(R.string.mp_zoom_out), modifier = Modifier.size(m.icon)) }
    }
}

/**
 * Locate / follow FAB. One tap cycles like the big map apps: not following → follow (north up) →
 * follow with the heading up → back to north up. Disabled until there is a position.
 */
@Composable
fun MapLocateButton(
    followPosition: Boolean,
    hasPosition: Boolean,
    onFollowPositionChange: (Boolean) -> Unit,
    orientation: MapOrientation,
    onOrientationChange: (MapOrientation) -> Unit,
    gloveMode: Boolean,
    modifier: Modifier = Modifier,
    /** Tapped while there is no position yet (stays dimmed): the host explains why / offers the fix. */
    onUnavailableClick: (() -> Unit)? = null,
) {
    val m = MapControlMetrics.of(gloveMode)
    val headingUp = orientation == MapOrientation.HEADING_UP
    val cs = MaterialTheme.colorScheme
    val (targetContainer, targetContent) = when {
        !followPosition -> cs.surfaceContainerHigh to cs.primary
        headingUp -> cs.primary to cs.onPrimary
        else -> cs.primaryContainer to cs.onPrimaryContainer
    }
    // Fade between the picked states instead of flashing the new colour (M3E emphasized motion).
    val motion = tween<Color>(MapMotion.StateChangeMs, easing = MapMotion.EmphasizedEasing)
    val container by animateColorAsState(targetContainer, motion, label = "locateContainer")
    val content by animateColorAsState(targetContent, motion, label = "locateContent")
    val state = stringResource(
        when {
            !followPosition -> R.string.mp_locate_off
            headingUp -> R.string.mp_locate_heading
            else -> R.string.mp_locate_north
        },
    )
    val action = stringResource(
        when {
            !followPosition -> R.string.mp_locate_action_follow
            headingUp -> R.string.mp_locate_action_north
            else -> R.string.mp_locate_action_heading
        },
    )
    Surface(
        onClick = {
            when {
                !hasPosition -> onUnavailableClick?.invoke()
                !followPosition -> onFollowPositionChange(true)
                headingUp -> onOrientationChange(MapOrientation.NORTH_UP)
                else -> onOrientationChange(MapOrientation.HEADING_UP)
            }
        },
        enabled = hasPosition || onUnavailableClick != null,
        shape = RoundedCornerShape(if (gloveMode) 22.dp else 16.dp),
        color = container,
        contentColor = content,
        shadowElevation = if (hasPosition) 6.dp else 2.dp,
        modifier = modifier
            .size(m.fab)
            .semantics {
                stateDescription = state
                contentDescription = action
            },
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.alpha(if (hasPosition) 1f else 0.38f)) {
            Icon(
                when {
                    !followPosition -> MapIcons.LocationSearching
                    headingUp -> MapIcons.Navigation
                    else -> MapIcons.MyLocation
                },
                contentDescription = null,
                modifier = Modifier.size(m.icon + 4.dp),
            )
        }
    }
}

/** "Show the whole track": frames the recorded session track (shown only when there is one). */
@Composable
fun MapTrackButton(
    onClick: () -> Unit,
    gloveMode: Boolean,
    modifier: Modifier = Modifier,
) {
    val m = MapControlMetrics.of(gloveMode)
    val label = stringResource(R.string.mp_track_action)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(if (gloveMode) 22.dp else 16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.primary,
        shadowElevation = 6.dp,
        modifier = modifier
            .size(m.fab)
            .semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(MapIcons.Timeline, contentDescription = null, modifier = Modifier.size(m.icon + 4.dp))
        }
    }
}

/**
 * Compass: appears only while the map is rotated (or heading-up is on); a tap turns north up.
 * Heading-up itself is switched on from the locate FAB.
 */
@Composable
fun MapCompassButton(
    controller: SurveyMapController,
    orientation: MapOrientation,
    onOrientationChange: (MapOrientation) -> Unit,
    gloveMode: Boolean,
    modifier: Modifier = Modifier,
) {
    val m = MapControlMetrics.of(gloveMode)
    val label = stringResource(R.string.mp_compass)
    val action = stringResource(R.string.mp_compass_action)
    AnimatedVisibility(
        visible = mapIsRotated(controller.bearingDeg, orientation),
        enter = fadeIn() + scaleIn(initialScale = 0.6f),
        exit = fadeOut() + scaleOut(targetScale = 0.6f),
        modifier = modifier,
    ) {
        Surface(
            onClick = {
                if (orientation == MapOrientation.HEADING_UP) onOrientationChange(MapOrientation.NORTH_UP)
                controller.resetNorth()
            },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 4.dp,
            modifier = Modifier.size(m.button).semantics { contentDescription = "$label: $action" },
        ) {
            Box(contentAlignment = Alignment.Center) {
                CompassNeedle(controller.bearingDeg, Modifier.size(m.icon + 4.dp))
            }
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
        drawPath(north, Color(MapPalette.NORTH_ARROW))
        drawPath(south, onColor)
        drawCircle(Color.White, radius = w * 0.08f, center = Offset(w / 2, h / 2))
    }
}

/**
 * Every credit of the map in display order: "© OpenStreetMap contributors" first (ODbL asks for it
 * to be visible), then the enabled overlays' sources, then the rest of the base map's.
 */
fun mapAttributions(baseMap: BaseMap, extra: List<Attribution>): List<Attribution> {
    val (osm, rest) = baseMap.attributions.partition { "OpenStreetMap" in it.text }
    return osm + extra + rest
}

/** Height the attribution chip and its margins take at the bottom of the map. */
fun attributionBand(gloveMode: Boolean): Dp = if (gloveMode) 52.dp else 40.dp

/**
 * Always-visible provider attribution (required by OpenFreeMap/OSM ODbL, CC BY 4.0 for the
 * orthophotos, the community sources' licences): one line with an ⓘ, tap for the full list with
 * links. The base map's credits come first, so "© OpenStreetMap contributors" stays readable.
 */
@Composable
fun AttributionBar(
    baseMap: BaseMap,
    modifier: Modifier = Modifier,
    extra: List<Attribution> = emptyList(),
    gloveMode: Boolean = false,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val all = mapAttributions(baseMap, extra)
    val showLabel = stringResource(R.string.mp_map_data_show)
    Surface(
        modifier = modifier
            .widthIn(max = 560.dp)
            .heightIn(min = if (gloveMode) 36.dp else 24.dp)
            .clickable(onClickLabel = showLabel, role = Role.Button) { open = true },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            Modifier.padding(start = 6.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(MapIcons.Info, contentDescription = null, modifier = Modifier.size(if (gloveMode) 18.dp else 14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                all.joinToString(" · ") { it.text },
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (open) AttributionDialog(baseMap, extra, onDismiss = { open = false })
}

/** The full list of map data sources with links (from the attribution chip or a menu). */
@Composable
fun AttributionDialog(baseMap: BaseMap, extra: List<Attribution>, onDismiss: () -> Unit) {
    val uri = LocalUriHandler.current
    FtAlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { FtDialogConfirmButton(onClick = onDismiss) { Text(stringResource(R.string.mp_close)) } },
        title = { Text(stringResource(R.string.mp_map_data)) },
        text = {
            Column {
                Text(stringResource(baseMap.description), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                for (a in mapAttributions(baseMap, extra)) {
                    FtTonalButton(
                        onClick = { runCatching { uri.openUri(a.url) } },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(a.text, modifier = Modifier.fillMaxWidth()) }
                }
            }
        },
    )
}
