package app.fieldtick.spectrum

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtActionChip
import app.fieldtick.designsystem.FtStatusChip
import app.fieldtick.designsystem.FtTone
import app.fieldtick.designsystem.ftSunlightBorder
import app.fieldtick.designsystem.ftToneColors
import java.text.DateFormat
import java.util.Date

/**
 * "Calibrated in app · 24 Dec 2026" above the plot when an in-app energy calibration is in use, or "Calibration
 * outdated · …" (warning colours) when the detector's own coefficients have changed since it was made. Live: a chip that
 * opens the calibration wizard (its first page shows the current calibration, the change and the history). Snapshot:
 * read-only, it describes how the spectrum was saved.
 */
@Composable
internal fun CalibrationChip(badge: CalibrationBadge, live: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val date = badge.madeWallMs?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) }
        ?: badge.version?.let { stringResource(R.string.sp_cal_chip_version, it) }.orEmpty()
    val label = stringResource(if (badge.stale) R.string.sp_cal_chip_stale else R.string.sp_cal_chip_app, date).trimEnd(' ', '·')
    // TalkBack hears why it matters when stale, not only the short label.
    val description = if (badge.stale) label + ". " + stringResource(R.string.ec_current_changed) else label
    if (!live) {
        FtStatusChip(label, if (badge.stale) FtTone.Warn else FtTone.Neutral, modifier.semantics(mergeDescendants = true) { contentDescription = description })
        return
    }
    val scheme = MaterialTheme.colorScheme
    FtActionChip(
        onClick = onOpen,
        label = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        leadingIcon = {
            Icon(
                if (badge.stale) Icons.Rounded.Warning else Icons.Rounded.Tune,
                contentDescription = null,
                modifier = Modifier.size(AssistChipDefaults.IconSize),
            )
        },
        colors = if (badge.stale) {
            // The app's warning tone (same as FtBanner/FtStatusChip Warn), icon in its accent colour.
            val warn = ftToneColors(FtTone.Warn)
            AssistChipDefaults.assistChipColors(containerColor = warn.container, labelColor = warn.content, leadingIconContentColor = warn.accent)
        } else {
            AssistChipDefaults.assistChipColors(
                containerColor = scheme.secondaryContainer, labelColor = scheme.onSecondaryContainer, leadingIconContentColor = scheme.onSecondaryContainer,
            )
        },
        border = ftSunlightBorder(1.dp),
        modifier = modifier.semantics { contentDescription = description },
    )
}

/**
 * "Uncalibrated, run Energy calibration" above the plot of a spectrum whose energy is the channel number (audio-input
 * detector before its two-peak calibration). Live: opens the calibration wizard. Snapshot: read-only status.
 */
@Composable
internal fun UncalibratedChip(live: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.sp_uncal_chip)
    val description = stringResource(R.string.sp_uncal_chip_cd)
    if (!live) {
        FtStatusChip(label, FtTone.Warn, modifier.semantics(mergeDescendants = true) { contentDescription = description })
        return
    }
    val warn = ftToneColors(FtTone.Warn)
    FtActionChip(
        onClick = onOpen,
        label = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Rounded.Warning, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
        colors = AssistChipDefaults.assistChipColors(containerColor = warn.container, labelColor = warn.content, leadingIconContentColor = warn.accent),
        border = ftSunlightBorder(1.dp),
        modifier = modifier.semantics { contentDescription = description },
    )
}
