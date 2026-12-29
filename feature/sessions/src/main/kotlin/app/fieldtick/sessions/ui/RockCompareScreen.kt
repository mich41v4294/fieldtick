package app.fieldtick.sessions.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Balance
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.Catalogue
import app.fieldtick.sessions.model.CatalogueItem
import app.fieldtick.sessions.model.ComparisonBasis
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.model.SpectrumCurve
import app.fieldtick.sessions.photo.PhotoImage
import app.fieldtick.sessions.sheet.MineralCards
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import app.fieldtick.signal.RockComparison
import kotlin.math.abs
import kotlin.math.max

/** Series styles of the compare plots: a colour AND a dash pattern, so no series depends on colour alone. */
private val DASHES: List<FloatArray?> = listOf(null, floatArrayOf(14f, 7f), floatArrayOf(3f, 6f), floatArrayOf(14f, 5f, 3f, 5f))

@Composable
private fun seriesColors(): List<Color> {
    val s = MaterialTheme.colorScheme
    return listOf(s.primary, s.tertiary, s.secondary, s.onSurface.copy(alpha = 0.75f))
}

/**
 * Side-by-side comparison of 2 to 4 rocks: photos, net at contact ± σ, × background, significance, chain hint with its
 * confidence, normalised spectra, date, place and notes. The verdict is statistical: a rock counts as lower than the
 * highest only when the difference exceeds [Catalogue.SIGNIFICANT_SIGMAS] combined uncertainties (a 15 % calibration
 * allowance is added across different detector models), otherwise it is "too close to call".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RockCompareScreen(
    items: List<CatalogueItem>,
    display: SessionsDisplay,
    actions: RockRankingActions,
    onClose: () -> Unit,
    onSheet: (List<CatalogueItem>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cmp = remember(items) { Catalogue.compare(items) }
    val locale = currentLocale()
    androidx.activity.compose.BackHandler(onBack = onClose)
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.st_cmpr_title), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.st_cmpr_close)) } },
                actions = {
                    // At the largest fonts the labelled pill would squeeze the title into one letter per line: icon-only then.
                    if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.5f) {
                        androidx.compose.material3.FilledTonalIconButton(onClick = { onSheet(items) }) {
                            Icon(Icons.Rounded.Description, stringResource(R.string.st_cat_sheet))
                        }
                    } else {
                        androidx.compose.material3.FilledTonalButton(onClick = { onSheet(items) }, modifier = Modifier.padding(end = 8.dp)) { Text(stringResource(R.string.st_cat_sheet), maxLines = 1) }
                    }
                },
            )
        },
    ) { padding ->
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize()) {
            val n = items.size
            val gap = 10.dp
            val edge = 16.dp
            val fit = (maxWidth - edge * 2 - gap * (n - 1)) / n
            // Two rocks (or any number that fits at 150 dp each) share the width; more scroll sideways.
            val colW: Dp = if (fit >= 150.dp) fit else 150.dp // below that, 3-4 rocks are stacked as cards instead (no sideways scrolling)
            val tableW = colW * n + gap * (n - 1)
            val stacked = n >= 3 && fit < 150.dp
            val scroll = rememberScrollState()
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                SummaryCard(cmp, Modifier.padding(horizontal = edge))
                if (stacked) {
                    RockStack(items, cmp, display, locale, actions, Modifier.padding(horizontal = edge))
                } else {
                Column(
                    Modifier.horizontalScroll(scroll).padding(horizontal = edge).width(tableW),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CompareRow(n, null, colW, gap) { i -> HeaderCell(items[i], i, locale, actions, colW) }
                    CompareRow(n, stringResource(R.string.st_cmpr_row_score), colW, gap, info = true) { i -> ValueCell(items[i], display, locale) }
                    CompareRow(n, null, colW, gap) { i -> StandingCell(cmp.entries[i], display, locale, cmp.sigmas) }
                    CompareRow(n, stringResource(R.string.st_cmpr_row_ratio), colW, gap) { i ->
                        Text(SessionFormat.ratio(items[i].rock.ratio, locale), style = MaterialTheme.typography.titleMedium.tabular())
                    }
                    CompareRow(n, stringResource(R.string.st_cmpr_row_signif), colW, gap) { i ->
                        val r = items[i].rock
                        Text(if (r.backgroundKnown) SessionFormat.sigma(r.significance, locale) else DASH, style = MaterialTheme.typography.titleMedium.tabular())
                    }
                    CompareRow(n, stringResource(R.string.st_cmpr_row_chain), colW, gap) { i -> ChainCell(items[i]) }
                    CompareRow(n, stringResource(R.string.st_cmpr_row_detector), colW, gap) { i ->
                        Text(items[i].rock.deviceModel.ifBlank { DASH }, style = MaterialTheme.typography.bodyLarge)
                    }
                    val res = androidx.compose.ui.platform.LocalContext.current.resources
                    CompareRow(n, stringResource(R.string.st_cmpr_row_measurement), colW, gap) { i ->
                        Text(MineralCards.measurementLine(res, items[i]), style = MaterialTheme.typography.bodyMedium)
                    }
                    val zone = LocalDisplayZone.current
                    CompareRow(n, stringResource(R.string.st_cmpr_row_date), colW, gap) { i ->
                        Text(SessionFormat.dateTime(items[i].wallMs, locale, zone), style = MaterialTheme.typography.bodyMedium)
                    }
                    CompareRow(n, stringResource(R.string.st_cmpr_row_place), colW, gap) { i ->
                        Text(items[i].site.ifBlank { DASH }, style = MaterialTheme.typography.bodyMedium)
                    }
                    CompareRow(n, stringResource(R.string.st_cmpr_row_notes), colW, gap) { i ->
                        Text(items[i].find.note.trim().ifBlank { DASH }, style = MaterialTheme.typography.bodyMedium, maxLines = 6, overflow = TextOverflow.Ellipsis)
                    }
                }
                }
                NetPlot(items, cmp, display, Modifier.padding(horizontal = edge))
                SpectrumOverlay(items, actions, Modifier.padding(horizontal = edge))
                if (cmp.pairs.isNotEmpty() && n > 2) PairList(items, cmp, display, locale, Modifier.padding(horizontal = edge))
                if (cmp.entries.any { it.crossDevice }) {
                    Row(Modifier.padding(horizontal = edge), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Memory, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.tertiary)
                        Spacer(Modifier.size(8.dp))
                        Text(
                            stringResource(R.string.st_cmpr_cross_device, items.map { it.rock.deviceModel }.filter { it.isNotBlank() }.distinct().joinToString(", ")),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
                Text(
                    stringResource(R.string.st_cmpr_indicative),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = edge),
                )
            }
        }
    }
}

private const val DASH = "–"

/** "Rock score · net at contact" is jargon: the info icon explains it in a sentence or two. */
@Composable
internal fun NetAtContactInfo() {
    app.fieldtick.designsystem.FtInfoButton(stringResource(R.string.st_info_contact_title), stringResource(R.string.st_info_contact_body))
}

/** One row of the table: an optional caption over the cells of every rock. */
@Composable
private fun CompareRow(n: Int, caption: String?, colW: Dp, gap: Dp, info: Boolean = false, cell: @Composable (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (caption != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(caption, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.semantics { heading() })
                if (info) NetAtContactInfo()
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            for (i in 0 until n) Box(Modifier.width(colW)) { cell(i) }
        }
    }
}

@Composable
private fun HeaderCell(
    item: CatalogueItem,
    index: Int,
    locale: java.util.Locale,
    actions: RockRankingActions,
    colW: Dp,
) {
    val colors = seriesColors()
    val zone = LocalDisplayZone.current
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    val name = MineralCards.title(res, item, locale, zone)
    Column(
        Modifier.then(if (item.linked) Modifier.clip(MaterialTheme.shapes.large).clickable { actions.onOpenFind(item.find.id) } else Modifier),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.width(colW).aspectRatio(1f).clip(MaterialTheme.shapes.large)) {
            if (item.photo != null) {
                PhotoImage(item.photo, null, Modifier.fillMaxSize(), maxSidePx = 512)
            } else {
                val (bg, fg) = chainColors(item.chain)
                Box(Modifier.fillMaxSize().background(bg), contentAlignment = Alignment.Center) {
                    Text(Catalogue.glyph(item.mainChain), style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold), color = fg)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            SeriesKey(colors[index], index, Modifier.size(width = 28.dp, height = 12.dp))
            Spacer(Modifier.size(8.dp))
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A short sample of the series' line style (colour and dash), the key to the plots below. */
@Composable
private fun SeriesKey(color: Color, index: Int, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        drawLine(color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 3.dp.toPx(), cap = StrokeCap.Round, pathEffect = DASHES[index]?.let { PathEffect.dashPathEffect(it, 0f) })
    }
}

@Composable
private fun ValueCell(item: CatalogueItem, display: SessionsDisplay, locale: java.util.Locale) {
    val r = item.rock
    val text = if (r.backgroundKnown) MineralCards.netText(r.netMicroSvH, r.netMicroSvHSigma, locale, display.doseUnit)
    else SessionFormat.doseRateWithUnit(r.contactMicroSvH, locale, display.doseUnit)
    // The number and its unit never share a line break: the unit sits on its own smaller line.
    val number = text.substringBeforeLast(SessionFormat.NBSP)
    val unit = text.substringAfterLast(SessionFormat.NBSP)
    Column {
        if (!r.backgroundKnown) Text(stringResource(R.string.st_cmpr_row_contact), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(number, style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold), color = MaterialTheme.colorScheme.tertiary, softWrap = false)
        Text(unit, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, softWrap = false)
    }
}

/** 3-4 rocks on a narrow screen: one card per rock with the same rows in the same order, no sideways scrolling. */
@Composable
private fun RockStack(items: List<CatalogueItem>, cmp: Catalogue.Comparison, display: SessionsDisplay, locale: java.util.Locale, actions: RockRankingActions, modifier: Modifier = Modifier) {
    val colors = seriesColors()
    val zone = LocalDisplayZone.current
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.forEachIndexed { i, item ->
            val name = MineralCards.title(res, item, locale, zone)
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier.then(if (item.linked) Modifier.clip(MaterialTheme.shapes.large).clickable { actions.onOpenFind(item.find.id) } else Modifier),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(72.dp).clip(MaterialTheme.shapes.medium)) {
                            if (item.photo != null) PhotoImage(item.photo, null, Modifier.fillMaxSize(), maxSidePx = 256)
                            else {
                                val (bg, fg) = chainColors(item.chain)
                                Box(Modifier.fillMaxSize().background(bg), contentAlignment = Alignment.Center) {
                                    Text(Catalogue.glyph(item.mainChain), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = fg)
                                }
                            }
                        }
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SeriesKey(colors[i], i, Modifier.size(width = 28.dp, height = 12.dp))
                                Spacer(Modifier.size(8.dp))
                                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            ValueCell(item, display, locale)
                        }
                    }
                    StandingCell(cmp.entries[i], display, locale, cmp.sigmas)
                    StackFact(stringResource(R.string.st_cmpr_row_ratio)) { Text(SessionFormat.ratio(item.rock.ratio, locale), style = MaterialTheme.typography.bodyLarge.tabular()) }
                    StackFact(stringResource(R.string.st_cmpr_row_signif)) {
                        Text(if (item.rock.backgroundKnown) SessionFormat.sigma(item.rock.significance, locale) else DASH, style = MaterialTheme.typography.bodyLarge.tabular())
                    }
                    StackFact(stringResource(R.string.st_cmpr_row_chain)) { ChainCell(item) }
                    StackFact(stringResource(R.string.st_cmpr_row_detector)) { Text(item.rock.deviceModel.ifBlank { DASH }, style = MaterialTheme.typography.bodyLarge) }
                    StackFact(stringResource(R.string.st_cmpr_row_measurement)) { Text(MineralCards.measurementLine(res, item), style = MaterialTheme.typography.bodyMedium) }
                    StackFact(stringResource(R.string.st_cmpr_row_date)) { Text(SessionFormat.dateTime(item.wallMs, locale, zone), style = MaterialTheme.typography.bodyMedium) }
                    StackFact(stringResource(R.string.st_cmpr_row_place)) { Text(item.site.ifBlank { DASH }, style = MaterialTheme.typography.bodyMedium) }
                    StackFact(stringResource(R.string.st_cmpr_row_notes)) {
                        Text(item.find.note.trim().ifBlank { DASH }, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** A caption with its value beneath, one fact of a stacked rock card. */
@Composable
private fun StackFact(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
private fun ChainCell(item: CatalogueItem) {
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    val line = MineralCards.chainLine(res, item)
    Row(verticalAlignment = Alignment.Top) {
        ChainBadge(item.chain, Catalogue.glyph(item.mainChain))
        Spacer(Modifier.size(8.dp))
        Text(line ?: stringResource(R.string.st_cat_chain_unknown), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

/** The statistical standing of one rock against the highest: a labelled badge (icon + words) and one line of numbers. */
@Composable
private fun StandingCell(e: Catalogue.Entry, display: SessionsDisplay, locale: java.util.Locale, sigmas: Double) {
    val (label, icon) = when (e.standing) {
        Catalogue.Standing.HIGHEST -> stringResource(R.string.st_cmpr_highest) to Icons.Rounded.WorkspacePremium
        Catalogue.Standing.TIED_WITH_HIGHEST -> stringResource(R.string.st_cmpr_tied) to Icons.Rounded.Balance
        Catalogue.Standing.LOWER -> stringResource(R.string.st_cmpr_lower) to Icons.Rounded.ArrowDownward
        Catalogue.Standing.NOT_COMPARABLE -> stringResource(R.string.st_cmpr_no_background) to Icons.Rounded.Info
    }
    val container = when (e.standing) {
        Catalogue.Standing.HIGHEST -> MaterialTheme.colorScheme.tertiaryContainer
        Catalogue.Standing.LOWER -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val onContainer = when (e.standing) {
        Catalogue.Standing.HIGHEST -> MaterialTheme.colorScheme.onTertiaryContainer
        Catalogue.Standing.LOWER -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val body = when (e.standing) {
        Catalogue.Standing.HIGHEST -> null
        Catalogue.Standing.TIED_WITH_HIGHEST -> stringResource(
            R.string.st_cmpr_tied_body,
            SessionFormat.sigma(sigmas, locale),
            MineralCards.netText(abs(e.differenceMicroSvH ?: 0.0), e.differenceSigma ?: 0.0, locale, display.doseUnit),
        )
        Catalogue.Standing.LOWER -> stringResource(
            R.string.st_cmpr_lower_body,
            SessionFormat.sigma(e.sigmasFromHighest ?: 0.0, locale),
            MineralCards.netText(abs(e.differenceMicroSvH ?: 0.0), e.differenceSigma ?: 0.0, locale, display.doseUnit),
        )
        Catalogue.Standing.NOT_COMPARABLE -> stringResource(R.string.st_cmpr_no_background_body)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Surface(shape = CircleShape, color = container, contentColor = onContainer) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 2)
            }
        }
        if (body != null) Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** What the comparison says overall, in one sentence, before any numbers. */
@Composable
private fun SummaryCard(cmp: Catalogue.Comparison, modifier: Modifier = Modifier) {
    val locale = currentLocale()
    val sig = SessionFormat.sigma(cmp.sigmas, locale)
    val (title, body, icon) = when {
        !cmp.anyComparable -> Triple(stringResource(R.string.st_cmpr_sum_none), stringResource(R.string.st_cmpr_sum_few), Icons.Rounded.Info)
        cmp.allTied -> Triple(stringResource(R.string.st_cmpr_sum_none), stringResource(R.string.st_cmpr_sum_none_body, sig), Icons.Rounded.Balance)
        else -> Triple(stringResource(R.string.st_cmpr_sum_significant), stringResource(R.string.st_cmpr_sum_significant_body, sig), Icons.Rounded.WorkspacePremium)
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.size(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Net at contact of every rock on one axis: a dot, a thick ±1σ bar and a thin ±2σ whisker. The highest rock's ±2σ band is
 * shaded behind all rows, so overlap with it (too close to call) is visible, not only stated.
 */
@Composable
private fun NetPlot(items: List<CatalogueItem>, cmp: Catalogue.Comparison, display: SessionsDisplay, modifier: Modifier = Modifier) {
    val known = items.indices.filter { items[it].rock.backgroundKnown }
    if (known.size < 2) return
    val colors = seriesColors()
    val band = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val top = cmp.entries.indexOfFirst { it.standing == Catalogue.Standing.HIGHEST }
    val locale = currentLocale()
    val unit = display.doseUnit
    val max = known.maxOf { items[it].rock.netMicroSvH + 2 * items[it].rock.netMicroSvHSigma }.coerceAtLeast(1e-6) * 1.08
    val low = known.minOf { items[it].rock.netMicroSvH - 2 * items[it].rock.netMicroSvHSigma }
    // The axis spans the data (with a margin), not zero: the rocks being compared are what should fill the plot.
    val min = low - (max - low) * 0.08
    val summary = known.joinToString("; ") { MineralCards.netText(items[it].rock.netMicroSvH, items[it].rock.netMicroSvHSigma, locale, unit) }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.st_cmpr_row_score), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
                NetAtContactInfo()
            }
            val res = androidx.compose.ui.platform.LocalContext.current.resources
            val zone = LocalDisplayZone.current
            Column(Modifier.semantics { contentDescription = summary }) {
                known.forEach { i ->
                    val r = items[i].rock
                    Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
                        // The row's key: the same colour and dash as the rock's line in the spectrum plot, and its name.
                        SeriesKey(colors[i], i, Modifier.size(width = 24.dp, height = 12.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(MineralCards.title(res, items[i], locale, zone), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(96.dp))
                        Canvas(Modifier.weight(1f).fillMaxSize()) {
                            fun x(v: Double): Float = (((v - min) / (max - min)) * size.width).toFloat()
                            if (top >= 0) {
                                val t = items[top].rock
                                val l = x(t.netMicroSvH - 2 * t.netMicroSvHSigma)
                                val rr = x(t.netMicroSvH + 2 * t.netMicroSvHSigma)
                                drawRect(band, Offset(l, 0f), Size(max(rr - l, 2f), size.height))
                            }
                            val y = size.height / 2
                            val c = colors[i]
                            drawLine(c, Offset(x(r.netMicroSvH - 2 * r.netMicroSvHSigma), y), Offset(x(r.netMicroSvH + 2 * r.netMicroSvHSigma), y), 1.5.dp.toPx(), cap = StrokeCap.Round)
                            drawLine(c, Offset(x(r.netMicroSvH - r.netMicroSvHSigma), y), Offset(x(r.netMicroSvH + r.netMicroSvHSigma), y), 6.dp.toPx(), cap = StrokeCap.Round)
                            drawCircle(surface, 5.dp.toPx(), Offset(x(r.netMicroSvH), y))
                            drawCircle(c, 3.5.dp.toPx(), Offset(x(r.netMicroSvH), y))
                        }
                    }
                }
            }
            Text(
                "±1σ  ▬   ±2σ  ─   ${unit.label}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Pairwise verdicts for three or four rocks. */
@Composable
private fun PairList(items: List<CatalogueItem>, cmp: Catalogue.Comparison, display: SessionsDisplay, locale: java.util.Locale, modifier: Modifier = Modifier) {
    val zone = LocalDisplayZone.current
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    val names = items.map { MineralCards.title(res, it, locale, zone) }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.st_cmpr_pairs_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            for (p in cmp.pairs) {
                val c = p.comparison
                val verdict = when {
                    c.basis == ComparisonBasis.PEAK -> stringResource(R.string.st_cmpr_pair_peak)
                    c.verdict == RockComparison.INDISTINGUISHABLE -> stringResource(R.string.st_cmpr_pair_tied, SessionFormat.sigma(c.significance ?: 0.0, locale))
                    else -> stringResource(
                        R.string.st_cmpr_pair_higher,
                        if (c.verdict == RockComparison.FIRST_HOTTER) names[p.a] else names[p.b],
                        SessionFormat.sigma(c.significance ?: 0.0, locale),
                    )
                }
                Column {
                    Text(stringResource(R.string.st_cmpr_pair_line, names[p.a], names[p.b]), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(verdict, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** The spectra of the compared rocks, area-normalised and drawn over each other with the three natural-chain marker energies. */
@Composable
private fun SpectrumOverlay(items: List<CatalogueItem>, actions: RockRankingActions, modifier: Modifier = Modifier) {
    val curves by produceState<List<SpectrumCurve?>?>(null, items, actions) {
        value = items.map { runCatchingCancellable { actions.spectrumCurve(it) }.getOrNull() }
    }
    val colors = seriesColors()
    val grid = MaterialTheme.colorScheme.outlineVariant
    val marker = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.st_cmpr_spectrum_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            val c = curves
            when {
                c == null -> Text(stringResource(R.string.st_cmpr_spectrum_loading), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                c.all { it == null } -> Text(stringResource(R.string.st_cmpr_spectrum_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> {
                    val peak = Catalogue.overlayPeak(c.filterNotNull())
                    val cd = stringResource(R.string.st_cmpr_spectrum_cd)
                    Canvas(Modifier.fillMaxWidth().height(160.dp).semantics { contentDescription = cd }) {
                        val w = size.width
                        val h = size.height
                        drawLine(grid, Offset(0f, h), Offset(w, h), 1.dp.toPx())
                        for (e in listOf(1000.0, 2000.0, 3000.0)) {
                            val x = (e / Catalogue.OVERLAY_MAX_KEV * w).toFloat()
                            drawLine(grid, Offset(x, 0f), Offset(x, h), 0.5.dp.toPx())
                        }
                        for (e in listOf(609.0, 1461.0, 2614.0)) {
                            val x = (e / Catalogue.OVERLAY_MAX_KEV * w).toFloat()
                            drawLine(marker, Offset(x, 0f), Offset(x, h), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f), 0f))
                        }
                        c.forEachIndexed { i, curve ->
                            curve ?: return@forEachIndexed
                            val n = curve.values.size
                            val path = androidx.compose.ui.graphics.Path()
                            for (k in 0 until n) {
                                val x = ((k + 0.5f) / n) * w
                                val y = h - (curve.values[k] / peak) * (h - 4.dp.toPx())
                                if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            }
                            drawPath(path, colors[i], style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, pathEffect = DASHES[i]?.let { PathEffect.dashPathEffect(it, 0f) }))
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        for (e in listOf("0", "1000", "2000", "3000 keV")) Text(e, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(stringResource(R.string.st_cmpr_spectrum_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.st_cmpr_spectrum_marks), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
