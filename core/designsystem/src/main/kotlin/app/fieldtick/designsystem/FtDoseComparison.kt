package app.fieldtick.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import app.fieldtick.model.DoseFormat
import app.fieldtick.model.dose.DoseComparison
import app.fieldtick.model.dose.DoseRefId
import app.fieldtick.model.dose.DoseReferences
import java.util.Locale

/**
 * "In everyday terms": a measured dose [microSv] as a few comparisons ("≈ 12× chest X-ray") picked for its size
 * ([DoseReferences.compare]), an info button saying the values are approximate and that the detector's ambient dose
 * equivalent is not the medical effective dose, and an expandable ladder of all reference points on a log scale with the
 * dose marked in place. Draws nothing when the dose is zero, negative or not a number. One implementation for the dose
 * log, session detail and anywhere else a total dose is shown.
 */
@Composable
fun FtDoseComparison(microSv: Double, modifier: Modifier = Modifier, initiallyExpanded: Boolean = false) {
    val comparisons = remember(microSv) { DoseReferences.compare(microSv) }
    if (comparisons.isEmpty()) return
    val locale = LocalConfiguration.current.locales[0]
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    FtSection(modifier = modifier, header = stringResource(R.string.ft_ds_dc_header)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
                for (c in comparisons) {
                    Text(comparisonText(c, locale), style = MaterialTheme.typography.titleMedium)
                }
            }
            FtInfoButton(title = stringResource(R.string.ft_ds_dc_info_title), body = stringResource(R.string.ft_ds_dc_info_body))
        }
        Text(
            stringResource(R.string.ft_ds_dc_footnote),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FtTonalButton(onClick = { expanded = !expanded }) {
            Text(stringResource(if (expanded) R.string.ft_ds_dc_hide_all else R.string.ft_ds_dc_show_all))
        }
        if (expanded) DoseLadder(microSv, locale)
    }
}

@Composable
private fun comparisonText(c: DoseComparison, locale: Locale): String =
    if (c.lessThanOne) stringResource(R.string.ft_ds_dc_less)
    else stringResource(R.string.ft_ds_dc_times, DoseFormat.significant(c.ratio, digits = 2, trimZeros = true, locale = locale), c.ref.label())

/** All reference points by size with the user's dose inserted at its place; the bar length is the log-scale position. */
@Composable
private fun DoseLadder(microSv: Double, locale: Locale) {
    // Entries sorted by dose; null stands for the user's own dose.
    val entries: List<DoseRefId?> = remember(microSv) {
        val before = DoseReferences.all.takeWhile { it.microSv <= microSv }
        before + listOf(null) + DoseReferences.all.drop(before.size)
    }
    Column(verticalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
        Text(
            stringResource(R.string.ft_ds_dc_ladder_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        for (e in entries) {
            val mine = e == null
            val dose = if (e == null) microSv else e.microSv
            val label = if (e == null) stringResource(R.string.ft_ds_dc_you) else e.label()
            val value = (if (mine) DoseFormat.dose(dose, locale) else DoseFormat.approxDose(dose, locale = locale)).toString()
            val barColor = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
            Column(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(FtSpacing.xs),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
                    Text(
                        label,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (mine) FontWeight.Bold else null,
                        color = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        value,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (mine) FontWeight.Bold else null,
                    )
                }
                // Decorative: the label and the value say the same in text.
                Box(
                    Modifier.fillMaxWidth().height(FtSpacing.s).background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.extraSmall),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(DoseReferences.logFraction(dose).coerceAtLeast(MIN_BAR))
                            .height(FtSpacing.s)
                            .background(barColor, MaterialTheme.shapes.extraSmall),
                    )
                }
            }
        }
    }
}

/** Shortest bar, so the smallest reference is still visible. */
private const val MIN_BAR = 0.02f

@Composable
private fun DoseRefId.label(): String = stringResource(
    when (this) {
        DoseRefId.BANANA -> R.string.ft_ds_dc_ref_banana
        DoseRefId.FLIGHT_HOUR -> R.string.ft_ds_dc_ref_flight_hour
        DoseRefId.DENTAL_XRAY -> R.string.ft_ds_dc_ref_dental
        DoseRefId.NATURAL_DAY -> R.string.ft_ds_dc_ref_natural_day
        DoseRefId.TRANSATLANTIC_FLIGHT -> R.string.ft_ds_dc_ref_transatlantic
        DoseRefId.CHEST_XRAY -> R.string.ft_ds_dc_ref_chest_xray
        DoseRefId.MAMMOGRAM -> R.string.ft_ds_dc_ref_mammogram
        DoseRefId.HEAD_CT -> R.string.ft_ds_dc_ref_head_ct
        DoseRefId.NATURAL_YEAR -> R.string.ft_ds_dc_ref_natural_year
        DoseRefId.CHEST_CT -> R.string.ft_ds_dc_ref_chest_ct
        DoseRefId.ABDOMEN_CT -> R.string.ft_ds_dc_ref_abdomen_ct
        DoseRefId.OCCUPATIONAL_LIMIT -> R.string.ft_ds_dc_ref_limit
    },
)
