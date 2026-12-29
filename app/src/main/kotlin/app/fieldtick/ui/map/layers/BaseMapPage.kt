package app.fieldtick.ui.map.layers

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.R
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.map.LidarLayerState
import app.fieldtick.map.LidarLayerStatus
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.map.LidarFailover
import app.fieldtick.map.LidarProvider
import app.fieldtick.map.MapLayerKind
import app.fieldtick.map.MapLayerState
import app.fieldtick.map.MapLayerStatus
import app.fieldtick.ui.map.LayerSwitch
import app.fieldtick.ui.map.MapLayers
import app.fieldtick.ui.map.lidarStatusText
import app.fieldtick.ui.map.mapLayerStatusText
import kotlin.math.roundToInt
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtTonalButton

/** Name of a tile (shown under it, spoken by TalkBack). */
@Composable
internal fun BaseMapTile.title(): String = stringResource(
    when (this) {
        BaseMapTile.TOPO -> R.string.ft_map_tile_topo
        BaseMapTile.STANDARD -> R.string.ft_map_tile_standard
        BaseMapTile.SATELLITE -> R.string.ft_map_tile_satellite
        BaseMapTile.TOURIST -> R.string.ft_map_tile_tourist
    },
)

/**
 * The Base map page: what the ground looks like. Map type tiles (one choice), Terrain (relief and LiDAR with its own opacity),
 * Offline maps, and the "Map not loading? Report it" footer, which is always there.
 */
@Composable
internal fun BaseMapPage(
    choice: BaseMapChoice,
    onPick: (BaseMapTile) -> Unit,
    layers: MapLayers,
    onLayers: (MapLayers) -> Unit,
    lidarState: LidarLayerState,
    satelliteState: MapLayerState,
    terrainState: MapLayerState,
    touristState: MapLayerState,
    lidarProvider: LidarProvider?,
    lidarOpacity: Float,
    onLidarOpacityLive: (Float) -> Unit,
    onLidarOpacityCommit: (Float) -> Unit,
    onOpenOffline: () -> Unit,
    onMapData: () -> Unit,
    /** Slot at the end of the Terrain section (the 3D terrain switch and exaggeration slider plug in here). */
    extraTerrainControls: @Composable () -> Unit = {},
) {
    Column {
        SectionLabel(stringResource(R.string.ft_map_section_map_type))
        BaseMapTiles(choice, onPick)
        // Errors belong to the tile that is showing: the reason in words, in the error colour.
        val tileError = when {
            choice.tile == BaseMapTile.SATELLITE && layers.satellite && satelliteState.status == MapLayerStatus.ERROR -> mapLayerStatusText(MapLayerKind.SATELLITE, satelliteState)
            choice.tile == BaseMapTile.TOURIST && touristState.status == MapLayerStatus.ERROR -> mapLayerStatusText(MapLayerKind.TOURIST, touristState)
            else -> null
        }
        if (choice.tile == BaseMapTile.SATELLITE) {
            Text(
                tileError ?: stringResource(R.string.ft_map_tile_satellite_hint),
                style = MaterialTheme.typography.bodySmall,
                color = if (tileError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp).semantics { if (tileError != null) liveRegion = LiveRegionMode.Polite },
            )
        } else if (tileError != null) {
            Text(tileError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        }

        SectionLabel(stringResource(R.string.ft_map_section_terrain))
        val reliefSubtitle = if (layers.terrain) mapLayerStatusText(MapLayerKind.TERRAIN, terrainState) else null
        LayerSwitch(Icons.Rounded.GridOn, stringResource(R.string.ft_map_terrain_layer), reliefSubtitle, layers.terrain) { onLayers(layers.copy(terrain = it)) }
        LidarRow(layers, onLayers, lidarState, lidarProvider)
        if (layers.lidar) LidarOpacity(lidarOpacity, onLidarOpacityLive, onLidarOpacityCommit)
        extraTerrainControls()

        OfflineRow(onOpenOffline)
        HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        BaseMapFooter(choice, layers, lidarState, satelliteState, terrainState, touristState, onMapData)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
    )
}

/** Tiles in a row; two per row at font scale 1.3+, one full-width row each at 1.8+ (no fixed heights, nothing clips). */
@Composable
private fun BaseMapTiles(choice: BaseMapChoice, onPick: (BaseMapTile) -> Unit) {
    val scale = LocalDensity.current.fontScale
    val perRow = when {
        scale >= 1.8f -> 1
        scale >= 1.3f -> 2
        else -> 4
    }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in BaseMapTile.entries.chunked(perRow)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (tile in row) {
                    BaseMapTileView(tile, selected = tile == choice.tile, wide = perRow == 1, onClick = { onPick(tile) }, modifier = Modifier.weight(1f))
                }
                // Keep the last tile of an odd row at the same width as the others.
                repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun BaseMapTileView(tile: BaseMapTile, selected: Boolean, wide: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val glove = LocalGloveMode.current
    val name = tile.title()
    val selectedText = stringResource(R.string.ft_map_tile_selected)
    val outline = if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    val minSide = if (glove) 112.dp else 96.dp
    val content: @Composable () -> Unit = {
        Box {
            TilePreview(tile, Modifier.then(if (wide) Modifier.size(64.dp) else Modifier.fillMaxWidth().heightIn(min = minSide - 28.dp).aspectRatio(1.25f)))
            if (selected) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp),
                ) {
                    Icon(Icons.Rounded.Check, null, Modifier.padding(2.dp), tint = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = outline,
        modifier = modifier
            .heightIn(min = minSide)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = name
                if (selected) stateDescription = selectedText
            },
    ) {
        if (wide) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                content()
                Spacer(Modifier.size(12.dp))
                Text(name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            }
        } else {
            Column(Modifier.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                content()
                // Four tiles share the row: labelMedium keeps a long Czech or Slovak name ("Topografická") on one line instead of breaking mid-word.
                Text(name, style = MaterialTheme.typography.labelMedium.let { if (name.length > 10) it.copy(fontSize = 11.sp, letterSpacing = 0.sp) else it }, textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/**
 * Drawn thumbnails (no bitmaps: they work offline, in any size, and cost nothing). The colours are map-style swatches (terrain,
 * water, roads, contours as the real base maps draw them), data like a legend, not theme or level colours: they do not follow
 * the app theme and are deliberately not in `LevelPalette` or `MapPalette`.
 */
@Composable
private fun TilePreview(tile: BaseMapTile, modifier: Modifier) {
    Canvas(modifier.clip(RoundedCornerShape(10.dp))) {
        val w = size.width
        val h = size.height
        when (tile) {
            BaseMapTile.TOPO -> {
                drawRect(Color(0xFFE8EBD9))
                drawRect(Color(0xFFCFE0C0), Offset(0f, h * 0.55f), androidx.compose.ui.geometry.Size(w, h * 0.45f))
                for (i in 1..4) drawOval(Color(0xFFB8A27A), Offset(w * (0.12f + 0.04f * i), h * (0.1f + 0.06f * i)), androidx.compose.ui.geometry.Size(w * (0.6f - 0.1f * i), h * (0.5f - 0.08f * i)), style = Stroke(width = 1.5f))
                drawLine(Color(0xFF6C9BD1), Offset(0f, h * 0.8f), Offset(w, h * 0.65f), strokeWidth = 3f)
            }
            BaseMapTile.STANDARD -> {
                drawRect(Color(0xFFF2EFE9))
                drawRect(Color(0xFFC8E6B0), Offset(w * 0.08f, h * 0.1f), androidx.compose.ui.geometry.Size(w * 0.3f, h * 0.35f))
                drawLine(Color.White, Offset(0f, h * 0.55f), Offset(w, h * 0.55f), strokeWidth = 9f)
                drawLine(Color(0xFFF9C46B), Offset(w * 0.6f, 0f), Offset(w * 0.45f, h), strokeWidth = 7f)
                drawLine(Color(0xFFD7D3CC), Offset(0f, h * 0.2f), Offset(w, h * 0.3f), strokeWidth = 3f)
            }
            BaseMapTile.SATELLITE -> {
                drawRect(Color(0xFF3B4A2C))
                drawRect(Color(0xFF5B5C34), Offset(w * 0.05f, h * 0.1f), androidx.compose.ui.geometry.Size(w * 0.4f, h * 0.35f))
                drawRect(Color(0xFF2A3A24), Offset(w * 0.5f, h * 0.5f), androidx.compose.ui.geometry.Size(w * 0.45f, h * 0.4f))
                drawRect(Color(0xFF7A6E4C), Offset(w * 0.55f, h * 0.1f), androidx.compose.ui.geometry.Size(w * 0.3f, h * 0.25f))
                drawLine(Color(0xFFB8B096), Offset(0f, h * 0.7f), Offset(w, h * 0.5f), strokeWidth = 3f)
            }
            BaseMapTile.TOURIST -> {
                drawRect(Color(0xFFEDE6CE))
                drawRect(Color(0xFFC9DDB0), Offset(0f, h * 0.5f), androidx.compose.ui.geometry.Size(w, h * 0.5f))
                for (i in 1..3) drawOval(Color(0xFFAE8B5A), Offset(w * 0.1f * i, h * 0.08f * i), androidx.compose.ui.geometry.Size(w * (0.7f - 0.12f * i), h * (0.55f - 0.1f * i)), style = Stroke(width = 1.2f))
                drawLine(Color(0xFFC0392B), Offset(w * 0.1f, h * 0.85f), Offset(w * 0.9f, h * 0.3f), strokeWidth = 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
            }
        }
    }
}

@Composable
private fun LidarRow(layers: MapLayers, onLayers: (MapLayers) -> Unit, state: LidarLayerState, provider: LidarProvider?) {
    var info by remember { mutableStateOf(false) }
    val onFallback by LidarFailover.shared.onFallback.collectAsStateWithLifecycle()
    val subtitle = when {
        provider == null -> if (layers.lidar) lidarStatusText(state) else null
        layers.lidar && state.status == LidarLayerStatus.READY || layers.lidar && state.status == LidarLayerStatus.LOADING ->
            stringResource(
                if (provider.id in onFallback && provider.fallback != null) R.string.ft_map_lidar_provider_fallback else R.string.ft_map_lidar_provider,
                provider.productName(),
            )
        layers.lidar -> lidarStatusText(state)
        else -> stringResource(R.string.ft_map_lidar_available, provider.productName())
    }
    LayerSwitch(
        Icons.Rounded.Layers,
        stringResource(R.string.ft_map_lidar_row),
        subtitle,
        layers.lidar,
        beforeSwitch = {
            val glove = LocalGloveMode.current
            IconButton(onClick = { info = true }, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
                Icon(Icons.Rounded.Info, stringResource(R.string.ft_map_lidar_info), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    ) { onLayers(layers.copy(lidar = it)) }
    if (info) {
        AlertDialog(
            onDismissRequest = { info = false },
            title = { Text(stringResource(R.string.ft_map_lidar_row)) },
            text = { Text(stringResource(R.string.ft_map_lidar_description)) },
            confirmButton = { FtDialogConfirmButton(onClick = { info = false }) { Text(stringResource(android.R.string.ok)) } },
        )
    }
}

/**
 * LiDAR opacity: live on the map while dragging, written to the settings once, on release. In glove mode a pair of 56 dp buttons
 * steps it by 10 % so no drag is needed.
 */
@Composable
internal fun LidarOpacity(opacity: Float, onLive: (Float) -> Unit, onCommit: (Float) -> Unit) {
    val glove = LocalGloveMode.current
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shown = dragging ?: opacity
    val percent = (shown * 100).roundToInt()
    val label = stringResource(R.string.ft_map_lidar_opacity_label)
    fun step(delta: Float) {
        val next = ((shown + delta) * 10).roundToInt() / 10f
        val clamped = next.coerceIn(MapLayerPrefs.LIDAR_MIN, 1f)
        onLive(clamped)
        onCommit(clamped)
    }
    Column(Modifier.padding(start = 74.dp, end = 20.dp, bottom = 8.dp)) {
        Text(stringResource(R.string.ft_map_lidar_opacity, percent), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (glove) {
                IconButton(onClick = { step(-0.1f) }, modifier = Modifier.size(56.dp)) { Icon(Icons.Rounded.Remove, stringResource(R.string.ft_map_opacity_less)) }
            }
            Slider(
                value = shown,
                onValueChange = { dragging = it; onLive(it) },
                onValueChangeFinished = { dragging?.let(onCommit); dragging = null },
                valueRange = MapLayerPrefs.LIDAR_MIN..1f,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = label; stateDescription = "$percent\u00A0%" },
            )
            if (glove) {
                IconButton(onClick = { step(0.1f) }, modifier = Modifier.size(56.dp)) { Icon(Icons.Rounded.Add, stringResource(R.string.ft_map_opacity_more)) }
            }
        }
    }
}

@Composable
private fun OfflineRow(onOpen: () -> Unit) {
    val glove = LocalGloveMode.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (glove) 72.dp else 56.dp)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(40.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.DownloadForOffline, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.size(14.dp))
        Text(stringResource(R.string.ft_map_offline), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Always visible: the report link (tonal when a layer is failing) and the licences link. */
@Composable
private fun BaseMapFooter(
    choice: BaseMapChoice,
    layers: MapLayers,
    lidarState: LidarLayerState,
    satelliteState: MapLayerState,
    terrainState: MapLayerState,
    touristState: MapLayerState,
    onMapData: () -> Unit,
) {
    val failing = failingLayers(layers, lidarState, satelliteState, terrainState, touristState)
    // Names and reason codes only: no URLs, no positions (the app never puts those into a report).
    val summary = buildString {
        append("Base map: ").append(choice.tile.name)
        val on = buildList {
            if (layers.terrain) add("relief")
            if (layers.lidar) add("LiDAR")
        }
        if (on.isNotEmpty()) append("; on: ").append(on.joinToString(", "))
        if (failing.isNotEmpty()) append("; failing: ").append(failing.joinToString(", "))
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        app.fieldtick.feedback.GitHubHelpLink(
            label = stringResource(R.string.ft_map_report_always),
            title = "Map does not load",
            summary = summary,
            tonal = failing.isNotEmpty(),
        )
        FtTonalButton(onClick = onMapData, modifier = Modifier.heightIn(min = if (LocalGloveMode.current) 56.dp else 48.dp)) { Text(stringResource(R.string.ft_map_data)) }
    }
}

/** Layer names with their reason code for every enabled raster layer that is in error (also drives the Base map button's dot). */
internal fun failingLayers(
    layers: MapLayers,
    lidarState: LidarLayerState,
    satelliteState: MapLayerState,
    terrainState: MapLayerState,
    touristState: MapLayerState,
): List<String> = buildList {
    if (layers.lidar && lidarState.status == LidarLayerStatus.ERROR) add("LiDAR: ${lidarState.reason ?: "ERROR"}")
    if (layers.satellite && satelliteState.status == MapLayerStatus.ERROR) add("Satellite: ${satelliteState.reason ?: "ERROR"}")
    if (layers.terrain && terrainState.status == MapLayerStatus.ERROR) add("Terrain: ${terrainState.reason ?: "ERROR"}")
    if (layers.tourist && touristState.status == MapLayerStatus.ERROR) add("Tourist: ${touristState.reason ?: "ERROR"}")
}
