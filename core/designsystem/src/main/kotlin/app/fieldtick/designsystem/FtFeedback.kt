@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/** A number with its unit on a shared baseline, announced as one phrase ("0.12 microsieverts per hour"-style text comes from the caller's [description]). */
@Composable
fun FtHeroValue(
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    valueStyle: TextStyle = MaterialTheme.typography.displayMediumEmphasized,
    unitStyle: TextStyle = MaterialTheme.typography.titleMedium,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    description: String? = null,
) {
    if (unit != null && androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f) {
        // Large fonts: three tiles across a row cannot hold "value unit" side by side, so the unit wraps to its own line
        // instead of being clipped.
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(
            modifier.semantics(mergeDescendants = true) { if (description != null) contentDescription = description },
            horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs + 2.dp),
            itemVerticalAlignment = Alignment.Bottom,
        ) {
            Text(value, style = valueStyle, color = color, maxLines = 1)
            Text(unit, style = unitStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    Row(
        modifier.semantics(mergeDescendants = true) { if (description != null) contentDescription = description },
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs + 2.dp),
    ) {
        Text(value, style = valueStyle, color = color, maxLines = 1, modifier = Modifier.alignByBaseline())
        if (unit != null) {
            Text(
                unit, style = unitStyle, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.alignByBaseline(),
            )
        }
    }
}

/**
 * Shared caution shown wherever counts per second are the primary or selected unit: cps is a
 * relative value that depends on the detector, so it must not be compared between detectors.
 */
@Composable
fun ftCpsCompareNote(): String = stringResource(R.string.ft_ds_cps_compare_note)
