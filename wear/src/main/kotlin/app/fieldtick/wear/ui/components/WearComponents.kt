package app.fieldtick.wear.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonColors
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import app.fieldtick.model.AlarmLevel
import app.fieldtick.wear.ui.levelColor
import app.fieldtick.wear.ui.onLevelColor

/** How loud a [WearActionButton] is: the tonal default, or the "needs your attention" notice colour (a level colour with its ink). */
enum class WearActionTone { Tonal, Attention }

/**
 * The one list button of the watch pages (Actions, Status): icon, label and an optional second line inside a transforming
 * list. [WearActionTone.Attention] fills it with the NOTICE level colour of the shared palette and its ink, so a prompt such as
 * "notifications are off" looks like the heads-up level everywhere; never a hand-picked black or amber.
 */
@Composable
fun WearActionButton(
    scope: TransformingLazyColumnItemScope,
    spec: TransformationSpec,
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    secondary: String? = null,
    enabled: Boolean = true,
    tone: WearActionTone = WearActionTone.Tonal,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().transformedHeight(scope, spec),
        transformation = with(scope) { SurfaceTransformation(spec) },
        colors = wearActionColors(tone),
        icon = { Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize)) },
        secondaryLabel = secondary?.let { { Text(it) } },
        label = { Text(label) },
    )
}

@Composable
private fun wearActionColors(tone: WearActionTone): ButtonColors = when (tone) {
    WearActionTone.Tonal -> ButtonDefaults.filledTonalButtonColors()
    WearActionTone.Attention -> {
        val ink = onLevelColor(AlarmLevel.NOTICE)
        ButtonDefaults.buttonColors(
            containerColor = levelColor(AlarmLevel.NOTICE),
            contentColor = ink,
            secondaryContentColor = ink,
            iconColor = ink,
        )
    }
}

/** Container weight of a [WearStatusCard]: the regular card, or the quieter one used for log-like rows. */
enum class WearCardLevel { Regular, Quiet }

/**
 * A read-only card of the Status page (phone link, battery, alarm history): one container shape and padding for every row, so
 * the page does not mix 24 dp and 20 dp corners. The whole card is one TalkBack node.
 */
@Composable
fun WearStatusCard(
    scope: TransformingLazyColumnItemScope,
    spec: TransformationSpec,
    modifier: Modifier = Modifier,
    level: WearCardLevel = WearCardLevel.Regular,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    content: @Composable () -> Unit,
) {
    val container = when (level) {
        WearCardLevel.Regular -> MaterialTheme.colorScheme.surfaceContainer
        WearCardLevel.Quiet -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    Box(
        modifier
            .fillMaxWidth()
            .transformedHeight(scope, spec)
            .background(container, MaterialTheme.shapes.large)
            .padding(contentPadding)
            .semantics(mergeDescendants = true) {},
    ) { content() }
}
