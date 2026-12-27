package app.fieldtick.community.ui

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
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Star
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fieldtick.designsystem.StaticChip
import app.fieldtick.community.R
import app.fieldtick.map.MapBand
import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.ui.common.LevelBadge
import app.fieldtick.sessions.ui.common.LevelShape
import app.fieldtick.sessions.ui.common.Stat
import app.fieldtick.sessions.ui.common.SectionTitle
import app.fieldtick.sessions.ui.common.levelContentColor
import app.fieldtick.community.data.CommunityAreas
import app.fieldtick.community.data.CompareFinds
import app.fieldtick.community.data.Reading
import app.fieldtick.community.data.CommunityColors
import app.fieldtick.community.data.RecordKind
import app.fieldtick.community.data.CommunityPhoto
import app.fieldtick.community.data.CommunityRoute
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.designsystem.FtTonalButton

/** Content of the detail sheet for any [Selection]. */
@Composable
internal fun DetailContent(sel: Selection, state: CommunityUiState, colors: CommunityColors, nowMs: Long, actions: CommunityActions) {
    val info = state.info(sel.sourceId) ?: return
    // A source badge in the header as soon as more than one source is on.
    val badge = info.takeIf { state.enabledLayers.size > 1 }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (sel) {
            is Selection.Point -> PointDetail(sel, info, badge, state, colors, actions)
            is Selection.Station -> StationDetail(sel, info, badge, colors, nowMs, actions)
            is Selection.Route -> RouteDetail(sel, info, badge, colors, actions)
            is Selection.Spectrum -> SpectrumDetail(sel, info, badge, actions)
            is Selection.Area -> AreaDetail(sel, info, badge, state, nowMs, actions)
            is Selection.Other -> {
                KindHeader(sel.kind, badge = badge)
                Text(sel.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Hint(stringResource(R.string.cm_other_not_shown, info.domain), inset = false)
                OutlinedButton(onClick = { actions.onOpenUrl(info.pageUrl(sel.kind, sel.id)) }) { OpenOriginalLabel(info) }
            }
        }
        HorizontalDivider()
        Text(stringResource(info.texts.credit), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun KindHeader(kind: RecordKind, extra: String? = null, badge: SourceInfo? = null, label: Int? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 40.dp)) {
        if (badge != null) {
            SourceBadge(badge)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            (label?.let { stringResource(it) } ?: kindLabel(kind)).uppercase(),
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
internal fun levelOf(microSvH: Double?, colors: CommunityColors): AlarmLevel = when (microSvH?.let { colors.scale.band(it) }) {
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
private fun BigValue(reading: Reading, colors: CommunityColors, extraStats: List<Pair<String, String>> = emptyList()) {
    val (num, unit) = CommunityFormat.reading(reading)
    val level = levelOf(reading.microSvH, colors)
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LevelShape(level, size = 60.dp)
                Spacer(Modifier.size(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.cm_stat_dose_rate), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    val bg = own ?: CommunityColors.TYPICAL_BACKGROUND_MICRO_SV_H
                    Stat(
                        if (own != null) stringResource(R.string.cm_stat_ratio_own) else stringResource(R.string.cm_stat_ratio_typical, CommunityFormat.dose(bg)),
                        "×" + CommunityFormat.ratio(v / bg),
                    )
                }
                for ((label, value) in extraStats) Stat(label, value)
            }
            reading.conversion?.let { c ->
                Text(stringResource(R.string.cm_converted_from, CommunityFormat.count(reading.value), reading.unit, c), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
            if (v == null) {
                Text(stringResource(R.string.cm_unit_not_convertible), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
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
        Text(stringResource(R.string.cm_loading_detail), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Failed(error: app.fieldtick.community.data.LoadError, info: SourceInfo, onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(errorText(error, info.displayName), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        FtTonalButton(onClick = onRetry) { Text(stringResource(R.string.cm_retry)) }
    }
}

@Composable
private fun OpenOriginalLabel(info: SourceInfo) {
    Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
    Text(stringResource(R.string.cm_open_original, info.domain))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(
    lat: Double?,
    lon: Double?,
    name: String,
    url: String,
    info: SourceInfo,
    actions: CommunityActions,
    navigateLabel: Int = R.string.cm_navigate,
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
        OutlinedButton(onClick = { actions.onOpenUrl(url) }) { OpenOriginalLabel(info) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PointDetail(sel: Selection.Point, info: SourceInfo, badge: SourceInfo?, state: CommunityUiState, colors: CommunityColors, actions: CommunityActions) {
    val d = (sel.detail as? Remote.Ready)?.value?.data
    val p = sel.point
    KindHeader(RecordKind.POINT, "#${sel.id}", badge, info.texts.pointKind)
    val title = d?.title ?: p?.title ?: stringResource(R.string.cm_untitled_point)
    Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
    val meta = listOfNotNull(
        (d?.createdMs ?: p?.createdMs)?.let { CommunityFormat.date(it) },
        d?.authorNick?.let { stringResource(R.string.cm_by, it) },
    ).joinToString(" · ")
    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    // Same order as an own find: photos, then the value block.
    val photos = d?.photos ?: p?.let { info.previewPhoto(it) }?.let { listOf(it) }.orEmpty()
    if (photos.isNotEmpty()) PhotoStrip(photos, title, info)
    (d?.reading ?: p?.reading)?.let { r ->
        BigValue(
            r, colors,
            extraStats = listOfNotNull(
                (d?.device ?: p?.device)?.let { stringResource(R.string.cm_info_device) to it },
                d?.measureLength?.let { stringResource(R.string.cm_info_length) to it },
            ),
        )
    }
    when (val det = sel.detail) {
        Remote.Loading -> Loading()
        is Remote.Failed -> Failed(det.error, info, actions.onRetryDetail)
        is Remote.Ready -> Unit
    }
    if (d != null) {
        if (d.temporary || d.obsolete || d.labels.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (d.temporary) LabelChip(stringResource(R.string.cm_flag_temporary), null)
                if (d.obsolete) LabelChip(stringResource(R.string.cm_flag_obsolete), null)
                d.labels.forEach { LabelChip(it.name, it.colorArgb) }
            }
        }
        d.comment?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            InfoRow(stringResource(R.string.cm_info_radiation), d.radiation)
            InfoRow(stringResource(R.string.cm_info_elevation), d.elevationM?.let { "${it.toInt()} m" })
            InfoRow(stringResource(R.string.cm_info_location), d.locationName)
        }
    }
    val lat = p?.lat ?: d?.lat
    val lon = p?.lon ?: d?.lon
    val routeId = d?.routeId ?: p?.routeId
    Actions(lat, lon, title, info.pageUrl(RecordKind.POINT, sel.id), info, actions) {
        if (routeId != null) {
            OutlinedButton(onClick = { actions.onRouteClick(sel.sourceId, CommunityRoute(routeId, "#$routeId", null, null, null, d?.device ?: p?.device, null, null)) }) {
                Icon(Icons.Rounded.Route, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.cm_show_route))
            }
        }
    }
    if (lat != null && lon != null) CompareWithMine(lat, lon, (d?.reading ?: p?.reading)?.microSvH, state, colors, actions)
}

@Composable
private fun LabelChip(text: String, colorArgb: Int?) {
    StaticChip(
        text = text,
        containerColor = if (colorArgb != null) Color(colorArgb).copy(alpha = 0.18f) else Color.Transparent,
        outlined = colorArgb == null,
    )
}

/** Horizontally scrolling photo thumbnails; tap opens a full-screen pager. */
@Composable
private fun PhotoStrip(photos: List<CommunityPhoto>, title: String, info: SourceInfo) {
    var open by rememberSaveable { mutableStateOf<Int?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        photos.forEachIndexed { i, ph ->
            CommunityImage(
                url = ph.thumbUrl,
                maxPx = 480,
                contentDescription = stringResource(R.string.cm_photo_n, i + 1, title),
                modifier = Modifier
                    .height(140.dp)
                    .aspectRatio(if (photos.size == 1) 16f / 9f else 1.2f)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .clickable { open = i },
            )
        }
    }
    open?.let { start -> PhotoViewer(photos, start, title, info) { open = null } }
}

@Composable
private fun PhotoViewer(photos: List<CommunityPhoto>, start: Int, title: String, info: SourceInfo, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(color = MaterialTheme.colorScheme.scrim, contentColor = Color.White, modifier = Modifier.fillMaxSize()) {
            Box {
                val pager = rememberPagerState(initialPage = start) { photos.size }
                HorizontalPager(pager, Modifier.fillMaxSize()) { i ->
                    CommunityImage(photos[i].largeUrl, 1600, stringResource(R.string.cm_photo_n, i + 1, title), Modifier.fillMaxSize(), ContentScale.Fit)
                }
                IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.cm_close), tint = Color.White)
                }
                Text(
                    stringResource(R.string.cm_photo_credit, info.displayName),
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
private fun CompareWithMine(lat: Double, lon: Double, theirs: Double?, state: CommunityUiState, colors: CommunityColors, actions: CommunityActions) {
    if (state.ownFinds.isEmpty()) return
    val near = CompareFinds.near(lat, lon, state.ownFinds)
    SectionTitle(stringResource(R.string.cm_compare_title))
    if (near.isEmpty()) {
        Text(stringResource(R.string.cm_compare_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                                mine?.let { CommunityFormat.dose(it) } ?: "–",
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                color = levelContentColor(level),
                            )
                            Spacer(Modifier.size(4.dp))
                            Text("μSv/h", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 3.dp))
                            if (mine != null && theirs != null && theirs > 0) {
                                Spacer(Modifier.size(10.dp))
                                Text(
                                    stringResource(R.string.cm_compare_ratio, CommunityFormat.ratio(mine / theirs)),
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.padding(bottom = 3.dp),
                                )
                            }
                        }
                        Text(CommunityFormat.distance(n.distanceM), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun StationDetail(sel: Selection.Station, info: SourceInfo, badge: SourceInfo?, colors: CommunityColors, nowMs: Long, actions: CommunityActions) {
    val st = sel.station
    KindHeader(RecordKind.STATION, st?.code, badge)
    val hist = (sel.history as? Remote.Ready)?.value?.data
    val latest = hist?.samples?.lastOrNull()
    val reading = latest?.let { Reading(it.microSvH, "μSv/h", it.microSvH) } ?: st?.latest
    reading?.let { BigValue(it, colors) }
    Text(st?.name ?: "#${sel.id}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    (latest?.timeMs ?: st?.latestMs)?.let {
        Text(stringResource(R.string.cm_station_updated, ago(it, nowMs)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    when (val h = sel.history) {
        Remote.Loading -> Loading()
        is Remote.Failed -> Failed(h.error, info, actions.onRetryDetail)
        is Remote.Ready -> if (h.value.data.samples.size >= 2) {
            SectionLabel(stringResource(R.string.cm_station_history), inset = false)
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                StationHistoryChart(h.value.data.samples, colors, Modifier.fillMaxWidth().height(120.dp).padding(8.dp))
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        InfoRow(stringResource(R.string.cm_info_detector), st?.detector)
        InfoRow(stringResource(R.string.cm_info_type), st?.type)
        InfoRow(stringResource(R.string.cm_info_elevation), st?.altitudeM?.let { "${it.toInt()} m" })
        InfoRow(stringResource(R.string.cm_info_operator), st?.ownerNick)
    }
    Actions(st?.lat, st?.lon, st?.name ?: "#${sel.id}", info.pageUrl(RecordKind.STATION, sel.id), info, actions)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AreaDetail(sel: Selection.Area, info: SourceInfo, badge: SourceInfo?, state: CommunityUiState, nowMs: Long, actions: CommunityActions) {
    val a = sel.area
    KindHeader(RecordKind.AREA, "#${sel.id}", badge)
    Text(a.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
    val meta = listOfNotNull(
        a.createdMs?.let { CommunityFormat.date(it) },
        a.authorNick?.let { stringResource(R.string.cm_by, it) },
    ).joinToString(" · ")
    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(
        a.description ?: stringResource(R.string.cm_area_no_description),
        style = MaterialTheme.typography.bodyLarge,
        color = if (a.description == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
    )
    InfoRow(stringResource(R.string.cm_info_size), CommunityFormat.areaSize(CommunityAreas.areaM2(a)))
    state.layer(sel.sourceId)?.areasFetchedAtMs?.let {
        Text(stringResource(R.string.cm_updated, ago(it, nowMs)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    // Local only: the places of the already loaded list that lie inside the polygon.
    val inside = remember(a, state.layer(sel.sourceId)?.allPoints) { CommunityAreas.placesInside(a, state.layer(sel.sourceId)?.allPoints.orEmpty()) }
    SectionLabel(stringResource(R.string.cm_area_places_title), inset = false)
    if (inside.isEmpty()) {
        Text(stringResource(R.string.cm_area_no_places), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        Text(pluralStringResource(R.plurals.cm_area_places_count, inside.size, inside.size), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (p in inside.take(MAX_AREA_PLACES)) {
            Row(
                Modifier.fillMaxWidth().clickable { actions.onPointClick(sel.sourceId, p.id) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(p.title ?: stringResource(R.string.cm_untitled_point), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                val (num, unit) = CommunityFormat.reading(p.reading)
                Text("$num $unit", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    val at = CommunityAreas.labelPoint(a)
    Actions(
        at.lat, at.lon, a.name, info.pageUrl(RecordKind.AREA, sel.id), info, actions,
        extra = actions.onPlanSweep?.let { plan ->
            {
                OutlinedButton(onClick = { plan(a.name, a.rings, info.displayName) }) {
                    Icon(Icons.Rounded.Route, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.cm_area_plan_sweep))
                }
            }
        },
    )
}

private const val MAX_AREA_PLACES = 8

@Composable
private fun RouteDetail(sel: Selection.Route, info: SourceInfo, badge: SourceInfo?, colors: CommunityColors, actions: CommunityActions) {
    val d = (sel.detail as? Remote.Ready)?.value?.data
    val s = sel.summary
    KindHeader(RecordKind.ROUTE, "#${sel.id}", badge)
    val name = d?.name ?: s?.name ?: "#${sel.id}"
    Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    val meta = listOfNotNull(
        (d?.createdMs ?: s?.createdMs)?.let { CommunityFormat.date(it) },
        d?.device ?: s?.device,
        (d?.authorNick ?: s?.authorNick)?.let { stringResource(R.string.cm_by, it) },
    ).joinToString(" · ")
    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val max = d?.maxMicroSvH ?: s?.maxMicroSvH
    val min = d?.minMicroSvH ?: s?.minMicroSvH
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        min?.let { StatTile(stringResource(R.string.cm_stat_min), it, colors, Modifier.weight(1f)) }
        d?.avgMicroSvH?.let { StatTile(stringResource(R.string.cm_stat_avg), it, colors, Modifier.weight(1f)) }
        max?.let { StatTile(stringResource(R.string.cm_stat_max), it, colors, Modifier.weight(1f)) }
    }
    when (val det = sel.detail) {
        Remote.Loading -> Loading()
        is Remote.Failed -> Failed(det.error, info, actions.onRetryDetail)
        is Remote.Ready -> Unit
    }
    if (d != null && d.samples.size >= 2) {
        SectionLabel(stringResource(R.string.cm_route_profile), inset = false)
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            // Scrubbing the profile points the map at that exact sample (like the session chart).
            RouteProfileChart(
                d.samples, colors,
                Modifier.fillMaxWidth().height(110.dp).padding(8.dp),
                onScrubChange = actions.onRouteScrub,
            )
        }
        d.description?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            InfoRow(stringResource(R.string.cm_info_location), d.locationName)
            InfoRow(stringResource(R.string.cm_info_samples), (d.pointsCount ?: d.samples.size).toString())
            d.truncatedFrom?.let { Text(stringResource(R.string.cm_route_partial, d.samples.size, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            InfoRow(stringResource(R.string.cm_info_duration), d.durationS?.let { durationText(it) })
        }
    }
    val hottest = d?.samples?.filter { it.microSvH.isFinite() }?.maxByOrNull { it.microSvH }
    val first = d?.samples?.firstOrNull()
    Actions(first?.lat, first?.lon, name, info.pageUrl(RecordKind.ROUTE, sel.id), info, actions, navigateLabel = R.string.cm_navigate_start) {
        OutlinedButton(onClick = actions.onFitRoute) {
            Icon(Icons.Rounded.Fullscreen, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.cm_fit_route))
        }
        if (hottest != null) {
            OutlinedButton(onClick = { actions.onNavigate(hottest.lat, hottest.lon, "$name · max ${CommunityFormat.dose(hottest.microSvH)} μSv/h") }) {
                Icon(Icons.Rounded.LocalFireDepartment, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.cm_navigate_hottest))
            }
        }
    }
}

private fun durationText(s: Double): String {
    val m = (s / 60).toInt()
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}

@Composable
private fun StatTile(label: String, v: Double, colors: CommunityColors, modifier: Modifier) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(CommunityFormat.dose(v), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = levelContentColor(levelOf(v, colors)))
            Text("μSv/h", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SpectrumDetail(sel: Selection.Spectrum, info: SourceInfo, badge: SourceInfo?, actions: CommunityActions) {
    val d = (sel.detail as? Remote.Ready)?.value?.data
    KindHeader(RecordKind.SPECTRUM, "#${sel.id}", badge)
    val name = d?.name ?: sel.hit?.title ?: "#${sel.id}"
    Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    val meta = listOfNotNull(d?.createdMs?.let { CommunityFormat.date(it) }, d?.device, d?.laboratory).joinToString(" · ")
    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    when (val det = sel.detail) {
        Remote.Loading -> Loading()
        is Remote.Failed -> Failed(det.error, info, actions.onRetryDetail)
        is Remote.Ready -> Unit
    }
    if (d != null) {
        if (d.counts.size >= 8) {
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                SpectrumChart(d, Modifier.fillMaxWidth().height(170.dp).padding(8.dp))
            }
        }
        d.description?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        InfoRow(stringResource(R.string.cm_info_live_time), d.measurementTimeS?.let { durationText(it) })
    }
    val lat = d?.lat ?: sel.hit?.lat
    val lon = d?.lon ?: sel.hit?.lon
    Actions(lat, lon, name, info.pageUrl(RecordKind.SPECTRUM, sel.id), info, actions)
}

/** "Fit route" chip used by the routes panel. */
