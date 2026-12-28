package app.fieldtick.sessions.spectra

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import app.fieldtick.signal.spectrum.SpectralTrack
import java.text.NumberFormat

/**
 * "Spectrum of this stretch": the slices between [fromMs] and [toMs] summed into one spectrum with its live time, counts, count
 * rate and the K / U / Th shares (indicative). "Open in Spectrum" saves it as a spectrum of the walk and shows it there, where the
 * isotope hints and the peak analysis are.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StretchSheet(
    spectra: SessionSpectraUi,
    fromMs: Long,
    toMs: Long,
    onOpenInSpectrum: (Long, Long) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        StretchContent(spectra, fromMs, toMs, onOpenInSpectrum, Modifier.navigationBarsPadding())
    }
}

/** The body of [StretchSheet] (also drawn on its own by the screenshot tests). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StretchContent(
    spectra: SessionSpectraUi,
    fromMs: Long,
    toMs: Long,
    onOpenInSpectrum: (Long, Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val sum = remember(spectra, fromMs, toMs) { SpectralTrack.sum(spectra.slices, fromMs, toMs) }
    val used = remember(spectra, fromMs, toMs) { spectra.slices.count { it.midMs in fromMs..toMs } }
    val shares = remember(sum) { sum?.let { SpectralTrack.shares(it) } }
    val ints = NumberFormat.getIntegerInstance(locale)
        Column(
            modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.swalk_sheet_title), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.swalk_sheet_range, SessionFormat.time(fromMs, locale, zone), SessionFormat.time(toMs, locale, zone)) +
                    " · " + stringResource(R.string.swalk_slices_used, used),
                style = MaterialTheme.typography.bodyMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (sum == null) {
                Text(stringResource(R.string.swalk_empty_stretch), style = MaterialTheme.typography.bodyLarge)
                return@Column
            }
            SpectrumMiniPlot(sum.counts, sum.calibration, Modifier.fillMaxWidth().height(160.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Fact(stringResource(R.string.swalk_live), SessionFormat.duration((sum.liveTimeS * 1000).toLong()))
                Fact(stringResource(R.string.swalk_counts), ints.format(sum.totalCounts.toLong()))
                Fact(stringResource(R.string.swalk_rate), String.format(locale, "%.1f\u00A0cps", sum.totalCounts / sum.liveTimeS))
            }
            Text(stringResource(R.string.swalk_chain_title), style = MaterialTheme.typography.titleMedium)
            if (shares == null) {
                Text(stringResource(R.string.swalk_chain_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                ShareBar(
                    listOf(
                        Triple(stringResource(R.string.swalk_chain_k), shares.k, ChainColours.K),
                        Triple(stringResource(R.string.swalk_chain_u), shares.u, ChainColours.U),
                        Triple(stringResource(R.string.swalk_chain_th), shares.th, ChainColours.TH),
                    ),
                )
            }
            Text(stringResource(R.string.swalk_chain_note), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { onOpenInSpectrum(fromMs, toMs) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.swalk_open_spectrum)) }
            Box(Modifier.height(8.dp))
        }
}

@Composable
private fun Fact(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium.tabular())
    }
}

/** One bar split into the K, U and Th shares (percent written out next to each name: colour is never the only cue). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShareBar(parts: List<Triple<String, Double, Int>>) {
    val labels = parts.map { (n, s, _) -> stringResource(R.string.swalk_chain_share, n, Math.round(s * 100).toInt()) }
    val text = labels.joinToString(", ")
    Column(Modifier.semantics(mergeDescendants = true) { contentDescription = text }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().height(14.dp).clip(MaterialTheme.shapes.small)) {
            for ((_, share, argb) in parts) {
                if (share > 0.005) Box(Modifier.weight(share.toFloat()).height(14.dp).background(Color(argb)))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for ((i, p) in parts.withIndex()) {
                val argb = p.third
                Row {
                    Box(Modifier.size(10.dp).clip(MaterialTheme.shapes.extraSmall).background(Color(argb)))
                    Box(Modifier.width(6.dp))
                    Text(labels[i], style = MaterialTheme.typography.labelLarge.tabular())
                }
            }
        }
    }
}
