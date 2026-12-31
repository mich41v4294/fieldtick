package app.fieldtick.community.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import app.fieldtick.community.data.CommunityNames
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.community.R
import app.fieldtick.community.data.DatePreset
import app.fieldtick.community.data.CommunityColors
import app.fieldtick.community.data.CommunityFilter
import app.fieldtick.community.data.CommunityFilters
import app.fieldtick.community.data.RecordKind
import app.fieldtick.community.data.Capability
import app.fieldtick.community.data.MarkerShape
import app.fieldtick.designsystem.FtFilterChip
import app.fieldtick.designsystem.FtSegmented
import app.fieldtick.designsystem.FtSwitch
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.FtRangeSlider
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtSupportingText
import app.fieldtick.designsystem.FtTag

@Composable
private fun PanelTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 20.dp, end = 56.dp, top = 6.dp, bottom = 4.dp),
    )
}

// ---- filters -----------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CommunityFilterContent(layer: LayerState, actions: CommunityActions, showTitle: Boolean = true, scrollable: Boolean = true) {
    val f = layer.filter
    val caps = layer.capabilities
    val info = layer.info
    val id = layer.id
    Column((if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(bottom = 16.dp)) {
        if (showTitle) PanelTitle(stringResource(R.string.cm_filters_of, info.displayName))
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Dose range (log slider); thumbs live in local state, applied on release.
            var range by remember(f.minMicroSvH, f.maxMicroSvH) {
                mutableStateOf(CommunityFilters.doseToSlider(f.minMicroSvH)..CommunityFilters.doseToSlider(f.maxMicroSvH))
            }
            val lo = CommunityFilters.sliderToDose(range.start)
            val hi = CommunityFilters.sliderToDose(range.endInclusive)
            val doseSummary = when {
                    range.start <= 0f && range.endInclusive >= 1f -> stringResource(R.string.cm_filter_dose_any)
                    range.endInclusive >= 1f -> "≥\u00A0${CommunityFormat.dose(lo)}\u00A0μSv/h"
                    range.start <= 0f -> "≤\u00A0${CommunityFormat.dose(hi)}\u00A0μSv/h"
                    else -> "${CommunityFormat.dose(lo)} – ${CommunityFormat.dose(hi)}\u00A0μSv/h"
                }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.cm_filter_dose), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(
                    doseSummary,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            val doseTitle = stringResource(R.string.cm_filter_dose)
            FtRangeSlider(
                value = range,
                onValueChange = { range = it },
                onValueChangeFinished = {
                    actions.onFilter(
                        id,
                        f.copy(
                            minMicroSvH = if (range.start <= 0f) CommunityFilter.DOSE_SLIDER_MIN else CommunityFilters.sliderToDose(range.start),
                            maxMicroSvH = if (range.endInclusive >= 1f) CommunityFilter.DOSE_SLIDER_MAX else CommunityFilters.sliderToDose(range.endInclusive),
                        ),
                    )
                },
                description = doseTitle,
                valueDescription = doseSummary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (v in listOf(0.3, 1.0, 5.0)) {
                    // Locale decimal separator: "≥ 0,3 μSv/h" in cs/sk.
                    val label = "≥\u00A0" + java.text.NumberFormat.getNumberInstance(LocalConfiguration.current.locales[0]).format(v)
                    FtFilterChip(
                        selected = f.minMicroSvH == v && f.maxMicroSvH >= CommunityFilter.DOSE_SLIDER_MAX,
                        onClick = { actions.onFilter(id, f.copy(minMicroSvH = v, maxMicroSvH = CommunityFilter.DOSE_SLIDER_MAX)) },
                        label = { Text("$label\u00A0μSv/h") },
                    )
                }
            }

            // Only the kinds this source has (a source with points only gets no "Show" section).
            val kinds = listOf(Capability.ROUTES, Capability.STATIONS, Capability.SPECTRA, Capability.AREAS).filter { info.has(it) }
            if (kinds.isNotEmpty()) {
                Text(stringResource(R.string.cm_filter_types), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FtFilterChip(f.showPoints, { actions.onFilter(id, f.copy(showPoints = !f.showPoints)) }, { Text(stringResource(R.string.cm_type_points)) })
                    if (info.has(Capability.ROUTES)) FtFilterChip(f.showRoutes, { actions.onFilter(id, f.copy(showRoutes = !f.showRoutes)) }, { Text(stringResource(R.string.cm_type_routes)) })
                    if (info.has(Capability.STATIONS)) FtFilterChip(f.showStations, { actions.onFilter(id, f.copy(showStations = !f.showStations)) }, { Text(stringResource(R.string.cm_type_stations)) })
                    if (info.has(Capability.SPECTRA)) FtFilterChip(f.showSpectra, { actions.onFilter(id, f.copy(showSpectra = !f.showSpectra)) }, { Text(stringResource(R.string.cm_type_spectra)) })
                    if (info.has(Capability.AREAS)) FtFilterChip(f.showAreas, { actions.onFilter(id, f.copy(showAreas = !f.showAreas)) }, { Text(stringResource(R.string.cm_type_areas)) })
                }
            }
            info.texts.filterNote?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }

            Text(stringResource(R.string.cm_filter_date), style = MaterialTheme.typography.titleSmall)
            FtSegmented(
                options = DatePreset.entries.toList(),
                selected = f.date,
                onSelect = { actions.onFilter(id, f.copy(date = it)) },
                label = {
                    stringResource(
                        when (it) {
                            DatePreset.ALL -> R.string.cm_date_all
                            DatePreset.YEAR -> R.string.cm_date_year
                            DatePreset.MONTH -> R.string.cm_date_month
                        },
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )
            if (!caps.hasDates && info.has(Capability.ROUTES)) {
                Text(stringResource(R.string.cm_filter_date_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // Žhavá místa users mostly carry these two; a source's own device names come first.
            val devices = (caps.devices + if (info.has(Capability.ROUTES)) listOf("RadiaCode", "Raysid") else emptyList()).distinct()
            if (devices.isNotEmpty() || f.device != null) {
                Text(stringResource(R.string.cm_filter_device), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FtFilterChip(f.device == null, { actions.onFilter(id, f.copy(device = null)) }, { Text(stringResource(R.string.cm_device_any)) })
                    for (d in devices) {
                        FtFilterChip(f.device == d, { actions.onFilter(id, f.copy(device = if (f.device == d) null else d)) }, { Text(d) })
                    }
                }
                if (caps.devices.isEmpty() && info.has(Capability.ROUTES)) {
                    Text(stringResource(R.string.cm_filter_device_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            if (info.has(Capability.PHOTOS)) SwitchRow(stringResource(R.string.cm_only_photos), f.onlyPhotos) { actions.onFilter(id, f.copy(onlyPhotos = it)) }
            SwitchRow(stringResource(R.string.cm_heatmap_long), f.heatmap) { actions.onFilter(id, f.copy(heatmap = it)) }

            Row {
                Spacer(Modifier.weight(1f))
                FtTonalButton(onClick = { actions.onResetFilters(id) }, enabled = f.activeCount > 0) { Text(stringResource(R.string.cm_filter_reset)) }
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        FtSwitch(checked = checked, onCheckedChange = onChange)
    }
}

// ---- near me -----------------------------------------------------------------------------------

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun NearMeContent(state: CommunityUiState, colors: CommunityColors, actions: CommunityActions) {
    PullToRefreshBox(isRefreshing = state.enabledLayers.any { it.status.loading }, onRefresh = actions.onRefresh) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        if (state.enabledLayers.any { it.refreshedJustNow }) FtSupportingText(stringResource(R.string.cm_updated_just_now), padding = PaddingValues(horizontal = FtSpacing.xl - FtSpacing.xs, vertical = 10.dp))
        when (val n = state.nearMe) {
            NearMeState.Hidden, NearMeState.Locating -> {
                PanelTitle(stringResource(R.string.cm_near_me))
                FtSupportingText(stringResource(R.string.cm_near_locating), padding = PaddingValues(horizontal = FtSpacing.xl - FtSpacing.xs, vertical = 10.dp))
            }
            is NearMeState.Ready -> {
                PanelTitle(stringResource(when { n.anchored -> R.string.cm_near_anchor; n.fromPosition -> R.string.cm_near_me; else -> R.string.cm_near_center }))
                if (!n.fromPosition && !n.anchored) FtSupportingText(stringResource(R.string.cm_near_center_hint), padding = PaddingValues(horizontal = FtSpacing.xl - FtSpacing.xs, vertical = 10.dp))
                if (n.items.isEmpty()) FtSupportingText(stringResource(R.string.cm_near_none), padding = PaddingValues(horizontal = FtSpacing.xl - FtSpacing.xs, vertical = 10.dp))
                val multi = state.enabledLayers.size > 1
                // Viewport sources only know what has been loaded around the map: say so.
                state.enabledLayers.filter { it.isViewport }.forEach { l -> FtSupportingText(stringResource(R.string.cm_near_loaded_only, l.info.displayName), padding = PaddingValues(horizontal = FtSpacing.xl - FtSpacing.xs, vertical = 10.dp)) }
                val unnamed = n.items.filter { it.kind == RecordKind.POINT && it.title == null }
                val openingKey = remember { "near:${System.nanoTime()}" } // a new key each time Near me is opened: fresh name budget
                LaunchedEffect(unnamed.map { it.sourceId to it.id }) {
                    unnamed.groupBy { it.sourceId }.forEach { (src, items) -> actions.onNeedNames(src, items.map { it.id }, openingKey) }
                }
                for (item in n.items) {
                    val info = state.info(item.sourceId)
                    Row(
                        Modifier.fillMaxWidth().clickable { actions.onNearbyClick(item) }.padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KindIcon(item.kind, item.reading?.microSvH, colors, info?.pointShape ?: MarkerShape.DIAMOND)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (multi && info != null) {
                                    FtTag(text = info.badge, containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, shape = RoundedCornerShape(6.dp), outlined = false)
                                    Spacer(Modifier.width(6.dp))
                                }
                                val (num, unit) = item.reading?.let { CommunityFormat.reading(it) } ?: ("–" to "")
                                Text(if (item.kind == RecordKind.AREA) kindLabel(item.kind) else "$num $unit", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                if (item.hasPhoto) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Icons.Rounded.PhotoCamera, stringResource(R.string.cm_has_photo), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Text(
                                CommunityNames.normalise(item.title) ?: if (item.kind == RecordKind.STATION) kindLabel(item.kind) else pointDisplayName(null, null),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            BearingArrow(item.bearingDeg, MaterialTheme.colorScheme.primary, Modifier.size(22.dp))
                            Text(
                                if (item.kind == RecordKind.AREA && item.distanceM <= 0.0) stringResource(R.string.cm_area_inside)
                                else "${CommunityFormat.distance(item.distanceM)} ${CommunityFormat.cardinal(item.bearingDeg)}",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }
    }
    }
}

/** Arrow pointing along a true bearing (north-up), drawn so its geometry is unambiguous. */
@Composable
internal fun BearingArrow(bearingDeg: Double, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val cx = size.width / 2
        val cy = size.height / 2
        val r = size.minDimension / 2
        val t = Math.toRadians(bearingDeg)
        // Vertices in a north-up frame (x right, y up), rotated clockwise by the bearing.
        fun pt(x: Double, y: Double): Offset {
            val rx = x * kotlin.math.cos(t) + y * kotlin.math.sin(t)
            val ry = -x * kotlin.math.sin(t) + y * kotlin.math.cos(t)
            return Offset(cx + (rx * r).toFloat(), cy - (ry * r).toFloat())
        }
        val tip = pt(0.0, 1.0)
        val right = pt(0.76, -1.0)
        val notch = pt(0.0, -0.48)
        val left = pt(-0.76, -1.0)
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(tip.x, tip.y)
            lineTo(right.x, right.y)
            lineTo(notch.x, notch.y)
            lineTo(left.x, left.y)
            close()
        }
        drawPath(path, color)
    }
}

// ---- routes in view -------------------------------------------------------------------------------

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun RoutesContent(state: CommunityUiState, colors: CommunityColors, nowMs: Long, actions: CommunityActions) {
    val layers = state.enabledLayers.filter { it.info.has(Capability.ROUTES) }
    val multi = state.enabledLayers.size > 1
    PullToRefreshBox(isRefreshing = state.enabledLayers.any { it.status.loading }, onRefresh = actions.onRefresh) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        if (state.enabledLayers.any { it.refreshedJustNow }) FtSupportingText(stringResource(R.string.cm_updated_just_now), padding = PaddingValues(horizontal = FtSpacing.xl - FtSpacing.xs, vertical = 10.dp))
        PanelTitle(stringResource(R.string.cm_routes_title))
        for (l in layers) {
            val r = l.routes
            val prefix = if (layers.size > 1) "${l.info.displayName}: " else ""
            when {
                r.needZoom -> FtSupportingText(prefix + stringResource(R.string.cm_routes_need_zoom), padding = PaddingValues(horizontal = FtSpacing.xl - FtSpacing.xs, vertical = 10.dp))
                r.loading && r.items.isEmpty() -> FtSupportingText(prefix + stringResource(R.string.cm_loading), padding = PaddingValues(horizontal = FtSpacing.xl - FtSpacing.xs, vertical = 10.dp))
                r.items.isEmpty() && r.error != null -> FtSupportingText(prefix + errorText(r.error, l.info.displayName), padding = PaddingValues(horizontal = FtSpacing.xl - FtSpacing.xs, vertical = 10.dp))
                r.items.isEmpty() -> FtSupportingText(prefix + stringResource(R.string.cm_routes_none), padding = PaddingValues(horizontal = FtSpacing.xl - FtSpacing.xs, vertical = 10.dp))
            }
            val shown = r.items.filter { CommunityFilters.matchesRoute(it, l.filter, nowMs) }.sortedByDescending { it.maxMicroSvH ?: 0.0 }
            for (route in shown) {
                Row(
                    Modifier.fillMaxWidth().clickable { actions.onRouteClick(l.id, route) }.padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KindIcon(RecordKind.ROUTE, route.maxMicroSvH, colors)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(route.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (multi) {
                                FtTag(text = l.info.badge, containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, shape = RoundedCornerShape(6.dp), outlined = false)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(
                                listOfNotNull(route.createdMs?.let { CommunityFormat.date(it) }, route.device, route.authorNick).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    route.maxMicroSvH?.let {
                        Column(horizontalAlignment = Alignment.End) {
                            Text(stringResource(R.string.cm_stat_max), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("${CommunityFormat.dose(it)} μSv/h", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            if (r.items.size >= 30) FtSupportingText(stringResource(R.string.cm_routes_limit), padding = PaddingValues(horizontal = FtSpacing.xl - FtSpacing.xs, vertical = 10.dp))
        }
    }
    }
}

// ---- legend ----------------------------------------------------------------------------------------

@Composable
internal fun LegendContent(state: CommunityUiState, colors: CommunityColors) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        PanelTitle(stringResource(R.string.cm_legend))
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val ticks = listOf(0.05, 0.1, 0.3, 1.0, 3.0, 10.0, 100.0)
            val n = 48
            val brush = Brush.horizontalGradient((0 until n).map { i -> Color(colors.argb(CommunityFilters.sliderToDose(i / (n - 1f)))) })
            Box(Modifier.fillMaxWidth().height(18.dp)) {
                Canvas(Modifier.fillMaxWidth().height(18.dp)) {
                    drawRoundRect(brush, cornerRadius = androidx.compose.ui.geometry.CornerRadius(9.dp.toPx()))
                }
            }
            Row(Modifier.fillMaxWidth()) {
                ticks.forEachIndexed { i, v ->
                    Text(
                        CommunityFormat.dose(v).let { t -> if (t.contains('.') || t.contains(',')) t.trimEnd('0').trimEnd('.', ',') else t },
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f),
                        textAlign = if (i == 0) androidx.compose.ui.text.style.TextAlign.Start else if (i == ticks.lastIndex) androidx.compose.ui.text.style.TextAlign.End else androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
            Text(stringResource(R.string.cm_legend_scale), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // One marker per enabled source (each source has its own shape; own finds stay round).
            val shown = state.enabledLayers.ifEmpty { state.layers }
            for (l in shown) {
                LegendRow(stringResource(l.info.texts.legendPoint)) { Mark(l.info.pointShape.shape(), Color(colors.argb(0.4)), ring = 2.dp) }
            }
            val photoLayer = shown.firstOrNull { it.info.has(Capability.PHOTOS) }
            if (photoLayer != null) {
                LegendRow(stringResource(R.string.cm_legend_photo)) { Mark(photoLayer.info.pointShape.shape(), Color(colors.argb(0.4)), ring = 3.5.dp) }
            }
            LegendRow(stringResource(R.string.cm_legend_cluster)) {
                Box(
                    Modifier.size(30.dp).background(MaterialTheme.colorScheme.surface, CircleShape).padding(2.dp).background(Color(colors.argb(3.0)), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Text("12", color = MaterialTheme.colorScheme.surface, style = MaterialTheme.typography.labelSmall) }
            }
            if (shown.any { it.info.has(Capability.STATIONS) }) {
                LegendRow(stringResource(R.string.cm_legend_station)) { Mark(RoundedCornerShape(6.dp), Color(colors.argb(0.12)), ring = 2.5.dp) }
            }
            LegendRow(stringResource(R.string.cm_legend_own)) {
                Box(Modifier.size(22.dp).background(MaterialTheme.colorScheme.surface, CircleShape).padding(3.dp).background(Color(colors.argb(0.4)), CircleShape))
            }
            val routeLayers = shown.filter { it.info.has(Capability.ROUTES) }
            if (routeLayers.isEmpty()) {
                LegendRow(stringResource(R.string.cm_legend_route)) {
                    RouteLegendMark(null, colors)
                }
            } else {
                for (layer in routeLayers) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                            RouteLegendMark(layer.info.routeLineDashed, colors)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.cm_legend_route), style = MaterialTheme.typography.bodyMedium)
                            Text(layer.info.displayName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        FtTag(text = layer.info.badge, containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, shape = RoundedCornerShape(6.dp), outlined = false)
                    }
                }
            }
            LegendRow(stringResource(R.string.cm_legend_unknown)) { Mark((shown.lastOrNull()?.info?.pointShape ?: MarkerShape.DIAMOND).shape(), Color(CommunityColors.UNKNOWN_ARGB), ring = 2.dp) }
        }
    }
}

@Composable
private fun RouteLegendMark(dashed: Boolean?, colors: CommunityColors) {
    val outline = MaterialTheme.colorScheme.surface
    Canvas(Modifier.size(28.dp)) {
        val a = Offset(0f, size.height * 0.7f)
        val m = Offset(size.width / 2, size.height * 0.4f)
        val e = Offset(size.width, size.height * 0.3f)
        val dash = if (dashed == true) androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()), 0f) else null
        drawLine(outline, a, m, strokeWidth = 8.dp.toPx(), pathEffect = dash)
        drawLine(outline, m, e, strokeWidth = 8.dp.toPx(), pathEffect = dash)
        drawLine(Color(colors.argb(0.2)), a, m, strokeWidth = 5.dp.toPx(), pathEffect = dash)
        drawLine(Color(colors.argb(2.0)), m, e, strokeWidth = 5.dp.toPx(), pathEffect = dash)
    }
}

@Composable
private fun LegendRow(text: String, icon: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A map marker sample: [shape] in [color], outlined in the surface colour (as on the map). */
@Composable
private fun Mark(shape: androidx.compose.ui.graphics.Shape, color: Color, ring: androidx.compose.ui.unit.Dp) {
    Box(Modifier.size(24.dp).background(MaterialTheme.colorScheme.surface, shape).padding(ring).background(color, shape))
}
