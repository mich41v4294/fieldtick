package app.fieldtick.ui.map.layers

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Texture
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.map.ui.MapControlMetrics
import app.fieldtick.ui.map.FindShapeLegend
import app.fieldtick.designsystem.FtTonalButton

/**
 * The on-map legend: a small "Legend · 3" pill that opens one card with a block per active overlay (find shapes, the heat ramp, what
 * the coverage colour means, community sources). Legends used to live inside the layers sheet; here they are next to the map they
 * explain. The caller hides it while a sheet or a bottom card is using the screen (see [LegendRules.pillVisible]).
 */
@Composable
internal fun MapLegend(
    kinds: List<LegendKind>,
    open: Boolean,
    onOpen: (Boolean) -> Unit,
    coverageFootprint: String,
    communityNames: List<String>,
    onCommunityDetails: () -> Unit,
    heat: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val glove = LocalGloveMode.current
    val title = stringResource(R.string.ft_map_legend)
    val collapsed = stringResource(R.string.ft_map_section_collapsed)
    val expanded = stringResource(R.string.ft_map_section_expanded)
    AnimatedContent(open, modifier, label = "legend") { isOpen ->
        if (!isOpen) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 4.dp,
                // As tall as the map FAB row (Near me / locate) at the bottom end, so both share the same centre line.
                modifier = Modifier
                    .heightIn(min = MapControlMetrics.of(glove).fab)
                    .clickable(role = Role.Button) { onOpen(true) }
                    .semantics(mergeDescendants = true) {
                        contentDescription = title
                        stateDescription = collapsed
                    },
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Info, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.size(8.dp))
                    // Large fonts: the count only (the pill would run into the Near me / locate buttons); the name stays spoken.
                    val label = if (LocalDensity.current.fontScale >= 1.5f) "${kinds.size}" else "$title · ${kinds.size}"
                    Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        } else {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 4.dp,
                modifier = Modifier.widthIn(max = 296.dp),
            ) {
                Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).semantics { heading(); stateDescription = expanded })
                        IconButton(onClick = { onOpen(false) }, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
                            Icon(Icons.Rounded.ExpandMore, stringResource(R.string.ft_map_legend_collapse))
                        }
                    }
                    Column(Modifier.padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        for ((i, kind) in kinds.withIndex()) {
                            if (i > 0) HorizontalDivider()
                            when (kind) {
                                LegendKind.FINDS -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(stringResource(R.string.ft_map_layer_finds), style = MaterialTheme.typography.labelLarge)
                                    FindShapeLegend()
                                }
                                LegendKind.HEAT -> heat(Modifier)
                                LegendKind.COVERAGE -> Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Texture, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.size(8.dp))
                                    Text(stringResource(R.string.ft_map_legend_coverage, coverageFootprint), style = MaterialTheme.typography.bodyMedium)
                                }
                                LegendKind.COMMUNITY -> Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(communityNames.joinToString(", "), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                    FtTonalButton(onClick = onCommunityDetails, modifier = Modifier.heightIn(min = if (glove) 56.dp else 48.dp)) {
                                        Text(stringResource(R.string.ft_map_legend_details))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
