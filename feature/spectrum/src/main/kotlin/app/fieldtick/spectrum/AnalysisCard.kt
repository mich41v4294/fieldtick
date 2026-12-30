package app.fieldtick.spectrum

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.signal.spectrum.Chain
import app.fieldtick.signal.spectrum.ChainEvidence
import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.KuthCalibrationKind
import app.fieldtick.signal.spectrum.KuthGeometry
import app.fieldtick.signal.spectrum.KuthResult
import app.fieldtick.signal.spectrum.LineEvidence
import app.fieldtick.signal.spectrum.NuclideCatalog
import java.util.Locale
import kotlin.math.abs
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.ftTouchTarget

@Composable
internal fun chainName(c: Chain): String = stringResource(
    when (c) {
        Chain.K40 -> R.string.sp_an_chain_k40
        Chain.U238 -> R.string.sp_an_chain_u238
        Chain.TH232 -> R.string.sp_an_chain_th232
        Chain.CS137 -> R.string.sp_an_chain_cs137
        Chain.CO60 -> R.string.sp_an_chain_co60
        Chain.AM241 -> R.string.sp_an_chain_am241
        Chain.I131 -> R.string.sp_an_chain_i131
    },
)

@Composable
private fun confidenceWord(c: HintConfidence): String = stringResource(
    when (c) {
        HintConfidence.HIGH -> R.string.sp_an_conf_high
        HintConfidence.MEDIUM -> R.string.sp_an_conf_medium
        else -> R.string.sp_an_conf_low
    },
)

/** Numbers with a decimal count that follows their magnitude (more digits for small values). */
private fun decimalsFor(v: Double): Int = when {
    abs(v) >= 100 -> 0
    abs(v) >= 10 -> 1
    else -> 2
}

@Composable
private fun num(v: Double, decimals: Int): String = Fmt.decimal(String.format(Locale.ROOT, "%.${decimals}f", v), uiLocale())

/**
 * "Analysis" panel: chain identification ("Likely: Th-232 chain (high), …"), the main chain's gamma lines with
 * Currie detection limits, and the K/U/Th concentration estimate with its calibration state. Renders nothing
 * until an identification exists. Everything is indicative.
 */
@Composable
internal fun AnalysisCard(
    analysis: SpectrumAnalysisResult?,
    hasBackground: Boolean,
    referenceCount: Int,
    geometry: KuthGeometry,
    actions: SpectrumActions,
    modifier: Modifier = Modifier,
    onNuclide: (String) -> Unit = {},
) {
    val id = analysis?.identification ?: return
    val scheme = MaterialTheme.colorScheme
    var showCalibrate by rememberSaveable { mutableStateOf(false) }
    Surface(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = scheme.surfaceContainer, border = cardBorder()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.sp_an_title), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
            // ---- Chains ----------------------------------------------------------------------------
            if (id.chains.isEmpty()) {
                Text(stringResource(R.string.sp_an_none), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
            } else {
                val list = id.chains.map { e -> stringResource(R.string.sp_an_chain_conf, chainName(e.chain), confidenceWord(e.confidence)) }.joinToString(", ")
                Text(stringResource(R.string.sp_an_likely, list), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                val main: ChainEvidence = id.chains.first()
                if (main.lines.isNotEmpty()) {
                    Text(stringResource(R.string.sp_an_lines_title), style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { for (l in main.lines) LineRow(l, onNuclide) }
                    Text(stringResource(R.string.sp_an_lines_hint), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            // ---- K / U / Th --------------------------------------------------------------------------
            Text(stringResource(R.string.sp_an_kuth_title), style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
            val kuth = analysis.kuth
            when {
                !hasBackground -> Text(stringResource(R.string.sp_an_kuth_need_bg), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                kuth == null -> Text(stringResource(R.string.sp_an_kuth_no_cal), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                else -> {
                    KuthRows(kuth)
                    Text(
                        if (kuth.calibration == KuthCalibrationKind.USER_REFERENCE) stringResource(R.string.sp_an_kuth_cal_user, referenceCount)
                        else stringResource(R.string.sp_an_kuth_cal_rough),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Text(stringResource(R.string.sp_an_kuth_note), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FtTonalButton(onClick = { showCalibrate = true }, enabled = hasBackground) { Text(stringResource(R.string.sp_an_calibrate)) }
                if (referenceCount > 0) FtTonalButton(onClick = actions::onClearKuthReferences) { Text(stringResource(R.string.sp_an_calibrate_clear)) }
            }
            Text(stringResource(R.string.sp_disclaimer), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
    }
    if (showCalibrate) KuthReferenceDialog(
        geometry = geometry,
        onGeometry = actions::onKuthGeometryChange,
        onDismiss = { showCalibrate = false },
        onAdd = { k, u, th -> showCalibrate = false; actions.onAddKuthReference(k, u, th) },
    )
}

@Composable
private fun LineRow(l: LineEvidence, onNuclide: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val label = stringResource(R.string.sp_an_line_label, l.nuclide, num(l.energyKeV, 0))
    val value = if (l.detected) stringResource(R.string.sp_an_line_net, num(l.net, 0), num(l.netSigma, 0))
    else stringResource(R.string.sp_an_line_below, num(l.detectionLimit, 0))
    // The whole row opens the nuclide's info sheet (also the way to it without touching the plot).
    val known = NuclideCatalog.facts(l.nuclide) != null
    val open = stringResource(R.string.sp_iso_about, l.nuclide)
    Column(
        if (known) Modifier.fillMaxWidth().clickable(onClickLabel = open, role = Role.Button) { onNuclide(l.nuclide) }.ftTouchTarget() else Modifier,
        verticalArrangement = if (known) Arrangement.Center else Arrangement.Top,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, modifier = Modifier.weight(1f, fill = false).padding(end = 12.dp))
            Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = if (l.detected) scheme.onSurface else scheme.onSurfaceVariant, textAlign = TextAlign.End)
        }
        if (l.overlapsWith.isNotEmpty()) {
            val shared = l.overlapsWith.map { c -> chainName(c) }.joinToString(", ")
            Text(stringResource(R.string.sp_an_line_shared, shared), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun KuthRows(r: KuthResult) {
    val scheme = MaterialTheme.colorScheme
    @Composable
    fun row(name: String, text: String) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, modifier = Modifier.weight(1f, fill = false).padding(end = 12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = scheme.onSurface, textAlign = TextAlign.End)
    }
    @Composable
    fun txt(value: Double, sigma: Double, ok: Int, below: Int): String {
        val d = decimalsFor(maxOf(abs(value), sigma))
        return if (r.significant(value, sigma)) stringResource(ok, num(value, d), num(sigma, d))
        else stringResource(below, num(r.upperLimit(value, sigma), decimalsFor(r.upperLimit(value, sigma))))
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        row(stringResource(R.string.sp_an_kuth_k), txt(r.kPercent, r.kSigma, R.string.sp_an_value_percent, R.string.sp_an_value_percent_below))
        row(stringResource(R.string.sp_an_kuth_u), txt(r.uPpm, r.uSigma, R.string.sp_an_value_ppm, R.string.sp_an_value_ppm_below))
        row(stringResource(R.string.sp_an_kuth_th), txt(r.thPpm, r.thSigma, R.string.sp_an_value_ppm, R.string.sp_an_value_ppm_below))
        val ratio = r.uToTh
        val rs = r.uToThSigma
        if (ratio != null && rs != null) row(stringResource(R.string.sp_an_kuth_ratio), stringResource(R.string.sp_an_value_ratio, num(ratio, 2), num(rs, 2)))
    }
}

@Composable
internal fun KuthReferenceDialog(
    geometry: KuthGeometry,
    onGeometry: (KuthGeometry) -> Unit,
    onDismiss: () -> Unit,
    onAdd: (Double, Double, Double) -> Unit,
) {
    var k by rememberSaveable { mutableStateOf("") }
    var u by rememberSaveable { mutableStateOf("") }
    var th by rememberSaveable { mutableStateOf("") }
    fun parse(s: String): Double? = s.trim().replace(',', '.').let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() }?.takeIf { it >= 0 && it.isFinite() }
    val pk = parse(k)
    val pu = parse(u)
    val pt = parse(th)
    val valid = pk != null && pu != null && pt != null && (pk > 0 || pu > 0 || pt > 0)
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sp_an_calibrate_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.sp_an_calibrate_body), style = MaterialTheme.typography.bodyMedium)
                for ((value, set, label) in listOf(
                    Triple(k, { s: String -> k = s }, R.string.sp_an_field_k),
                    Triple(u, { s: String -> u = s }, R.string.sp_an_field_u),
                    Triple(th, { s: String -> th = s }, R.string.sp_an_field_th),
                )) {
                    OutlinedTextField(
                        value = value, onValueChange = set, label = { Text(stringResource(label)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        isError = parse(value) == null, modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(stringResource(R.string.sp_an_calibrate_geometry), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (g in KuthGeometry.entries) {
                        FilterChip(
                            selected = g == geometry, onClick = { onGeometry(g) },
                            label = {
                                Text(
                                    stringResource(
                                        when (g) {
                                            KuthGeometry.GROUND_2PI -> R.string.sp_an_geo_ground
                                            KuthGeometry.SAMPLE_CONTACT -> R.string.sp_an_geo_contact
                                            KuthGeometry.SAMPLE_BOX -> R.string.sp_an_geo_box
                                        },
                                    ),
                                )
                            },
                        )
                    }
                }
            }
        },
        confirmButton = { FtDialogConfirmButton(onClick = { onAdd(pk ?: 0.0, pu ?: 0.0, pt ?: 0.0) }, enabled = valid) { Text(stringResource(R.string.sp_an_calibrate_add)) } },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.sp_cancel)) } },
    )
}
