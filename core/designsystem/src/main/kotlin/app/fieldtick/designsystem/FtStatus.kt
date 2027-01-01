@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgeDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Default icon of a [FtTone]; state is carried by icon and text, never by colour alone. */
fun ftToneIcon(tone: FtTone): ImageVector = when (tone) {
    FtTone.Neutral -> Icons.Rounded.Info
    FtTone.Ok -> Icons.Rounded.CheckCircle
    FtTone.Warn -> Icons.Rounded.Warning
    FtTone.Error -> Icons.Rounded.Error
    FtTone.Offline -> Icons.Rounded.CloudOff
    FtTone.Syncing -> Icons.Rounded.Sync
}

/**
 * Read-only status: icon + short label in a tinted rounded container. Not interactive (no ripple,
 * no button role). Keep labels to 1-3 words. Where a longer translated label must stay whole (a status
 * line under a list row), raise [maxLines] instead of letting it end in an ellipsis.
 */
@Composable
fun FtStatusChip(
    label: String,
    tone: FtTone,
    modifier: Modifier = Modifier,
    icon: ImageVector = ftToneIcon(tone),
    maxLines: Int = 2,
) {
    val colors = ftToneColors(tone)
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = colors.container,
        contentColor = colors.content,
        border = ftSunlightBorder(1.dp),
    ) {
        Row(
            Modifier.defaultMinSize(minHeight = FtSize.chip).padding(start = FtSpacing.s, end = FtSpacing.m, top = FtSpacing.xs, bottom = FtSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs + FtSpacing.xxs),
        ) {
            Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(FtSize.iconXs))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Notification badge: the small dot (or, with [content], the pill holding a short count) that marks an
 * anchor such as a navigation-bar icon or a settings row. Thin wrapper around Material's `Badge` so the
 * design system stays the one place badges come from; pair it with Material's `BadgedBox` so the badge
 * overlaps its anchor.
 */
@Composable
fun FtBadge(
    modifier: Modifier = Modifier,
    containerColor: Color = BadgeDefaults.containerColor,
    content: (@Composable RowScope.() -> Unit)? = null,
) {
    Badge(modifier = modifier, containerColor = containerColor, content = content)
}

/** Expressive silhouettes cycled by [FtAvatar] so neighbouring members look different. */
@Composable
private fun avatarShape(seed: Int): Shape = when (((seed % 5) + 5) % 5) {
    0 -> MaterialShapes.Cookie9Sided.toShape()
    1 -> MaterialShapes.Clover4Leaf.toShape()
    2 -> MaterialShapes.Sunny.toShape()
    3 -> MaterialShapes.Pill.toShape()
    else -> MaterialShapes.SoftBurst.toShape()
}

/**
 * Member avatar: initials on an expressive shape in the member's colour. Text colour is chosen for
 * contrast. Pass [describe] = null to hide it from TalkBack when the row already names the member.
 */
@Composable
fun FtAvatar(
    initials: String,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = FtSize.avatar,
    shapeSeed: Int = initials.hashCode(),
    describe: String? = null,
) {
    val ink = ftInkOn(color)
    Surface(
        modifier = modifier.size(size),
        shape = avatarShape(shapeSeed),
        color = color,
        contentColor = ink,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                initials,
                fontWeight = FontWeight.Bold,
                // Sized to the shape, not to the font scale: a large system font must not push the initials out of the badge.
                fontSize = with(LocalDensity.current) { (size * 0.4f).toSp() },
                maxLines = 1,
                modifier = if (describe != null) Modifier.semantics { contentDescription = describe } else Modifier.clearAndSetSemantics { },
            )
        }
    }
}

/** One entry of an [FtLegend]. */
data class FtLegendItem(val label: String, val color: Color, val shape: Shape = CircleShape)

/** Swatch + label pairs that wrap onto several lines. */
@Composable
fun FtLegend(items: List<FtLegendItem>, modifier: Modifier = Modifier) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(FtSpacing.l),
        verticalArrangement = Arrangement.spacedBy(FtSpacing.s),
    ) {
        items.forEach { item ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
                Box(Modifier.size(12.dp).background(item.color, item.shape))
                Text(item.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * A live value tile: a small caption (up to two lines), the value and an optional unit. Used for
 * the live screen chips and any "metric" grid. The whole tile is one TalkBack node.
 */
@Composable
fun FtMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    tone: FtTone = FtTone.Neutral,
) {
    val colors = ftToneColors(tone)
    Surface(
        modifier = modifier.semantics(mergeDescendants = true) {},
        shape = MaterialTheme.shapes.large,
        color = colors.container,
        contentColor = colors.content,
        border = ftSunlightBorder(),
    ) {
        Column(
            Modifier.padding(FtSpacing.m).defaultMinSize(minHeight = 88.dp),
            verticalArrangement = Arrangement.spacedBy(FtSpacing.xs),
        ) {
            // Two reserved lines, wraps on words, no ellipsis at normal font size. Keep labels short.
            Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
                Text(
                    label,
                    // Hyphenate a long word at large font sizes instead of cutting it at an arbitrary letter.
                    style = MaterialTheme.typography.labelMedium.copy(hyphens = Hyphens.Auto),
                    color = colors.content,
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.weight(1f),
                )
            }
            FtHeroValue(value = value, unit = unit, valueStyle = MaterialTheme.typography.titleLargeEmphasized)
        }
    }
}

/**
 * A compact status glyph for a dense status row: an icon and an optional value, no container of its own.
 * With [onTap] it is a 48 dp button that announces [description] (and [onClickLabel]); without it, it is
 * information only. [description] always names the state — colour is never the only cue.
 */
@Composable
fun FtStatusGlyph(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    text: String? = null,
    tint: Color? = null,
    /** Tapping opens the page behind the glyph (a 48 dp target); null = an information-only glyph. */
    onTap: (() -> Unit)? = null,
    onClickLabel: String? = null,
    /** Optional long press (a second, less common action); needs [onTap]. */
    onLongTap: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
) {
    val color = tint ?: MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .then(
                if (onTap != null) Modifier.heightIn(min = FtSize.touch).widthIn(min = FtSize.touch).clip(CircleShape).combinedClickable(onClickLabel = onClickLabel, role = Role.Button, onLongClickLabel = onLongClickLabel, onLongClick = onLongTap, onClick = onTap)
                else Modifier.heightIn(min = 36.dp),
            )
            .clearAndSetSemantics {
                contentDescription = description
                if (onTap != null) {
                    role = Role.Button
                    onClick(label = onClickLabel) { onTap(); true }
                    if (onLongTap != null) onLongClick(label = onLongClickLabel) { onLongTap(); true }
                }
            }
            .padding(horizontal = if (onTap != null) FtSpacing.s else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(icon, null, Modifier.size(FtSize.iconSmall), tint = color)
        if (text != null) {
            Text(
                text,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = color,
                maxLines = 1,
            )
        }
    }
}

/**
 * A value-first tile for dense grids (the Live screen's four-across metric row): the big value on top,
 * a wrapped label below, optional [tones] (a level palette) and an "explain" corner that opens [onInfo].
 * The whole tile is one TalkBack node. [FtMetricTile] is the label-first variant for single rows.
 */
@Composable
fun FtValueTile(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    tones: FtToneColors? = null,
    /** Minimum label lines, so the tiles of one row keep the same height. */
    labelLines: Int = 2,
    /** The corner explain affordance; null = no affordance and the tile is not clickable. */
    onInfo: (() -> Unit)? = null,
    infoLabel: String = stringResource(R.string.ft_ds_explain),
) {
    val colors = tones ?: ftToneColors(FtTone.Neutral)
    val sunlight = LocalSunlightMode.current
    val container = if (sunlight) MaterialTheme.colorScheme.surface else colors.container
    val content = if (sunlight) MaterialTheme.colorScheme.onSurface else colors.content
    Surface(
        modifier = modifier
            .then(if (onInfo != null) Modifier.clip(MaterialTheme.shapes.large).clickable(onClickLabel = infoLabel, role = Role.Button, onClick = onInfo) else Modifier)
            .semantics(mergeDescendants = true) {},
        shape = MaterialTheme.shapes.large,
        color = container,
        contentColor = content,
        border = ftSunlightBorder(),
    ) {
        Box {
            Column(Modifier.padding(FtSpacing.m)) {
                // Long values step down a type size instead of being cut ("12 345" must never read "12 34").
                val style = when {
                    value.length <= 5 -> MaterialTheme.typography.titleLarge
                    value.length == 6 -> MaterialTheme.typography.titleMedium
                    else -> MaterialTheme.typography.titleSmall
                }
                Text(
                    value,
                    style = style.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                    color = content,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium.copy(hyphens = Hyphens.Auto),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // Plain-language labels wrap to two lines instead of being cut; minLines keeps every tile in a row the same height.
                    minLines = labelLines,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // The "explain" affordance sits in the corner, so it never takes width from the label.
            if (onInfo != null) {
                Box(Modifier.matchParentSize(), contentAlignment = Alignment.TopEnd) {
                    Icon(Icons.Rounded.Info, null, Modifier.padding(6.dp).size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
