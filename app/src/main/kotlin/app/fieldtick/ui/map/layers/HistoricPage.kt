package app.fieldtick.ui.map.layers

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.designsystem.FtEmptyHint
import app.fieldtick.designsystem.FtIconButton
import app.fieldtick.designsystem.FtSectionHeader
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtTimeline
import app.fieldtick.designsystem.FtTimelineStop
import app.fieldtick.map.HistoricEpoch
import app.fieldtick.map.HistoricImagery
import app.fieldtick.map.MapViewport
import app.fieldtick.ui.map.GeologyOpacity
import app.fieldtick.ui.map.LayerSwitch

/**
 * The historic imagery layer as the layers sheet and the map control see it: one source of truth (the persisted
 * [MapLayerPrefs]), so the switch, the epoch and the opacity never disagree between the two places.
 * [available] are the epochs covering the current view (oldest first) and [effective] the one drawn (the chosen one, or the
 * nearest year when the chosen one has no imagery in view).
 */
internal class HistoricControls(
    val enabled: Boolean,
    val available: List<HistoricEpoch>,
    val effective: HistoricEpoch?,
    val chosenId: String,
    val opacity: Float,
    val onEnabled: (Boolean) -> Unit,
    val onSelect: (HistoricEpoch) -> Unit,
    val onOpacityLive: (Float) -> Unit,
    val onOpacityCommit: (Float) -> Unit,
    /** Keep the base map's current roads and labels on top of the historic imagery. */
    val roadsOnTop: Boolean = true,
    val onRoadsOnTop: (Boolean) -> Unit = {},
    /** The oldest year of the epochs in view that need a closer zoom than the map has now (null when none is held back). */
    val zoomInYear: String? = null,
) {
    /** The chosen epoch is not drawn because the view has no imagery of it. */
    val fellBack: Boolean get() = effective != null && chosenId.isNotEmpty() && effective.id != chosenId

    /** The map control shows while the layer is on and has something to pick. */
    val showOnMap: Boolean get() = enabled && effective != null

    companion object {
        /** Builds the controls from the persisted prefs and the camera's viewport (null before the first camera report). */
        fun of(
            prefs: MapLayerPrefs,
            viewport: MapViewport?,
            onPrefs: ((MapLayerPrefs) -> MapLayerPrefs) -> Unit,
            onLive: (Float) -> Unit,
            opacity: Float = prefs.historicOpacity,
        ): HistoricControls {
            val inView = HistoricImagery.availableFor(viewport?.bounds)
            val available = HistoricImagery.atZoom(inView, viewport?.zoom)
            val held = inView - available.toSet()
            return HistoricControls(
                enabled = prefs.historic,
                available = available,
                effective = HistoricImagery.effective(available, prefs.historicEpoch),
                chosenId = prefs.historicEpoch,
                opacity = opacity,
                onEnabled = { v -> onPrefs { it.copy(historic = v) } },
                onSelect = { e -> onPrefs { it.copy(historicEpoch = e.id) } },
                onOpacityLive = onLive,
                onOpacityCommit = { v -> onLive(v); onPrefs { it.copy(historicOpacity = v) } },
                roadsOnTop = prefs.historicRoads,
                onRoadsOnTop = { v -> onPrefs { it.copy(historicRoads = v) } },
                zoomInYear = held.firstOrNull()?.yearFrom?.toString(),
            )
        }
    }
}

/** The UI language (ISO 639-1) that picks the catalogue's localized texts. */
@Composable
internal fun historicLanguage(): String = LocalConfiguration.current.locales[0].language

/** The stops of [epochs] for [FtTimeline]: the year (range) on the stop, the epoch's name under it and in the announcement. */
@Composable
internal fun historicStops(epochs: List<HistoricEpoch>): List<FtTimelineStop> {
    val language = historicLanguage()
    return epochs.map { FtTimelineStop(label = it.yearLabelIn(language), supporting = it.label.resolve(language)) }
}

/** The timeline of the current view's epochs: the sheet row (full) and the floating map control (compact) are this one composable. */
@Composable
internal fun HistoricTimeline(controls: HistoricControls, compact: Boolean, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    val stops = historicStops(controls.available)
    val index = controls.available.indexOfFirst { it.id == controls.effective?.id }.coerceAtLeast(0)
    FtTimeline(
        stops = stops,
        selectedIndex = index,
        onSelect = { i -> controls.available.getOrNull(i)?.let(controls.onSelect) },
        modifier = modifier,
        compact = compact,
        title = stringResource(R.string.ft_hist_timeline_label),
        trailing = trailing,
    )
}

/** The floating timeline over the map: the compact [FtTimeline] and a close button that switches the layer off. */
@Composable
internal fun HistoricMapControl(controls: HistoricControls, modifier: Modifier = Modifier) {
    HistoricTimeline(
        controls, compact = true, modifier = modifier,
        trailing = {
            FtIconButton(icon = Icons.Rounded.Close, label = stringResource(R.string.ft_hist_close), onClick = { controls.onEnabled(false) })
        },
    )
}

/** The "Historic imagery" section of the Base map page: switch, timeline of the epochs in view, what is shown, and the opacity. */
@Composable
internal fun HistoricSection(controls: HistoricControls) {
    FtSectionHeader(
        stringResource(R.string.ft_hist_title),
        padding = androidx.compose.foundation.layout.PaddingValues(start = FtSpacing.xl - FtSpacing.xs, end = FtSpacing.xl - FtSpacing.xs, top = FtSpacing.m, bottom = FtSpacing.xs),
    )
    LayerSwitch(Icons.Rounded.History, stringResource(R.string.ft_hist_title), stringResource(R.string.ft_hist_description), controls.enabled) { controls.onEnabled(it) }
    if (!controls.enabled) return
    val effective = controls.effective
    val zoomHint = controls.zoomInYear?.let { stringResource(R.string.ft_hist_zoom_hint, it) }
    if (effective == null) {
        FtEmptyHint(zoomHint ?: stringResource(R.string.ft_hist_empty), Modifier.padding(start = 58.dp), if (zoomHint != null) Icons.Rounded.ZoomIn else Icons.Rounded.Inbox)
        return
    }
    zoomHint?.let { FtEmptyHint(it, Modifier.padding(start = 58.dp), Icons.Rounded.ZoomIn) }
    val language = historicLanguage()
    Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = FtSpacing.s), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(FtSpacing.xs)) {
        HistoricTimeline(controls, compact = false)
        if (controls.fellBack) {
            Text(
                stringResource(R.string.ft_hist_fallback, effective.yearLabelIn(language)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 54.dp),
            )
        }
        Text(
            effective.attribution.resolve(language),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 54.dp),
        )
    }
    LayerSwitch(Icons.Rounded.Route, stringResource(R.string.ft_hist_roads), null, controls.roadsOnTop) { controls.onRoadsOnTop(it) }
    GeologyOpacity(
        controls.opacity, controls.onOpacityLive, controls.onOpacityCommit,
        title = R.string.ft_hist_opacity, description = R.string.ft_hist_opacity_label,
    )
}
