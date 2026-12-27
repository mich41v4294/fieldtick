package app.fieldtick.sessions.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Balance
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.ComparisonBasis
import app.fieldtick.sessions.model.FindComparison
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.photo.PhotoImage
import app.fieldtick.sessions.ui.common.LevelShape
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.levelContentColor
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.signal.RockComparison
import kotlin.math.abs
import kotlin.math.max

/**
 * Side-by-side comparison of two finds with an honest verdict: hotter only when the net µSv/h
 * difference exceeds the configured σ, otherwise "too close to call"; peak-only comparisons give
 * no verdict. Explains why µSv/h and × background make an RC-110 and an RC-103 comparable.
 */
@Composable
fun ComparisonContent(cmp: FindComparison, display: SessionsDisplay, modifier: Modifier = Modifier) {
    val locale = currentLocale()
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(stringResource(R.string.st_cmp_title), style = MaterialTheme.typography.headlineSmall)
        VerdictCard(cmp, display)
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CompareColumn(cmp.first, winner = cmp.verdict == RockComparison.FIRST_HOTTER || (cmp.verdict == null && cmp.higher == 1), cmp.basis, display, Modifier.weight(1f).fillMaxHeight())
            CompareColumn(cmp.second, winner = cmp.verdict == RockComparison.SECOND_HOTTER || (cmp.verdict == null && cmp.higher == 2), cmp.basis, display, Modifier.weight(1f).fillMaxHeight())
        }
        ErrorBarPlot(cmp)
        if (cmp.crossDevice) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Memory, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.tertiary)
                Spacer(Modifier.size(8.dp))
                Text(
                    stringResource(R.string.st_cmp_cross_device, cmp.first.deviceModel, cmp.second.deviceModel),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.large) {
            Row(Modifier.padding(14.dp)) {
                Icon(Icons.Rounded.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.size(12.dp))
                Column {
                    Text(stringResource(R.string.st_cmp_fair_title), style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(R.string.st_cmp_fair_body, SessionFormat.sigma(cmp.sigmas, locale), display.doseUnit.label),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun VerdictCard(cmp: FindComparison, display: SessionsDisplay) {
    val locale = currentLocale()
    val unit = display.doseUnit
    val firstName = findTitle(cmp.first)
    val secondName = findTitle(cmp.second)
    val (title, body) = when (cmp.basis) {
        ComparisonBasis.ROCK_NET -> {
            val sig = cmp.significance ?: 0.0
            val diff = SessionFormat.withSigma(abs(cmp.differenceMicroSvH), cmp.combinedSigma ?: 0.0, locale, unit) + SessionFormat.NBSP + unit.label
            when (cmp.verdict) {
                RockComparison.FIRST_HOTTER -> stringResource(R.string.st_cmp_first_hotter, firstName) to
                    stringResource(R.string.st_cmp_diff_sigma, diff, SessionFormat.sigma(sig, locale), SessionFormat.sigma(cmp.sigmas, locale))
                RockComparison.SECOND_HOTTER -> stringResource(R.string.st_cmp_first_hotter, secondName) to
                    stringResource(R.string.st_cmp_diff_sigma, diff, SessionFormat.sigma(sig, locale), SessionFormat.sigma(cmp.sigmas, locale))
                else -> stringResource(R.string.st_cmp_indistinguishable) to
                    stringResource(R.string.st_cmp_diff_within, SessionFormat.doseRateWithUnit(abs(cmp.differenceMicroSvH), locale, unit), SessionFormat.sigma(cmp.sigmas, locale))
            }
        }
        ComparisonBasis.PEAK -> when (cmp.higher) {
            1 -> stringResource(R.string.st_cmp_peak_higher, firstName)
            2 -> stringResource(R.string.st_cmp_peak_higher, secondName)
            else -> stringResource(R.string.st_cmp_equal)
        } to stringResource(R.string.st_cmp_peak_basis)
    }
    val decisive = cmp.verdict == RockComparison.FIRST_HOTTER || cmp.verdict == RockComparison.SECOND_HOTTER
    val container = if (decisive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer
    val onContainer = if (decisive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Surface(color = container, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            Icon(if (decisive) Icons.Rounded.WorkspacePremium else Icons.Rounded.Balance, null, Modifier.size(32.dp), tint = onContainer)
            Spacer(Modifier.size(14.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleLarge, color = onContainer, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = onContainer)
                cmp.factor?.takeIf { decisive && it.isFinite() }?.let { f ->
                    val k = if (f >= 1) f else 1 / f
                    Text(
                        stringResource(R.string.st_cmp_factor, SessionFormat.doseRate(k, locale)),
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        color = onContainer,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CompareColumn(f: FindItem, winner: Boolean, basis: ComparisonBasis, display: SessionsDisplay, modifier: Modifier) {
    val locale = currentLocale()
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
        modifier = modifier,
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Box {
                if (f.coverPhoto != null) {
                    PhotoImage(f.coverPhoto, null, Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(MaterialTheme.shapes.large), maxSidePx = 400)
                } else {
                    Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f), contentAlignment = Alignment.Center) { LevelShape(f.level, size = 56.dp) }
                }
                if (winner) {
                    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(6.dp)) {
                        Icon(Icons.Rounded.WorkspacePremium, null, Modifier.padding(4.dp).size(18.dp), tint = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(findTitle(f), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val who = whoLine(f)
                if (who.isNotBlank()) Text(who, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                f.rock?.takeIf { basis == ComparisonBasis.ROCK_NET }?.let { r ->
                    Metric(
                        stringResource(R.string.st_cmp_net),
                        SessionFormat.withSigma(r.netMicroSvH, r.netMicroSvHSigma, locale, display.doseUnit) + SessionFormat.NBSP + display.doseUnit.label,
                        emphasized = true,
                        info = true,
                    )
                    r.ratio?.let { ratio ->
                        val rs = r.ratioSigma
                        Metric(
                            stringResource(R.string.st_cmp_ratio),
                            "×" + if (rs != null) SessionFormat.withSigma(ratio, rs, locale) else SessionFormat.ratio(ratio, locale).removePrefix("×"),
                        )
                    }
                    Text(
                        stringResource(
                            R.string.st_cmp_sensitivity,
                            r.deviceModel.ifBlank { "?" },
                            SessionFormat.cps(r.cpsPerMicroSvH / display.doseUnit.fromMicroSvH(1.0), locale),
                            display.doseUnit.label,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Metric(
                    stringResource(R.string.st_cmp_peak),
                    SessionFormat.doseRateWithUnit(f.peakDoseRate, locale, display.doseUnit) + (f.ratio?.let { "  " + SessionFormat.ratio(it, locale) } ?: ""),
                    emphasized = basis == ComparisonBasis.PEAK,
                    color = levelContentColor(f.level),
                )
            }
        }
    }
}

@Composable
private fun Metric(label: String, value: String, emphasized: Boolean = false, color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface, info: Boolean = false) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (info) NetAtContactInfo()
        }
        Text(
            value,
            style = (if (emphasized) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium).tabular()
                .copy(fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Normal),
            color = color,
        )
    }
}

/** Two horizontal bars on one scale with ±σ·k whiskers: overlap means "too close to call". */
@Composable
private fun ErrorBarPlot(cmp: FindComparison) {
    val rows = listOf(cmp.first, cmp.second).map { f ->
        val r = f.rock
        if (cmp.basis == ComparisonBasis.ROCK_NET && r != null) Triple(r.netMicroSvH, r.netMicroSvHSigma * cmp.sigmas, f) else Triple(f.peakDoseRate, 0.0, f)
    }
    val maxV = rows.maxOf { max(it.first + it.second, 0.0) }.takeIf { it > 0 } ?: 1.0
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val whisker = MaterialTheme.colorScheme.onSurface
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { (v, err, f) ->
            val color = LevelColors.of(f.level)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(findTitle(f), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(0.38f))
                Spacer(Modifier.size(8.dp))
                Canvas(Modifier.weight(0.62f).height(18.dp)) {
                    val w = size.width
                    val h = size.height
                    fun x(value: Double) = (value / (maxV * 1.08) * w).toFloat().coerceIn(0f, w)
                    drawRoundRect(track, Offset.Zero, Size(w, h), CornerRadius(h / 2))
                    if (v > 0) drawRoundRect(color, Offset.Zero, Size(x(v).coerceAtLeast(h), h), CornerRadius(h / 2))
                    if (err > 0) {
                        val a = x(v - err)
                        val b = x(v + err)
                        val cy = h / 2
                        val sw = 2.dp.toPx()
                        drawLine(whisker, Offset(a, cy), Offset(b, cy), sw)
                        drawLine(whisker, Offset(a, cy - h * 0.35f), Offset(a, cy + h * 0.35f), sw)
                        drawLine(whisker, Offset(b, cy - h * 0.35f), Offset(b, cy + h * 0.35f), sw)
                    }
                }
            }
        }
    }
}
