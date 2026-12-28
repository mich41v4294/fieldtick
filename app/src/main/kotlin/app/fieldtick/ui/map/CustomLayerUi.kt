package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.Dp
import app.fieldtick.community.data.CommunityImageLoader
import app.fieldtick.community.ui.GalleryPhoto
import app.fieldtick.community.ui.LocalCommunityImageLoader
import app.fieldtick.community.ui.PhotoGallery
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import app.fieldtick.designsystem.ftSunlightBorder
import app.fieldtick.export.PointField
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.map.CustomPointInfo
import app.fieldtick.map.IndexingLayer
import java.util.Locale
import app.fieldtick.designsystem.FtTonalButton

/**
 * Details of a tapped imported-layer waypoint, like a place card: title, layer and position, the photos the file links
 * to as a scrolling gallery (loaded through [photoLoader] only now that the user opened the point), free text, every
 * field of the point as label/value rows exactly as the file names them, other links as chips (opened in the browser by
 * [onOpenLink]), then Navigate/Share. The body scrolls inside [maxHeight].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CustomPointCallout(
    info: CustomPointInfo,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onNavigate: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onOpenLink: ((String) -> Unit)? = null,
    photoLoader: CommunityImageLoader = LocalCommunityImageLoader.current,
    maxHeight: Dp = Dp.Unspecified,
) {
    val d = info.details
    val where = String.format(Locale.ROOT, "%.5f, %.5f", info.lat, info.lon)
    val title = d.title.ifBlank { where }
    val subtitle = when {
        d.title.isBlank() -> info.layerName
        info.layerName.isBlank() -> where
        else -> info.layerName + " · " + where
    }
    Card(
        modifier = modifier.heightIn(max = maxHeight),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (subtitle.isNotBlank()) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, stringResource(R.string.ft_map_find_callout_close)) }
            }
            val scroll = rememberScrollState()
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(scroll).padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val photos = d.photos
                if (photos.isNotEmpty()) {
                    val hosts = photos.map { it.host }.filter { it.isNotEmpty() }.distinct()
                    PhotoGallery(
                        photos = photos.map { GalleryPhoto(it.url, it.url, it.label) },
                        title = title,
                        loader = photoLoader,
                        caption = hosts.takeIf { it.isNotEmpty() }?.let {
                            stringResource(R.string.ft_map_point_photos_from, it.take(2).joinToString(", "))
                        },
                        credit = hosts.firstOrNull(),
                        onOpenExternal = onOpenLink,
                        height = 128.dp,
                    )
                }
                if (d.text.isNotBlank()) {
                    SelectionContainer { Text(d.text, style = MaterialTheme.typography.bodyMedium) }
                }
                if (d.fields.isNotEmpty()) PointFields(d.fields)
                val links = d.otherLinks
                if (links.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (l in links) {
                            AssistChip(
                                onClick = { onOpenLink?.invoke(l.url) },
                                enabled = onOpenLink != null,
                                label = { Text(l.label.ifBlank { l.host }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(AssistChipDefaults.IconSize)) },
                                modifier = Modifier.semantics { contentDescription = "${l.label.ifBlank { l.host }}, ${l.host}" },
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.ft_map_point_links_open, links.map { it.host }.filter { it.isNotEmpty() }.distinct().take(2).joinToString(", ")),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (onNavigate != null || onShare != null) {
                FlowRow(
                    Modifier.padding(end = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onNavigate != null) FtTonalButton(onClick = onNavigate) { Text(stringResource(R.string.ft_nav_to)) }
                    if (onShare != null) IconButton(onClick = onShare) { Icon(Icons.Rounded.Share, stringResource(R.string.geo_share_cd)) }
                }
            }
        }
    }
}

/**
 * Every field of a point as label/value tiles in one segmented block (large outer corners, small inner ones): two short
 * fields share a row, a long value gets the full width, in file order. Values can be selected and copied.
 */
@Composable
private fun PointFields(fields: List<PointField>) {
    // Large text gets one field per row: half-width tiles would break words.
    val pair = LocalDensity.current.fontScale <= 1.3f
    val rows = remember(fields, pair) { packFields(fields, pair) }
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            rows.forEachIndexed { r, row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    row.forEachIndexed { c, f ->
                        FieldTile(f, fieldShape(r == 0, r == rows.lastIndex, c == 0, c == row.lastIndex), Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
        }
    }
}

@Composable
private fun FieldTile(f: PointField, shape: Shape, modifier: Modifier) {
    Surface(modifier, shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLowest, border = ftSunlightBorder()) {
        Column(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp).semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(f.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(f.value, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

private val OUTER = 20.dp
private val INNER = 6.dp

private fun fieldShape(top: Boolean, bottom: Boolean, start: Boolean, end: Boolean): Shape = RoundedCornerShape(
    topStart = if (top && start) OUTER else INNER,
    topEnd = if (top && end) OUTER else INNER,
    bottomStart = if (bottom && start) OUTER else INNER,
    bottomEnd = if (bottom && end) OUTER else INNER,
)

/** Rows of one or two fields: consecutive short fields pair up, anything long stands alone. */
internal fun packFields(fields: List<PointField>, pair: Boolean = true): List<List<PointField>> {
    fun short(f: PointField) = f.label.length <= 18 && f.value.length <= 20 && '\n' !in f.value
    val rows = ArrayList<List<PointField>>()
    var i = 0
    while (i < fields.size) {
        val f = fields[i]
        val next = fields.getOrNull(i + 1)
        if (pair && next != null && short(f) && short(next)) { rows += listOf(f, next); i += 2 } else { rows += listOf(f); i++ }
    }
    return rows
}

/** Progress of the one-time index build of big custom layers (shown instead of a blank map while it runs). */
@Composable
internal fun CustomIndexingCard(layers: List<IndexingLayer>, modifier: Modifier = Modifier) {
    if (layers.isEmpty()) return
    Card(
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (layer in layers) {
                val percent = (layer.progress * 100).toInt().coerceIn(0, 100)
                Text(
                    stringResource(R.string.ft_map_custom_indexing, layer.name, percent),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LinearProgressIndicator(progress = { layer.progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
