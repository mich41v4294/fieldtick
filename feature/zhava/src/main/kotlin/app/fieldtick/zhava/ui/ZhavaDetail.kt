package app.fieldtick.zhava.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Directions
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fieldtick.zhava.R
import app.fieldtick.map.MapBand
import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.ui.common.LevelBadge
import app.fieldtick.sessions.ui.common.LevelShape
import app.fieldtick.sessions.ui.common.Stat
import app.fieldtick.sessions.ui.common.SectionTitle
import app.fieldtick.sessions.ui.common.levelContentColor
import app.fieldtick.zhava.data.CompareFinds
import app.fieldtick.zhava.data.Reading
import app.fieldtick.zhava.data.ZhavaColors
import app.fieldtick.zhava.data.ZhavaKind
import app.fieldtick.zhava.data.ZhavaPhoto
import app.fieldtick.zhava.data.ZhavaUrls

/** Content of the detail sheet for any [Selection]. */
@Composable
internal fun DetailContent(sel: Selection, state: ZhavaUiState, colors: ZhavaColors, nowMs: Long, actions: ZhavaActions) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (sel) {
            is Selection.Point -> PointDetail(sel, state, colors, actions)
            is Selection.Station -> StationDetail(sel, colors, nowMs, actions)
            is Selection.Route -> RouteDetail(sel, colors, actions)
            is Selection.Spectrum -> SpectrumDetail(sel, actions)
            is Selection.Other -> {
                KindHeader(sel.kind)
                Text(sel.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Hint(stringResource(R.string.zm_other_not_shown), inset = false)
                OutlinedButton(onClick = { actions.onOpenUrl(ZhavaUrls.pageFor(sel.kind, sel.id)) }) { OpenOriginalLabel() }
            }
        }
        HorizontalDivider()
        Text(stringResource(R.string.zm_credit_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun KindHeader(kind: ZhavaKind, extra: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 40.dp)) {
        Text(
            kindLabel(kind).uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
        )
        if (extra != null) {
            Text(" · $extra", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Alarm level of a community reading on the app's own scale (absolute ladder + × background). */
internal fun levelOf(microSvH: Double?, colors: ZhavaColors): AlarmLevel = when (microSvH?.let { colors.scale.band(it) }) {
    MapBand.NOTICE -> AlarmLevel.NOTICE
    MapBand.WARNING -> AlarmLevel.WARNING
    MapBand.DANGER -> AlarmLevel.DANGER
    else -> AlarmLevel.NONE
}

/**
 * Value hero, built from the same components as the app's own find detail (level glyph, value in
 * the level colour, level badge, stats) so a community place reads exactly like an own find.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BigValue(reading: Reading, colors: ZhavaColors, extraStats: List<Pair<String, String>> = emptyList()) {
    val (num, unit) = ZhavaFormat.reading(reading)
    val level = levelOf(reading.microSvH, colors)
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LevelShape(level, size = 60.dp)
                Spacer(Modifier.size(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.zm_stat_dose_rate), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            num,
                            style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
                            color = if (reading.microSvH != null) levelContentColor(level) else MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(unit, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
                    }
                    if (reading.microSvH != null) LevelBadge(level)
                }
            }
            val v = reading.microSvH
            Spacer(Modifier.size(14.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (v != null) {
                    val own = colors.scale.backgroundMicroSvH?.takeIf { it > 0 }
                    val bg = own ?: ZhavaColors.TYPICAL_BACKGROUND_MICRO_SV_H
                    Stat(
                        if (own != null) stringResource(R.string.zm_stat_ratio_own) else stringResource(R.string.zm_stat_ratio_typical, ZhavaFormat.dose(bg)),
                        "×" + ZhavaFormat.ratio(v / bg),
                    )
                }
                for ((label, value) in extraStats) Stat(label, value)
            }
            if (v == null) {
                Text(stringResource(R.string.zm_unit_not_convertible), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(120.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Loading() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (LocalInspectionMode.current) Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp)) {}
        else LoadingIndicator(Modifier.size(28.dp))
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.zm_loading_detail), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Failed(error: app.fieldtick.zhava.data.LoadError, onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(errorText(error), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        TextButton(onClick = onRetry) { Text(stringResource(R.string.zm_retry)) }
    }
}

@Composable
private fun OpenOriginalLabel() {
    Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
    Text(stringResource(R.string.zm_open_original))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(
    lat: Double?,
    lon: Double?,
    name: String,
    url: String,
    actions: ZhavaActions,
    navigateLabel: Int = R.string.zm_navigate,
    extra: (@Composable () -> Unit)? = null,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (lat != null && lon != null) {
            Button(onClick = { actions.onNavigate(lat, lon, name) }) {
                Icon(Icons.Rounded.Directions, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(navigateLabel))
            }
        }
        extra?.invoke()
        OutlinedButton(onClick = { actions.onOpenUrl(url) }) { OpenOriginalLabel() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PointDetail(sel: Selection.Point, state: ZhavaUiState, colors: ZhavaColors, actions: ZhavaActions) {
    val d = (sel.detail as? Remote.Ready)?.value?.data
    val p = sel.point
    KindHeader(ZhavaKind.POINT, "#${sel.id}")
    val title = d?.title ?: p?.title ?: stringResource(R.string.zm_untitled_point)
    Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
    val meta = listOfNotNull(
        (d?.createdMs ?: p?.createdMs)?.let { ZhavaFormat.date(it) },
        d?.authorNick?.let { stringResource(R.string.zm_by, it) },
    ).joinToString(" · ")
    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    // Same order as an own find: photos, then the value block.
    val photos = d?.photos ?: p?.thumbUrl?.let { t -> listOf(ZhavaPhoto(t, p.imageUrl?.let { ZhavaUrls.resized(it, 600, 400) } ?: t)) }.orEmpty()
    if (photos.isNotEmpty()) PhotoStrip(photos, title)
    (d?.reading ?: p?.reading)?.let { r ->
        BigValue(
            r, colors,
            extraStats = listOfNotNull(
                (d?.device ?: p?.device)?.let { stringResource(R.string.zm_info_device) to it },
                d?.measureLength?.let { stringResource(R.string.zm_info_length) to it },
            ),
        )
    }
    when (val det = sel.detail) {
        Remote.Loading -> Loading()
        is Remote.Failed -> Failed(det.error, actions.onRetryDetail)
        is Remote.Ready -> Unit
    }
    if (d != null) {
        if (d.temporary || d.obsolete || d.labels.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (d.temporary) LabelChip(stringResource(R.string.zm_flag_temporary), null)
                if (d.obsolete) LabelChip(stringResource(R.string.zm_flag_obsolete), null)
                d.labels.forEach { LabelChip(it.name, it.colorArgb) }
            }
        }
        d.comment?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            InfoRow(stringResource(R.string.zm_info_radiation), d.radiation)
            InfoRow(stringResource(R.string.zm_info_elevation), d.elevationM?.let { "${it.toInt()} m" })
            InfoRow(stringResource(R.string.zm_info_location), d.locationName)
        }
    }
    val lat = p?.lat ?: d?.lat
    val lon = p?.lon ?: d?.lon
    Actions(lat, lon, title, ZhavaUrls.pointPage(sel.id), actions)
    if (lat != null && lon != null) CompareWithMine(lat, lon, (d?.reading ?: p?.reading)?.microSvH, state, colors, actions)
}

@Composable
private fun LabelChip(text: String, colorArgb: Int?) {
    AssistChip(
        onClick = {},
        label = { Text(text) },
        colors = if (colorArgb != null) AssistChipDefaults.assistChipColors(containerColor = Color(colorArgb).copy(alpha = 0.18f)) else AssistChipDefaults.assistChipColors(),
    )
}

/** Horizontally scrolling photo thumbnails; tap opens a full-screen pager. */
@Composable
private fun PhotoStrip(photos: List<ZhavaPhoto>, title: String) {
    var open by rememberSaveable { mutableStateOf<Int?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        photos.forEachIndexed { i, ph ->
            ZhavaImage(
                url = ph.thumbUrl,
                maxPx = 480,
                contentDescription = stringResource(R.string.zm_photo_n, i + 1, title),
                modifier = Modifier
                    .height(140.dp)
                    .aspectRatio(if (photos.size == 1) 16f / 9f else 1.2f)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .clickable { open = i },
            )
        }
    }
    open?.let { start -> PhotoViewer(photos, start, title) { open = null } }
}

@Composable
private fun PhotoViewer(photos: List<ZhavaPhoto>, start: Int, title: String, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(color = MaterialTheme.colorScheme.scrim, contentColor = Color.White, modifier = Modifier.fillMaxSize()) {
            Box {
                val pager = rememberPagerState(initialPage = start) { photos.size }
                HorizontalPager(pager, Modifier.fillMaxSize()) { i ->
                    ZhavaImage(photos[i].largeUrl, 1600, stringResource(R.string.zm_photo_n, i + 1, title), Modifier.fillMaxSize(), ContentScale.Fit)
                }
                IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.zm_close), tint = Color.White)
                }
                Text(
                    stringResource(R.string.zm_photo_credit),
                    color = Color.White.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
                )
            }
        }
    }
}

/** The user's own finds near this place (provided by the host), with a value comparison. */
@Composable
private fun CompareWithMine(lat: Double, lon: Double, theirs: Double?, state: ZhavaUiState, colors: ZhavaColors, actions: ZhavaActions) {
    if (state.ownFinds.isEmpty()) return
    val near = CompareFinds.near(lat, lon, state.ownFinds)
    SectionTitle(stringResource(R.string.zm_compare_title))
    if (near.isEmpty()) {
        Text(stringResource(R.string.zm_compare_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (n in near) {
            val mine = n.find.microSvH
            val level = levelOf(mine, colors)
            // Same row language as the Finds leaderboard: level glyph, name, value in level colour, ratio.
            Surface(
                onClick = { actions.onOpenOwnFind?.invoke(n.find.id) },
                enabled = actions.onOpenOwnFind != null,
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    LevelShape(level, size = 44.dp)
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(n.find.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                mine?.let { ZhavaFormat.dose(it) } ?: "–",
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                color = levelContentColor(level),
                            )
                            Spacer(Modifier.size(4.dp))
                            Text("µSv/h", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 3.dp))
                            if (mine != null && theirs != null && theirs > 0) {
                                Spacer(Modifier.size(10.dp))
                                Text(
                                    stringResource(R.string.zm_compare_ratio, ZhavaFormat.ratio(mine / theirs)),
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.padding(bottom = 3.dp),
                                )
                            }
                        }
                        Text(ZhavaFormat.distance(n.distanceM), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun StationDetail(sel: Selection.Station, colors: ZhavaColors, nowMs: Long, actions: ZhavaActions) {
    val st = sel.station
    KindHeader(ZhavaKind.STATION, st?.code)
    val hist = (sel.history as? Remote.Ready)?.value?.data
    val latest = hist?.samples?.lastOrNull()
    val reading = latest?.let { Reading(it.microSvH, "µSv/h", it.microSvH) } ?: st?.latest
    reading?.let { BigValue(it, colors) }
    Text(st?.name ?: "#${sel.id}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    (latest?.timeMs ?: st?.latestMs)?.let {
        Text(stringResource(R.string.zm_station_updated, ago(it, nowMs)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    when (val h = sel.history) {
        Remote.Loading -> Loading()
        is Remote.Failed -> Failed(h.error, actions.onRetryDetail)
        is Remote.Ready -> if (h.value.data.samples.size >= 2) {
            SectionLabel(stringResource(R.string.zm_station_history), inset = false)
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                StationHistoryChart(h.value.data.samples, colors, Modifier.fillMaxWidth().height(120.dp).padding(8.dp))
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        InfoRow(stringResource(R.string.zm_info_detector), st?.detector)
        InfoRow(stringResource(R.string.zm_info_type), st?.type)
        InfoRow(stringResource(R.string.zm_info_elevation), st?.altitudeM?.let { "${it.toInt()} m" })
        InfoRow(stringResource(R.string.zm_info_operator), st?.ownerNick)
    }
    Actions(st?.lat, st?.lon, st?.name ?: "#${sel.id}", ZhavaUrls.stationPage(sel.id), actions)
}

@Composable
private fun RouteDetail(sel: Selection.Route, colors: ZhavaColors, actions: ZhavaActions) {
    val d = (sel.detail as? Remote.Ready)?.value?.data
    val s = sel.summary
    KindHeader(ZhavaKind.ROUTE, "#${sel.id}")
    val name = d?.name ?: s?.name ?: "#${sel.id}"
    Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    val meta = listOfNotNull(
        (d?.createdMs ?: s?.createdMs)?.let { ZhavaFormat.date(it) },
        d?.device ?: s?.device,
        (d?.authorNick ?: s?.authorNick)?.let { stringResource(R.string.zm_by, it) },
    ).joinToString(" · ")
    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val max = d?.maxMicroSvH ?: s?.maxMicroSvH
    val min = d?.minMicroSvH ?: s?.minMicroSvH
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        min?.let { StatTile(stringResource(R.string.zm_stat_min), it, colors, Modifier.weight(1f)) }
        d?.avgMicroSvH?.let { StatTile(stringResource(R.string.zm_stat_avg), it, colors, Modifier.weight(1f)) }
        max?.let { StatTile(stringResource(R.string.zm_stat_max), it, colors, Modifier.weight(1f)) }
    }
    when (val det = sel.detail) {
        Remote.Loading -> Loading()
        is Remote.Failed -> Failed(det.error, actions.onRetryDetail)
        is Remote.Ready -> Unit
    }
    if (d != null && d.samples.size >= 2) {
        SectionLabel(stringResource(R.string.zm_route_profile), inset = false)
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            RouteProfileChart(d.samples, colors, Modifier.fillMaxWidth().height(110.dp).padding(8.dp))
        }
        d.description?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            InfoRow(stringResource(R.string.zm_info_location), d.locationName)
            InfoRow(stringResource(R.string.zm_info_samples), (d.pointsCount ?: d.samples.size).toString())
            InfoRow(stringResource(R.string.zm_info_duration), d.durationS?.let { durationText(it) })
        }
    }
    val hottest = d?.samples?.maxByOrNull { it.microSvH }
    val first = d?.samples?.firstOrNull()
    Actions(first?.lat, first?.lon, name, ZhavaUrls.routePage(sel.id), actions, navigateLabel = R.string.zm_navigate_start) {
        if (hottest != null) {
            OutlinedButton(onClick = { actions.onNavigate(hottest.lat, hottest.lon, "$name · max ${ZhavaFormat.dose(hottest.microSvH)} µSv/h") }) {
                Icon(Icons.Rounded.LocalFireDepartment, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.zm_navigate_hottest))
            }
        }
    }
}

private fun durationText(s: Double): String {
    val m = (s / 60).toInt()
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}

@Composable
private fun StatTile(label: String, v: Double, colors: ZhavaColors, modifier: Modifier) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(ZhavaFormat.dose(v), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = levelContentColor(levelOf(v, colors)))
            Text("µSv/h", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SpectrumDetail(sel: Selection.Spectrum, actions: ZhavaActions) {
    val d = (sel.detail as? Remote.Ready)?.value?.data
    KindHeader(ZhavaKind.SPECTRUM, "#${sel.id}")
    val name = d?.name ?: sel.hit?.title ?: "#${sel.id}"
    Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    val meta = listOfNotNull(d?.createdMs?.let { ZhavaFormat.date(it) }, d?.device, d?.laboratory).joinToString(" · ")
    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    when (val det = sel.detail) {
        Remote.Loading -> Loading()
        is Remote.Failed -> Failed(det.error, actions.onRetryDetail)
        is Remote.Ready -> Unit
    }
    if (d != null) {
        if (d.counts.size >= 8) {
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                SpectrumChart(d, Modifier.fillMaxWidth().height(170.dp).padding(8.dp))
            }
        }
        d.description?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        InfoRow(stringResource(R.string.zm_info_live_time), d.measurementTimeS?.let { durationText(it) })
    }
    val lat = d?.lat ?: sel.hit?.lat
    val lon = d?.lon ?: sel.hit?.lon
    Actions(lat, lon, name, ZhavaUrls.spectrumPage(sel.id), actions)
}

/** "Fit route" chip used by the routes panel. */
