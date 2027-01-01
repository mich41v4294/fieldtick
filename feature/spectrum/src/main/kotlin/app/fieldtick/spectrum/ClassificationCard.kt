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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import app.fieldtick.designsystem.FtCard
import app.fieldtick.designsystem.FtLoadingIndicator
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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

    /** Which advice to show; the UI renders it from string resources, [message] in English. */
    sealed interface Kind {
        data object FewCounts : Kind
        data object NoLine : Kind
        data object Mix : Kind
        data object AboutAMinute : Kind
        data object TakesHours : Kind
        data class MoreMinutes(val minutes: Int) : Kind
        data class MoreHours(val hours: Int) : Kind
    }

    fun advice(hint: IsotopeHint?, liveTimeS: Double, totalCounts: Double): Kind? {
        if (hint == null) return null
        if (hint.confidence != HintConfidence.INSUFFICIENT && hint.confidence != HintConfidence.LOW) return null
        if (totalCounts < 2_000) return Kind.FewCounts
        val extra = extraTimeS(hint, liveTimeS, TARGET_SIGMA, TARGET_SHARE_SIGMA)
        val lead = hint.components.maxByOrNull { it.share }
        return when {
            extra == null -> Kind.NoLine
            // Statistics are already good enough: what's left is a genuine mix or model mismatch.
            extra < 60 && lead != null && lead.share < 0.5 -> Kind.Mix
            extra < 60 -> Kind.AboutAMinute
            extra > 2 * 3600 -> Kind.TakesHours
            else -> {
                val m = ceil(extra / 60).toInt()
                if (m >= 90) Kind.MoreHours((m + 30) / 60) else Kind.MoreMinutes(m)
            }
        }
    }

    fun message(hint: IsotopeHint?, liveTimeS: Double, totalCounts: Double): String? =
        when (val k = advice(hint, liveTimeS, totalCounts)) {
            null -> null
            Kind.FewCounts -> "Measure longer for a reliable hint: hold the detector on the sample for a few minutes."
            Kind.NoLine -> "Measure longer for a reliable hint: no line stands out yet."
            Kind.Mix -> "No single source dominates: probably a mix. Longer measuring won't change that much."
            Kind.AboutAMinute -> "Measure a little longer for a reliable hint: about a minute more."
            Kind.TakesHours -> "Measure longer for a reliable hint, or move closer: this would take hours at the current rate."
            is Kind.MoreMinutes -> "Measure longer for a reliable hint: about ${k.minutes} min more."
            is Kind.MoreHours -> "Measure longer for a reliable hint: about ${k.hours} h more."
        }
}

@Composable
private fun adviceText(k: HintAdvice.Kind): String = when (k) {
    HintAdvice.Kind.FewCounts -> stringResource(R.string.sp_advice_few_counts)
    HintAdvice.Kind.NoLine -> stringResource(R.string.sp_advice_no_line)
    HintAdvice.Kind.Mix -> stringResource(R.string.sp_advice_mix)
    HintAdvice.Kind.AboutAMinute -> stringResource(R.string.sp_advice_minute)
    HintAdvice.Kind.TakesHours -> stringResource(R.string.sp_advice_hours_away)
    is HintAdvice.Kind.MoreMinutes -> pluralStringResource(R.plurals.sp_advice_more_minutes, k.minutes, k.minutes)
    is HintAdvice.Kind.MoreHours -> pluralStringResource(R.plurals.sp_advice_more_hours, k.hours, k.hours)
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
    FtCard(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = scheme.surfaceContainer, border = cardBorder()) {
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
                        FtLoadingIndicator(size = 36.dp, color = accent)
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
                    Text(stringResource(R.string.sp_hint_label), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                    Text(
                        hint?.let { if (it.confidence == HintConfidence.INSUFFICIENT) stringResource(R.string.sp_hint_not_enough) else stringResource(hintTitleRes(it.hint)) }
                            ?: stringResource(if (analyzing) R.string.sp_hint_analysing else R.string.sp_hint_none_yet),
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
                val ratioText = hint.windows.uraniumToThorium?.let { stringResource(R.string.sp_window_ratio, Fmt.decimal(String.format(Locale.ROOT, "%.2f", it), uiLocale())) }
                val windowsText = pluralStringResource(R.plurals.sp_windows, hint.windowsUsed, hint.windowsUsed)
                val details = buildList {
                    ratioText?.let { add(it) }
                    add("χ²/dof ${Fmt.decimal(String.format(Locale.ROOT, "%.1f", hint.reducedChiSquare), uiLocale())}")
                    add(windowsText)
                }.joinToString("  ·  ")
                Text(details, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            }

            // ---- Advice ---------------------------------------------------------------------
            val advice = HintAdvice.advice(hint, liveTimeS, totalCounts)
            if (advice != null) Advice(Icons.Rounded.HourglassTop, adviceText(advice))
            if (!hasBackground && hint != null && hint.hint != SourceHint.CESIUM_137) {
                Advice(Icons.Rounded.Lightbulb, stringResource(R.string.sp_advice_background))
            }

            // ---- Disclaimer (always) ----------------------------------------------------------
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Info, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp).padding(top = 1.dp))
                Text(stringResource(R.string.sp_disclaimer), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ConfidencePill(c: HintConfidence, subtracted: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val (icon, container, content) = when (c) {
        HintConfidence.HIGH -> Triple(Icons.Rounded.CheckCircle, scheme.primaryContainer, scheme.onPrimaryContainer)
        HintConfidence.MEDIUM -> Triple(Icons.Rounded.TrendingUp, scheme.secondaryContainer, scheme.onSecondaryContainer)
        HintConfidence.LOW -> Triple(Icons.Rounded.HelpOutline, scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
        HintConfidence.INSUFFICIENT -> Triple(Icons.Rounded.HourglassTop, scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(shape = CircleShape, color = container, contentColor = content) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(confidenceRes(c)), style = MaterialTheme.typography.labelLarge)
            }
        }
        Surface(shape = CircleShape, color = Color.Transparent, contentColor = scheme.onSurfaceVariant, border = androidx.compose.foundation.BorderStroke(1.dp, scheme.outlineVariant)) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.Science, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(if (subtracted) R.string.sp_bkg_subtracted else R.string.sp_gross_spectrum), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    val pct = "${Fmt.percent(share)}\u00A0± ${Fmt.percent(sigma)}\u00A0%"
    val cd = stringResource(R.string.sp_share_cd, label, pct)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = cd },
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
            val lo = ((share - sigma).coerceIn(0.0, 1.0) * size.width).toFloat()
            val hi = ((share + sigma).coerceIn(0.0, 1.0) * size.width).toFloat()
            // A whisker narrower than ~10 dp only reads as a stray "H" on the bar: the "± x %" text carries it then.
            if (sigma > 0 && share >= 0.01 && hi - lo >= 10.dp.toPx()) {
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
    FtCard(shape = RoundedCornerShape(16.dp), color = scheme.secondaryContainer, contentColor = scheme.onSecondaryContainer) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
