package app.fieldtick.spectrum

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.TrendingUp
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.IsotopeHint
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.signal.spectrum.SourceHint
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max

/** "Measure longer" advice derived from the hint; pure so it can be unit-tested. */
internal object HintAdvice {
    /** What the classifier needs for MEDIUM confidence (lead significance and share uncertainty). */
    private const val TARGET_SIGMA = 4.0
    private const val TARGET_SHARE_SIGMA = 0.2

    /**
     * Extra live time (s) until the leading (largest-share) component reaches [targetSigma] significance and
     * a share uncertainty ≤ [targetShareSigma], assuming significance grows as √t and σ shrinks as 1/√t;
     * null when nothing is significant enough to extrapolate from.
     */
    fun extraTimeS(hint: IsotopeHint, liveTimeS: Double, targetSigma: Double, targetShareSigma: Double = Double.MAX_VALUE): Double? {
        if (liveTimeS <= 0) return null
        val leadComp = hint.components.maxByOrNull { it.share }?.takeIf { it.share > 0 }
        val lead = leadComp?.significance ?: hint.components.maxOfOrNull { it.significance } ?: return null
        if (!(lead > 0.7)) return null
        val r1 = targetSigma / lead
        val r2 = if (leadComp != null && leadComp.shareSigma > targetShareSigma) leadComp.shareSigma / targetShareSigma else 0.0
        val ratio = max(r1, r2)
        return max(0.0, liveTimeS * (ratio * ratio - 1))
    }

    fun message(hint: IsotopeHint?, liveTimeS: Double, totalCounts: Double): String? {
        if (hint == null) return null
        if (hint.confidence != HintConfidence.INSUFFICIENT && hint.confidence != HintConfidence.LOW) return null
        if (totalCounts < 2_000) return "Measure longer for a reliable hint: hold the detector on the sample for a few minutes."
        val extra = extraTimeS(hint, liveTimeS, TARGET_SIGMA, TARGET_SHARE_SIGMA)
        val lead = hint.components.maxByOrNull { it.share }
        return when {
            extra == null -> "Measure longer for a reliable hint: no line stands out yet."
            // Statistics are already good enough: what's left is a genuine mix or model mismatch.
            extra < 60 && lead != null && lead.share < 0.5 -> "No single source dominates: probably a mix. Longer measuring won't change that much."
            extra < 60 -> "Measure a little longer for a reliable hint: about a minute more."
            extra > 2 * 3600 -> "Measure longer for a reliable hint, or move closer: this would take hours at the current rate."
            else -> "Measure longer for a reliable hint: about ${roundMinutes(extra)} more."
        }
    }

    private fun roundMinutes(s: Double): String {
        val m = ceil(s / 60).toInt()
        return if (m >= 90) "${(m + 30) / 60} h" else "$m min"
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ClassificationCard(
    hint: IsotopeHint?,
    analyzing: Boolean,
    backgroundSubtracted: Boolean,
    hasBackground: Boolean,
    liveTimeS: Double,
    totalCounts: Double,
    colors: SpectrumColors,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = scheme.surfaceContainer, border = cardBorder()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // ---- Header -----------------------------------------------------------------------
            val hintSeries = hint?.let { SpectrumColors.hintSeries(it.hint) }
            val accent = hintSeries?.let { colors.series(it) } ?: scheme.outline
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(
                    Modifier
                        .size(52.dp)
                        .background(accent.copy(alpha = if (colors.dark) 0.24f else 0.16f), MaterialShapes.Cookie9Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    if (analyzing && hint == null) {
                        LoadingIndicator(Modifier.size(36.dp), color = accent)
                    } else {
                        Text(
                            hint?.let { Fmt.hintShort(it.hint) } ?: "?",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                            maxLines = 1,
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text("Isotope hint", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                    Text(
                        hint?.let { if (it.confidence == HintConfidence.INSUFFICIENT) "Not enough data yet" else Fmt.hintTitle(it.hint) }
                            ?: if (analyzing) "Analysing…" else "No analysis yet",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                    )
                }
            }
            if (hint != null && hint.confidence != HintConfidence.INSUFFICIENT) {
                ConfidencePill(hint.confidence, backgroundSubtracted)

                // ---- Shares -----------------------------------------------------------------
                val showCs = hint.hint == SourceHint.CESIUM_137 || (hint.component(Series.CS137)?.share ?: 0.0) >= 0.02
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (s in listOf(Series.U238, Series.TH232, Series.K40, Series.CS137)) {
                        if (s == Series.CS137 && !showCs) continue
                        val comp = hint.component(s) ?: continue
                        ShareRow(s, comp.share, comp.shareSigma, colors, dimmed = hint.confidence == HintConfidence.LOW)
                    }
                }
                val details = buildList {
                    hint.windows.uraniumToThorium?.let { add("U/Th window ratio ${String.format(Locale.ROOT, "%.2f", it)}") }
                    add("χ²/dof ${String.format(Locale.ROOT, "%.1f", hint.reducedChiSquare)}")
                    add("${hint.windowsUsed} windows")
                }.joinToString("  ·  ")
                Text(details, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            }

            // ---- Advice ---------------------------------------------------------------------
            val advice = HintAdvice.message(hint, liveTimeS, totalCounts)
            if (advice != null) Advice(Icons.Outlined.HourglassTop, advice)
            if (!hasBackground && hint != null && hint.hint != SourceHint.CESIUM_137) {
                Advice(Icons.Outlined.Lightbulb, "Save a background spectrum away from the find (mark it as background): hints are then computed on the background-subtracted spectrum.")
            }

            // ---- Disclaimer (always) ----------------------------------------------------------
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Info, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp).padding(top = 1.dp))
                Text(IsotopeHint.DISCLAIMER, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ConfidencePill(c: HintConfidence, subtracted: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val (icon, container, content) = when (c) {
        HintConfidence.HIGH -> Triple(Icons.Outlined.CheckCircle, scheme.primaryContainer, scheme.onPrimaryContainer)
        HintConfidence.MEDIUM -> Triple(Icons.Outlined.TrendingUp, scheme.secondaryContainer, scheme.onSecondaryContainer)
        HintConfidence.LOW -> Triple(Icons.Outlined.HelpOutline, scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
        HintConfidence.INSUFFICIENT -> Triple(Icons.Outlined.HourglassTop, scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(shape = CircleShape, color = container, contentColor = content) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(Fmt.confidence(c), style = MaterialTheme.typography.labelLarge)
            }
        }
        Surface(shape = CircleShape, color = Color.Transparent, contentColor = scheme.onSurfaceVariant, border = androidx.compose.foundation.BorderStroke(1.dp, scheme.outlineVariant)) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Outlined.Science, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(if (subtracted) "Bkg subtracted" else "Gross spectrum", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** One component: label, share bar with ±1σ whisker, and "62 ± 8 %". */
@Composable
private fun ShareRow(series: Series, share: Double, sigma: Double, colors: SpectrumColors, dimmed: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val c = colors.series(series)
    val track = scheme.surfaceContainerHighest
    val whisker = scheme.onSurface
    val label = when (series) {
        Series.U238 -> "U-238"
        Series.TH232 -> "Th-232"
        Series.K40 -> "K-40"
        Series.CS137 -> "Cs-137"
        else -> series.label
    }
    val pct = "${Fmt.percent(share)} ± ${Fmt.percent(sigma)} %"
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = "$label share $pct" },
    ) {
        Box(Modifier.size(10.dp).background(c, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = scheme.onSurface, modifier = Modifier.widthIn(min = 52.dp))
        Spacer(Modifier.width(8.dp))
        Canvas(Modifier.weight(1f).height(14.dp)) {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(track, size = size, cornerRadius = r)
            val w = (share.coerceIn(0.0, 1.0) * size.width).toFloat()
            if (share >= 0.01) drawRoundRect(if (dimmed) c.copy(alpha = 0.45f) else c, size = Size(max(w, size.height), size.height), cornerRadius = r)
            if (sigma > 0 && share >= 0.01) {
                val lo = ((share - sigma).coerceIn(0.0, 1.0) * size.width).toFloat()
                val hi = ((share + sigma).coerceIn(0.0, 1.0) * size.width).toFloat()
                val y = size.height / 2
                val sw = 1.5.dp.toPx()
                drawLine(whisker, Offset(lo, y), Offset(hi, y), sw)
                drawLine(whisker, Offset(lo, y - size.height * 0.32f), Offset(lo, y + size.height * 0.32f), sw)
                drawLine(whisker, Offset(hi, y - size.height * 0.32f), Offset(hi, y + size.height * 0.32f), sw)
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            pct,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = scheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 72.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun Advice(icon: ImageVector, text: String) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = scheme.secondaryContainer, contentColor = scheme.onSecondaryContainer) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
