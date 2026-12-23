package app.fieldtick.zhava.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.zhava.R
import app.fieldtick.zhava.data.DatePreset
import app.fieldtick.zhava.data.ZhavaColors
import app.fieldtick.zhava.data.ZhavaFilter
import app.fieldtick.zhava.data.ZhavaFilters
import app.fieldtick.zhava.data.ZhavaKind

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
fun ZhavaFilterContent(state: ZhavaUiState, actions: ZhavaActions, showTitle: Boolean = true, scrollable: Boolean = true) {
    val f = state.filter
    val caps = state.capabilities
    Column((if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(bottom = 16.dp)) {
        if (showTitle) PanelTitle(stringResource(R.string.zm_filters))
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Dose range (log slider); thumbs live in local state, applied on release.
            var range by remember(f.minMicroSvH, f.maxMicroSvH) {
                mutableStateOf(ZhavaFilters.doseToSlider(f.minMicroSvH)..ZhavaFilters.doseToSlider(f.maxMicroSvH))
            }
            val lo = ZhavaFilters.sliderToDose(range.start)
            val hi = ZhavaFilters.sliderToDose(range.endInclusive)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.zm_filter_dose), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(
                    when {
                        range.start <= 0f && range.endInclusive >= 1f -> stringResource(R.string.zm_filter_dose_any)
                        range.endInclusive >= 1f -> "≥ ${ZhavaFormat.dose(lo)} µSv/h"
                        range.start <= 0f -> "≤ ${ZhavaFormat.dose(hi)} µSv/h"
                        else -> "${ZhavaFormat.dose(lo)} – ${ZhavaFormat.dose(hi)} µSv/h"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            RangeSlider(
                value = range,
                onValueChange = { range = it },
                onValueChangeFinished = {
                    actions.onFilter(
                        f.copy(
                            minMicroSvH = if (range.start <= 0f) ZhavaFilter.DOSE_SLIDER_MIN else ZhavaFilters.sliderToDose(range.start),
                            maxMicroSvH = if (range.endInclusive >= 1f) ZhavaFilter.DOSE_SLIDER_MAX else ZhavaFilters.sliderToDose(range.endInclusive),
                        ),
                    )
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, v) in listOf("≥ 0.3" to 0.3, "≥ 1" to 1.0, "≥ 5" to 5.0)) {
                    FilterChip(
                        selected = f.minMicroSvH == v && f.maxMicroSvH >= ZhavaFilter.DOSE_SLIDER_MAX,
                        onClick = { actions.onFilter(f.copy(minMicroSvH = v, maxMicroSvH = ZhavaFilter.DOSE_SLIDER_MAX)) },
                        label = { Text("$label µSv/h") },
                    )
                }
            }

            Text(stringResource(R.string.zm_filter_types), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(f.showPoints, { actions.onFilter(f.copy(showPoints = !f.showPoints)) }, { Text(stringResource(R.string.zm_type_points)) })
                FilterChip(f.showRoutes, { actions.onFilter(f.copy(showRoutes = !f.showRoutes)) }, { Text(stringResource(R.string.zm_type_routes)) })
                FilterChip(f.showStations, { actions.onFilter(f.copy(showStations = !f.showStations)) }, { Text(stringResource(R.string.zm_type_stations)) })
                FilterChip(f.showSpectra, { actions.onFilter(f.copy(showSpectra = !f.showSpectra)) }, { Text(stringResource(R.string.zm_type_spectra)) })
            }
            Text(stringResource(R.string.zm_filter_spectra_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Text(stringResource(R.string.zm_filter_date), style = MaterialTheme.typography.titleSmall)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val opts = listOf(DatePreset.ALL to R.string.zm_date_all, DatePreset.YEAR to R.string.zm_date_year, DatePreset.MONTH to R.string.zm_date_month)
                opts.forEachIndexed { i, (p, res) ->
                    SegmentedButton(
                        selected = f.date == p,
                        onClick = { actions.onFilter(f.copy(date = p)) },
                        shape = SegmentedButtonDefaults.itemShape(i, opts.size),
                    ) { Text(stringResource(res)) }
                }
            }
            if (!caps.hasDates) {
                Text(stringResource(R.string.zm_filter_date_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Text(stringResource(R.string.zm_filter_device), style = MaterialTheme.typography.titleSmall)
            val devices = (caps.devices + listOf("RadiaCode", "Raysid")).distinct()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(f.device == null, { actions.onFilter(f.copy(device = null)) }, { Text(stringResource(R.string.zm_device_any)) })
                for (d in devices) {
                    FilterChip(f.device == d, { actions.onFilter(f.copy(device = if (f.device == d) null else d)) }, { Text(d) })
                }
            }
            if (caps.devices.isEmpty()) {
                Text(stringResource(R.string.zm_filter_device_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            SwitchRow(stringResource(R.string.zm_only_photos), f.onlyPhotos) { actions.onFilter(f.copy(onlyPhotos = it)) }
            SwitchRow(stringResource(R.string.zm_heatmap_long), f.heatmap) { actions.onFilter(f.copy(heatmap = it)) }

            Row {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = actions.onResetFilters, enabled = f.activeCount > 0) { Text(stringResource(R.string.zm_filter_reset)) }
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
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

// ---- near me -----------------------------------------------------------------------------------

@Composable
internal fun NearMeContent(state: ZhavaUiState, colors: ZhavaColors, actions: ZhavaActions) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        when (val n = state.nearMe) {
            NearMeState.Hidden, NearMeState.Locating -> {
                PanelTitle(stringResource(R.string.zm_near_me))
                Hint(stringResource(R.string.zm_near_locating))
            }
            is NearMeState.Ready -> {
                PanelTitle(stringResource(when { n.anchored -> R.string.zm_near_anchor; n.fromPosition -> R.string.zm_near_me; else -> R.string.zm_near_center }))
                if (!n.fromPosition && !n.anchored) Hint(stringResource(R.string.zm_near_center_hint))
                if (n.items.isEmpty()) Hint(stringResource(R.string.zm_near_none))
                for (item in n.items) {
                    Row(
                        Modifier.fillMaxWidth().clickable { actions.onNearbyClick(item) }.padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KindIcon(item.kind, item.reading?.microSvH, colors)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val (num, unit) = item.reading?.let { ZhavaFormat.reading(it) } ?: ("–" to "")
                                Text("$num $unit", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                if (item.hasPhoto) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Icons.Rounded.PhotoCamera, stringResource(R.string.zm_has_photo), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Text(
                                item.title ?: if (item.kind == ZhavaKind.STATION) kindLabel(item.kind) else stringResource(R.string.zm_untitled_point),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            BearingArrow(item.bearingDeg, MaterialTheme.colorScheme.primary, Modifier.size(22.dp))
                            Text(
                                "${ZhavaFormat.distance(item.distanceM)} ${ZhavaFormat.cardinal(item.bearingDeg)}",
                                style = MaterialTheme.typography.labelMedium,
                            )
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
internal fun RoutesContent(state: ZhavaUiState, colors: ZhavaColors, nowMs: Long, actions: ZhavaActions) {
    val r = state.routes
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        PanelTitle(stringResource(R.string.zm_routes_title))
        when {
            r.needZoom -> Hint(stringResource(R.string.zm_routes_need_zoom))
            r.loading && r.items.isEmpty() -> Hint(stringResource(R.string.zm_loading))
            r.items.isEmpty() && r.error != null -> Hint(errorText(r.error))
            r.items.isEmpty() -> Hint(stringResource(R.string.zm_routes_none))
        }
        val t = nowMs
        val shown = r.items.filter { ZhavaFilters.matchesRoute(it, state.filter, t) }.sortedByDescending { it.maxMicroSvH ?: 0.0 }
        for (route in shown) {
            Row(
                Modifier.fillMaxWidth().clickable { actions.onRouteClick(route) }.padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KindIcon(ZhavaKind.ROUTE, route.maxMicroSvH, colors)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(route.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(route.createdMs?.let { ZhavaFormat.date(it) }, route.device, route.authorNick).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                route.maxMicroSvH?.let {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(stringResource(R.string.zm_stat_max), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${ZhavaFormat.dose(it)} µSv/h", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        if (r.items.size >= 30) Hint(stringResource(R.string.zm_routes_limit))
    }
}

// ---- legend ----------------------------------------------------------------------------------------

@Composable
internal fun LegendContent(colors: ZhavaColors) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        PanelTitle(stringResource(R.string.zm_legend))
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val ticks = listOf(0.05, 0.1, 0.3, 1.0, 3.0, 10.0, 100.0)
            val n = 48
            val brush = Brush.horizontalGradient((0 until n).map { i -> Color(colors.argb(ZhavaFilters.sliderToDose(i / (n - 1f)))) })
            Box(Modifier.fillMaxWidth().height(18.dp)) {
                Canvas(Modifier.fillMaxWidth().height(18.dp)) {
                    drawRoundRect(brush, cornerRadius = androidx.compose.ui.geometry.CornerRadius(9.dp.toPx()))
                }
            }
            Row(Modifier.fillMaxWidth()) {
                ticks.forEachIndexed { i, v ->
                    Text(
                        ZhavaFormat.dose(v).trimEnd('0').trimEnd('.', ','),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f),
                        textAlign = if (i == 0) androidx.compose.ui.text.style.TextAlign.Start else if (i == ticks.lastIndex) androidx.compose.ui.text.style.TextAlign.End else androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
            Text(stringResource(R.string.zm_legend_scale), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LegendRow(stringResource(R.string.zm_legend_point)) { Mark(DiamondShape, Color(colors.argb(0.4)), ring = 2.dp) }
            LegendRow(stringResource(R.string.zm_legend_photo)) { Mark(DiamondShape, Color(colors.argb(0.4)), ring = 3.5.dp) }
            LegendRow(stringResource(R.string.zm_legend_cluster)) {
                Box(
                    Modifier.size(30.dp).background(MaterialTheme.colorScheme.surface, CircleShape).padding(2.dp).background(Color(colors.argb(3.0)), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Text("12", color = MaterialTheme.colorScheme.surface, style = MaterialTheme.typography.labelSmall) }
            }
            LegendRow(stringResource(R.string.zm_legend_station)) { Mark(RoundedCornerShape(6.dp), Color(colors.argb(0.12)), ring = 2.5.dp) }
            LegendRow(stringResource(R.string.zm_legend_own)) {
                Box(Modifier.size(22.dp).background(MaterialTheme.colorScheme.surface, CircleShape).padding(3.dp).background(Color(colors.argb(0.4)), CircleShape))
            }
            LegendRow(stringResource(R.string.zm_legend_route)) {
                val outline = MaterialTheme.colorScheme.surface
                Canvas(Modifier.size(28.dp)) {
                    val a = Offset(0f, size.height * 0.7f)
                    val m = Offset(size.width / 2, size.height * 0.4f)
                    val e = Offset(size.width, size.height * 0.3f)
                    drawLine(outline, a, m, strokeWidth = 8.dp.toPx()); drawLine(outline, m, e, strokeWidth = 8.dp.toPx())
                    drawLine(Color(colors.argb(0.2)), a, m, strokeWidth = 5.dp.toPx())
                    drawLine(Color(colors.argb(2.0)), m, e, strokeWidth = 5.dp.toPx())
                }
            }
            LegendRow(stringResource(R.string.zm_legend_unknown)) { Mark(DiamondShape, Color(ZhavaColors.UNKNOWN_ARGB), ring = 2.dp) }
        }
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
