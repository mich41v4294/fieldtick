package app.fieldtick.wear.ui

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.MaterialTheme

/**
 * The watch's text roles that go beyond the Wear M3 typography: the alarm screen and the big readings are fixed-geometry
 * heroes on a round display, so their size is a pinned range (autosize) instead of a free `fontSize`. Every role starts from a
 * `MaterialTheme.typography` style (font family, tracking) and only pins what the role needs; the sizes are the ones the 40 mm
 * layout was tuned with, so change them together with the screenshots. System font scale is capped by [CapFontScale].
 */
object WearType {
    /** Alarm level name ("Danger"): one line that shrinks to fit. */
    val alarmTitleAutoSize: TextAutoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 28.sp, stepSize = 1.sp)

    /** The alarm value line on 40 mm watches: one line that shrinks, the ratio must never be cut off. */
    val alarmValueCompactAutoSize: TextAutoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 17.sp, stepSize = 1.sp)

    /** The LIVE hero number: 24 to 52 sp (42 on small screens) in 2 sp steps. */
    fun heroAutoSize(compact: Boolean): TextAutoSize =
        TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = if (compact) 42.sp else 52.sp, stepSize = 2.sp)

    @Composable
    private fun pinned(base: TextStyle, size: TextUnit, weight: FontWeight): TextStyle =
        base.copy(fontSize = size, fontWeight = weight, lineHeight = TextUnit.Unspecified, textAlign = TextAlign.Center)

    /** The alarm level name when autosize drives the size. */
    @Composable
    fun alarmTitle(): TextStyle = MaterialTheme.typography.titleLarge.copy(
        fontSize = TextUnit.Unspecified, lineHeight = TextUnit.Unspecified, fontWeight = FontWeight.Black, textAlign = TextAlign.Center,
    )

    /** Alarm text under the title (what tripped). */
    @Composable
    fun alarmDetail(): TextStyle = pinned(MaterialTheme.typography.bodyMedium, 15.sp, FontWeight.SemiBold)

    /** Alarm hint ("raised on the watch itself"). */
    @Composable
    fun alarmHint(): TextStyle = pinned(MaterialTheme.typography.bodySmall, 12.sp, FontWeight.Normal)

    /** Alarm value line (dose rate and ratio). */
    @Composable
    fun alarmValue(): TextStyle = pinned(MaterialTheme.typography.titleSmall, 17.sp, FontWeight.Bold)

    /** The alarm value line on 40 mm watches, size comes from autosize. */
    @Composable
    fun alarmValueCompact(): TextStyle = MaterialTheme.typography.titleSmall.copy(
        fontSize = TextUnit.Unspecified, lineHeight = TextUnit.Unspecified, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
    )

    /** Label of the edge Acknowledge button. */
    @Composable
    fun alarmAction(): TextStyle = MaterialTheme.typography.labelLarge.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold, lineHeight = TextUnit.Unspecified)

    /** A full-width statement in the middle of the LIVE page ("No data"). */
    @Composable
    fun statement(size: TextUnit, weight: FontWeight): TextStyle = pinned(MaterialTheme.typography.titleLarge, size, weight)
}
