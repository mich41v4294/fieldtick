package app.fieldtick.sessions.ui.common

import app.fieldtick.designsystem.LevelColors
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dangerous
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.data.db.FindVisibility
import app.fieldtick.designsystem.levelColor
import app.fieldtick.designsystem.levelInk
import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.R
import java.util.Locale

/** Locale of the current configuration (drives decimal commas in cs/sk). */
@Composable
@ReadOnlyComposable
fun currentLocale(): Locale = LocalConfiguration.current.locales.let { if (it.isEmpty) Locale.ROOT else it[0] }

/** Tabular (fixed-width) digits so values don't jitter. */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

@Composable
@ReadOnlyComposable
fun levelLabel(level: AlarmLevel): String = stringResource(
    when (level) {
        AlarmLevel.NONE -> R.string.st_level_none
        AlarmLevel.NOTICE -> R.string.st_level_notice
        AlarmLevel.WARNING -> R.string.st_level_warning
        AlarmLevel.DANGER -> R.string.st_level_danger
        AlarmLevel.CONNECTION_LOST -> R.string.st_level_lost
    },
)

fun levelIcon(level: AlarmLevel): ImageVector = when (level) {
    AlarmLevel.NONE -> Icons.Rounded.CheckCircle
    AlarmLevel.NOTICE -> Icons.Rounded.TrendingUp
    AlarmLevel.WARNING -> Icons.Rounded.Warning
    AlarmLevel.DANGER -> Icons.Rounded.Dangerous
    AlarmLevel.CONNECTION_LOST -> Icons.Rounded.LinkOff
}

/** WCAG 2.x contrast ratio between two colours. */
internal fun contrastRatio(first: Color, second: Color): Float {
    val firstLuminance = first.luminance()
    val secondLuminance = second.luminance()
    val lighter = maxOf(firstLuminance, secondLuminance)
    val darker = minOf(firstLuminance, secondLuminance)
    return (lighter + 0.05f) / (darker + 0.05f)
}

/**
 * Keeps the semantic hue while adjusting it towards black or white until the label meets WCAG AA.
 * The target is selected from the actual background, so dynamic colour schemes are handled too.
 */
internal fun readableColor(base: Color, background: Color, minimumContrast: Float = 4.5f): Color {
    if (contrastRatio(base, background) >= minimumContrast) return base
    val target = if (contrastRatio(Color.Black, background) >= contrastRatio(Color.White, background)) {
        Color.Black
    } else {
        Color.White
    }
    val steps = 20
    for (step in 1..steps) {
        val candidate = lerpColor(base, target, step / steps.toFloat())
        if (contrastRatio(candidate, background) >= minimumContrast) return candidate
    }
    return target
}

internal fun levelContentOn(level: AlarmLevel, background: Color): Color =
    readableColor(LevelColors.of(level, background.luminance() < 0.5f), background)

internal fun levelContainerOn(level: AlarmLevel, surface: Color, container: Color): Color {
    val c = LevelColors.of(level, surface.luminance() < 0.5f)
    return c.copy(alpha = if (surface.luminance() < 0.4f) 0.30f else 0.14f).compositeOver(container)
}

/** Level colour adjusted to stay legible as *text/foreground* on the current surface. */
@Composable
@ReadOnlyComposable
fun levelContentColor(level: AlarmLevel): Color = levelContentOn(
    level,
    MaterialTheme.colorScheme.surface,
)

/** Soft container tint of the level colour for chips/badges on the current surface. */
@Composable
@ReadOnlyComposable
fun levelContainerColor(level: AlarmLevel): Color = levelContainerOn(
    level,
    MaterialTheme.colorScheme.surface,
    MaterialTheme.colorScheme.surfaceContainerLow,
)

internal fun lerpColor(a: Color, b: Color, t: Float) = Color(
    red = a.red + (b.red - a.red) * t,
    green = a.green + (b.green - a.green) * t,
    blue = a.blue + (b.blue - a.blue) * t,
    alpha = a.alpha + (b.alpha - a.alpha) * t,
)

/** Pill with a level icon and label; colour is never the only cue. */
@Composable
fun LevelBadge(level: AlarmLevel, modifier: Modifier = Modifier, text: String = levelLabel(level)) {
    val container = levelContainerColor(level)
    val content = levelContentOn(level, container)
    Surface(shape = CircleShape, color = container, modifier = modifier) {
        Row(Modifier.padding(start = 8.dp, end = 10.dp, top = 3.dp, bottom = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(levelIcon(level), null, Modifier.size(14.dp), tint = content)
            Spacer(Modifier.size(4.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, color = content, maxLines = 1)
        }
    }
}

/**
 * Expressive level glyph: a Material shape that gets spikier as the level rises (cookie → sunny →
 * soft burst → burst), filled with the fixed level colour, with the level icon on top.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LevelShape(level: AlarmLevel, modifier: Modifier = Modifier, size: Dp = 44.dp) {
    val polygon = when (level) {
        AlarmLevel.NONE -> MaterialShapes.Cookie9Sided
        AlarmLevel.NOTICE -> MaterialShapes.Sunny
        AlarmLevel.WARNING -> MaterialShapes.SoftBurst
        AlarmLevel.DANGER -> MaterialShapes.Burst
        AlarmLevel.CONNECTION_LOST -> MaterialShapes.Ghostish
    }
    val color = levelColor(level)
    Box(
        modifier
            .size(size)
            .background(color, polygon.toShape()),
        contentAlignment = Alignment.Center,
    ) {
        Icon(levelIcon(level), levelLabel(level), Modifier.size(size * 0.45f), tint = levelInk(level))
    }
}

@Composable
fun PrivacyIcon(isPrivate: Boolean, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Icon(
        if (isPrivate) Icons.Rounded.Lock else Icons.Rounded.Public,
        stringResource(if (isPrivate) R.string.st_private_cd else R.string.st_public_cd),
        modifier.size(18.dp),
        tint = tint,
    )
}

/** Lock (Private), people (Group) or globe (Shareable) for a find. */
@Composable
fun VisibilityIcon(visibility: FindVisibility, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Icon(
        visibilityIcon(visibility),
        stringResource(
            when (visibility) {
                FindVisibility.PRIVATE -> R.string.st_private_cd
                FindVisibility.GROUP -> R.string.st_group_cd
                FindVisibility.PUBLIC -> R.string.st_public_cd
            },
        ),
        modifier.size(18.dp),
        tint = tint,
    )
}

fun visibilityIcon(visibility: FindVisibility): ImageVector = when (visibility) {
    FindVisibility.PRIVATE -> Icons.Rounded.Lock
    FindVisibility.GROUP -> Icons.Rounded.Groups
    FindVisibility.PUBLIC -> Icons.Rounded.Public
}

@Composable
fun visibilityLabel(visibility: FindVisibility): String = stringResource(
    when (visibility) {
        FindVisibility.PRIVATE -> R.string.st_private
        FindVisibility.GROUP -> R.string.st_vis_group
        FindVisibility.PUBLIC -> R.string.st_public
    },
)

/** Small "label over value" stat; [value] uses tabular digits. Announced as one phrase. */
@Composable
fun Stat(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    emphasized: Boolean = false,
) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                value,
                style = (if (emphasized) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium)
                    .tabular().copy(fontWeight = FontWeight.SemiBold),
                color = valueColor,
                maxLines = 1,
            )
            if (unit != null) {
                Spacer(Modifier.size(3.dp))
                Text(
                    unit,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = if (emphasized) 4.dp else 2.dp),
                    maxLines = 1,
                )
            }
        }
    }
}

/** Tile with an icon, label and big value (session header stats). */
@Composable
fun StatTile(
    icon: ImageVector,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    accent: Color = MaterialTheme.colorScheme.primary,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    supporting: String? = null,
) {
    Surface(color = container, shape = MaterialTheme.shapes.large, modifier = modifier) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(18.dp), tint = accent)
                Spacer(Modifier.size(6.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(6.dp))
            // Flow, so at the largest font the unit drops under the value instead of being cut ("μSv/").
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.Bottom) {
                Text(value, style = MaterialTheme.typography.headlineSmall.tabular().copy(fontWeight = FontWeight.SemiBold), maxLines = 1)
                if (unit != null) {
                    Text(unit, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp), maxLines = 1)
                }
            }
            if (supporting != null) {
                Text(supporting, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Centered empty/zero state with an expressive shape behind the icon. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(120.dp).background(MaterialTheme.colorScheme.primaryContainer, MaterialShapes.Cookie12Sided.toShape()),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(
            body,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 420.dp),
        )
        action?.invoke()
    }
}

/** Section title inside scrolling content. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(top = 20.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        trailing?.invoke()
    }
}

/** "Recording" pill with a dot. */
@Composable
fun RecordingPill(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.st_recording)
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.errorContainer, modifier = modifier.clearAndSetSemantics { contentDescription = label }) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.error, CircleShape))
            Spacer(Modifier.size(6.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}
