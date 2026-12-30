package app.fieldtick.spectrum

import app.fieldtick.designsystem.FtAlertDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.horizontalScroll
import app.fieldtick.designsystem.FtBackButton
import app.fieldtick.designsystem.ftHorizontalEdgeFade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowLeft
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.connectedToggleButtonShapes
import app.fieldtick.signal.spectrum.NuclideCatalog
import app.fieldtick.signal.spectrum.EnergyResolution
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.spectrum.plot.CursorSteps
import app.fieldtick.spectrum.plot.PlotContent
import app.fieldtick.spectrum.plot.PlotMath
import app.fieldtick.spectrum.plot.PlotModel
import app.fieldtick.spectrum.plot.SpectrumPlot
import app.fieldtick.spectrum.plot.SpectrumPlotState
import app.fieldtick.spectrum.plot.markerLinesFor
import app.fieldtick.spectrum.plot.rememberSpectrumPlotState
import java.util.Locale
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.FtInfoButton
import app.fieldtick.model.DoseFormat
import app.fieldtick.signal.spectrum.SpectrumEnergy

/**
 * Spectrum screen: plot with isotope markers / peaks / ROIs, view toggles, isotope-hint card, statistics and
 * controls. Stateless: everything comes from [state]; user intents go to [actions]. Only ephemeral UI state
 * (zoom, crosshair, open dialogs) lives here — hoist [plotState] to keep zoom across recreation of the screen.
 *
 * @param onBack shows a navigation (back) icon when not null (e.g. a saved snapshot opened from the list).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpectrumScreen(
    state: SpectrumUiState,
    actions: SpectrumActions,
    modifier: Modifier = Modifier,
    plotState: SpectrumPlotState = rememberSpectrumPlotState(),
    onBack: (() -> Unit)? = null,
) {
    val colors = rememberSpectrumColors(state.highContrast)
    var showReset by rememberSaveable { mutableStateOf(false) }
    var showSave by rememberSaveable { mutableStateOf(false) }
    var infoNuclide by rememberSaveable { mutableStateOf<String?>(null) }
    CompositionLocalProvider(LocalHighContrast provides state.highContrast) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (onBack != null) {
                        FtBackButton(onBack)
                    }
                },
                title = {
                    Column {
                        Text(
                            state.snapshotName?.takeIf { state.isSnapshot && it.isNotBlank() } ?: stringResource(R.string.sp_title),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            subtitle(state),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    if (!state.isSnapshot) {
                        IconButton(onClick = actions::onOpenCalibration) {
                            Icon(Icons.Rounded.Tune, contentDescription = stringResource(R.string.ec_open))
                        }
                    }
                    IconButton(onClick = actions::onOpenSnapshots) { Icon(Icons.Rounded.FolderOpen, contentDescription = stringResource(R.string.sp_saved_spectra)) }
                    IconButton(onClick = actions::onShare, enabled = state.spectrum != null && !state.busy) {
                        Icon(Icons.Rounded.Share, contentDescription = stringResource(R.string.sp_share))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val landscape = maxWidth > maxHeight && maxWidth >= 560.dp
            val sideWidth = (maxWidth * 0.36f).coerceIn(300.dp, 420.dp)
            if (state.spectrum == null) {
                EmptySpectrum(state, actions, Modifier.fillMaxSize())
            } else if (landscape) {
                Row(Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PlotCard(state, actions, plotState, colors, plotHeight = null, showChips = false, onNuclide = { infoNuclide = it }, modifier = Modifier.weight(1f).fillMaxHeight())
                    Column(
                        Modifier.width(sideWidth).fillMaxHeight().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, border = cardBorder()) {
                            Column(Modifier.padding(vertical = 8.dp)) { PlotOptions(state, actions, colors) }
                        }
                        SidePanel(state, actions, colors, onReset = { showReset = true }, onSave = { showSave = true }, onNuclide = { infoNuclide = it })
                    }
                }
            } else {
                val plotH = (maxWidth * 0.9f).coerceIn(260.dp, 420.dp)
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PlotCard(state, actions, plotState, colors, plotHeight = plotH, onNuclide = { infoNuclide = it }, modifier = Modifier.fillMaxWidth())
                    SidePanel(state, actions, colors, onReset = { showReset = true }, onSave = { showSave = true }, onNuclide = { infoNuclide = it })
                }
            }
        }
    }
    }
    infoNuclide?.let { id -> NuclideCatalog.facts(id) }?.let { facts -> IsotopeInfoSheet(facts, onDismiss = { infoNuclide = null }) }
    if (showReset && !state.isSnapshot) ResetDialog(onDismiss = { showReset = false }, onConfirm = { showReset = false; actions.onResetSpectrum() })
    if (showSave && !state.isSnapshot) SaveSnapshotDialog(
        defaultName = state.defaultSnapshotName,
        onDismiss = { showSave = false },
        onSave = { name, bg -> showSave = false; actions.onSaveSnapshot(name, bg) },
    )
}

@Composable
private fun subtitle(s: SpectrumUiState): String {
    val dev = s.deviceLabel ?: stringResource(R.string.sp_device_fallback)
    val status = when {
        s.isSnapshot -> s.snapshotWallMs?.let {
            stringResource(R.string.sp_status_saved, Fmt.date(it, stringResource(R.string.sp_date_pattern), LocalConfiguration.current.locales[0]))
        } ?: stringResource(R.string.sp_status_snapshot)
        s.noSpectrometer -> stringResource(R.string.sp_status_no_spectrometer)
        !s.live -> stringResource(R.string.sp_status_not_connected)
        s.autoRefreshS <= 0 -> stringResource(R.string.sp_status_paused)
        else -> stringResource(R.string.sp_status_live, s.autoRefreshS)
    }
    // A snapshot's date matters more than the device label: lead with it so it survives the ellipsis.
    return if (s.isSnapshot) "$status · $dev" else "$dev · $status"
}

@Composable
private fun SidePanel(state: SpectrumUiState, actions: SpectrumActions, colors: SpectrumColors, onReset: () -> Unit, onSave: () -> Unit, onNuclide: (String) -> Unit) {
    val sp = state.spectrum ?: return
    StatsRow(sp, showEnergy = !state.uncalibrated, gross = state.view.subtractBackground && state.subtractionAvailable)
    // Channel numbers are not energies: no isotope hint or K/U/Th card until the energy calibration is done.
    if (state.uncalibrated) { ControlsCard(state, actions, onReset, onSave); return }
    ClassificationCard(
        hint = state.analysis?.hint,
        analyzing = state.analyzing,
        backgroundSubtracted = state.analysis?.hintBackgroundSubtracted == true,
        hasBackground = state.background != null,
        liveTimeS = sp.data.liveTimeS,
        totalCounts = sp.data.totalCounts,
        colors = colors,
    )
    AnalysisCard(
        analysis = state.analysis,
        hasBackground = state.background != null,
        referenceCount = state.kuthReferences,
        geometry = state.kuthGeometry,
        actions = actions,
        onNuclide = onNuclide,
    )
    ControlsCard(state, actions, onReset, onSave)
}

// ---------------------------------------------------------------------------------------------------
// Plot card
// ---------------------------------------------------------------------------------------------------

@Composable
private fun PlotCard(
    state: SpectrumUiState,
    actions: SpectrumActions,
    plotState: SpectrumPlotState,
    colors: SpectrumColors,
    plotHeight: Dp?,
    onNuclide: (String) -> Unit,
    modifier: Modifier = Modifier,
    showChips: Boolean = true,
) {
    val sp = state.spectrum ?: return
    val v = state.view
    val resolution = remember { EnergyResolution() }
    val bg = state.background
    val cmp = state.compare
    val uncal = state.uncalibrated
    // "per keV" means nothing on a channel axis.
    val yUnit = if (uncal) YUnit.COUNTS else v.yUnit
    val model = remember(sp, bg, cmp, yUnit, v.subtractBackground, v.smooth) {
        PlotModel.build(sp.data, bg?.data, cmp?.data, yUnit, v.subtractBackground, v.smooth, resolution)
    }
    // No isotope lines, peaks, windows or hint on an uncalibrated (channel) axis.
    val markers = remember(v.markers, uncal) { if (uncal) emptyList() else markerLinesFor(v.markers, resolution) }
    val analysis = state.analysis
    val hint = if (uncal) null else analysis?.hint
    val peaks = remember(analysis, uncal) {
        // Unmatched "peaks" at the electronic threshold are artefacts, not lines.
        if (uncal) emptyList() else analysis?.peaks.orEmpty().filter { it.bestMatch != null || it.energyKeV >= 45.0 }
    }
    val log = v.yScale == YScale.LOG
    val content = remember(model, log, markers, peaks, v.showPeaks, v.showRois, v.showBackground, v.showCompare, hint) {
        PlotContent(
            model = model,
            log = log,
            markers = markers,
            peaks = peaks,
            showPeaks = v.showPeaks,
            rois = hint?.windows,
            showRois = v.showRois && !uncal,
            showBackground = v.showBackground,
            showCompare = v.showCompare,
            resolution = resolution,
            hint = hint,
        )
    }
    Surface(modifier = modifier, shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, border = cardBorder()) {
        Column(Modifier.padding(top = 12.dp, bottom = 12.dp)) {
            if (uncal) {
                UncalibratedChip(live = !state.isSnapshot, onOpen = actions::onOpenCalibration, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp))
            }
            // Only when an in-app energy calibration is (or was) in use, so the usual screen is unchanged.
            state.calibration?.takeIf { !uncal }?.let { badge ->
                CalibrationChip(badge, live = !state.isSnapshot, onOpen = actions::onOpenCalibration, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp))
            }
            Legend(state, model.subtracted, plotState, colors, actions, Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(6.dp))
            val plotMod = if (plotHeight != null) Modifier.fillMaxWidth().height(plotHeight) else Modifier.fillMaxWidth().weight(1f).heightIn(min = 240.dp)
            SpectrumPlot(
                content = content,
                state = plotState,
                colors = colors,
                modifier = plotMod.padding(horizontal = 8.dp),
                description = plotDescription(state),
                onNuclideTap = onNuclide,
            )
            PlotControls(plotState, model, peaks, Modifier.padding(horizontal = 8.dp))
            if (showChips) {
                Spacer(Modifier.height(8.dp))
                PlotOptions(state, actions, colors)
            }
        }
    }
}

/**
 * Zoom and crosshair without gestures: zoom out / in / reset, step the crosshair to the previous or next peak or one
 * channel at a time. The readout below it is a polite live region, so TalkBack announces the energy and counts of
 * every step.
 */
@Composable
private fun PlotControls(plotState: SpectrumPlotState, model: PlotModel, peaks: List<app.fieldtick.signal.spectrum.Peak>, modifier: Modifier = Modifier) {
    val cal = model.calibration
    val channels = model.rawCounts.size
    val peakEnergies = remember(peaks) { peaks.map { it.energyKeV } }
    val focus = if (plotState.cursorKeV != null) plotState.cursorKeV!! else (plotState.windowMinKeV + plotState.windowMaxKeV) / 2
    fun moveTo(keV: Double?) {
        if (keV == null) return
        plotState.cursorKeV = keV
        // Keep the cursor in view: pan when it left the window.
        if (keV < plotState.windowMinKeV || keV > plotState.windowMaxKeV) {
            val span = plotState.windowMaxKeV - plotState.windowMinKeV
            plotState.showRange(keV - span / 2, keV + span / 2)
        }
    }
    val cursor = plotState.cursorKeV
    val hasPrevPeak = CursorSteps.peak(peakEnergies, cursor, forward = false, plotState.windowMinKeV, plotState.windowMaxKeV) != null
    val hasNextPeak = CursorSteps.peak(peakEnergies, cursor, forward = true, plotState.windowMinKeV, plotState.windowMaxKeV) != null
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Row {
                IconButton(onClick = { plotState.zoomBy(0.5, focus) }, enabled = plotState.isZoomed) {
                    Icon(Icons.Rounded.ZoomOut, stringResource(R.string.sp_zoom_out))
                }
                IconButton(onClick = { plotState.zoomBy(2.0, focus) }) { Icon(Icons.Rounded.ZoomIn, stringResource(R.string.sp_zoom_in)) }
            }
            Row {
                IconButton(
                    onClick = { moveTo(CursorSteps.peak(peakEnergies, cursor, false, plotState.windowMinKeV, plotState.windowMaxKeV)) },
                    enabled = hasPrevPeak,
                ) { Icon(Icons.Rounded.KeyboardDoubleArrowLeft, stringResource(R.string.sp_cursor_prev_peak)) }
                IconButton(onClick = { moveTo(CursorSteps.channel(cal, channels, cursor, -1, plotState.windowMinKeV, plotState.windowMaxKeV)) }) {
                    Icon(Icons.Rounded.ChevronLeft, stringResource(R.string.sp_cursor_prev_channel))
                }
                IconButton(onClick = { moveTo(CursorSteps.channel(cal, channels, cursor, 1, plotState.windowMinKeV, plotState.windowMaxKeV)) }) {
                    Icon(Icons.Rounded.ChevronRight, stringResource(R.string.sp_cursor_next_channel))
                }
                IconButton(
                    onClick = { moveTo(CursorSteps.peak(peakEnergies, cursor, true, plotState.windowMinKeV, plotState.windowMaxKeV)) },
                    enabled = hasNextPeak,
                ) { Icon(Icons.Rounded.KeyboardDoubleArrowRight, stringResource(R.string.sp_cursor_next_peak)) }
            }
        }
        val locale = uiLocale()
        val readout = if (cursor == null) {
            stringResource(R.string.sp_cursor_none)
        } else {
            val ch = CursorSteps.nearestChannel(cal, channels, cursor)
            val counts = ch?.let { model.rawCounts[it] }
            if (counts == null) Fmt.decimal(PlotMath.cursorEnergy(cursor), locale) + "\u00A0keV"
            else stringResource(R.string.sp_cursor_readout, Fmt.decimal(PlotMath.cursorEnergy(cursor), locale), ch, countsText(counts))
        }
        Text(
            readout,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp).semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
        )
    }
}

/** Low-count hint, view toggles and marker toggles. */
@Composable
private fun PlotOptions(state: SpectrumUiState, actions: SpectrumActions, colors: SpectrumColors) {
    val sp = state.spectrum ?: return
    val v = state.view
    // Few counts per channel: the raw trace is mostly 0/1/2-count noise. Offer smoothing (never forced).
    if (!v.smooth && sp.data.totalCounts / sp.data.channels < 3.0) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 4.dp).fillMaxWidth(),
        ) {
            Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.sp_low_counts_hint), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
                FtTonalButton(onClick = { actions.onViewChange(v.copy(smooth = true)) }) { Text(stringResource(R.string.sp_smooth)) }
            }
        }
    }
    ViewChips(state, actions, Modifier.padding(horizontal = 12.dp))
    if (!state.uncalibrated) MarkerChips(v, actions, colors, Modifier.padding(horizontal = 12.dp))
}

@Composable
private fun plotDescription(s: SpectrumUiState): String {
    val sp = s.spectrum ?: return stringResource(R.string.sp_plot_cd_none)
    val hint = s.analysis?.hint?.let {
        stringResource(R.string.sp_plot_cd_hint, stringResource(hintTitleRes(it.hint)), stringResource(confidenceRes(it.confidence)))
    } ?: ""
    return stringResource(R.string.sp_plot_cd, countsText(sp.data.totalCounts), Fmt.duration(sp.data.liveTimeS), hint)
}

/** The UI locale, for decimal separators ([Fmt.decimal]). */
@Composable
internal fun uiLocale(): Locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT

/** Count total for text labels ("12,3 k" in cs/sk). */
@Composable
internal fun countsText(v: Double): String = Fmt.decimal(app.fieldtick.spectrum.plot.PlotMath.countsLabel(v), uiLocale())

@Composable
private fun Legend(state: SpectrumUiState, subtracted: Boolean, plotState: SpectrumPlotState, colors: SpectrumColors, actions: SpectrumActions, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LegendItem(colors.trace, solid = true, text = if (subtracted) stringResource(R.string.sp_legend_subtracted, state.spectrum?.label.toString()) else state.spectrum?.label ?: "")
            if (state.background != null && state.view.showBackground && !subtracted) LegendItem(colors.background, solid = true, thin = true, text = state.background.label)
            if (state.compare != null && state.view.showCompare) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LegendItem(colors.compare, solid = true, thin = true, text = state.compare.label)
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.sp_remove_compare),
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(start = 2.dp)
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = actions::onClearCompare)
                            .padding(8.dp),
                    )
                }
            }
        }
        ZoomChip(plotState)
    }
}

@Composable
private fun ZoomChip(plotState: SpectrumPlotState) {
    if (!plotState.isZoomed) return
    val scheme = MaterialTheme.colorScheme
    val cd = stringResource(R.string.sp_reset_zoom)
    Surface(
        onClick = { plotState.resetZoom() },
        shape = CircleShape,
        color = scheme.secondaryContainer,
        contentColor = scheme.onSecondaryContainer,
        modifier = Modifier.semantics { contentDescription = cd },
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(Icons.Rounded.ZoomOutMap, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(Fmt.decimal(String.format(Locale.ROOT, "%.1f×", plotState.zoomFactor), uiLocale()), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun LegendItem(color: Color, solid: Boolean, text: String, thin: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (solid && !thin) {
            Box(Modifier.size(width = 14.dp, height = 10.dp).background(color.copy(alpha = 0.35f), RoundedCornerShape(3.dp))) {
                Box(Modifier.fillMaxWidth().height(2.dp).background(color))
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (solid) Box(Modifier.size(width = 14.dp, height = 2.dp).background(color))
                else repeat(3) { Box(Modifier.size(width = 3.dp, height = 2.dp).background(color)) }
            }
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun ViewChips(state: SpectrumUiState, actions: SpectrumActions, modifier: Modifier) {
    val v = state.view
    val hasBg = state.background != null
    val scroll = rememberScrollState()
    Row(modifier.fillMaxWidth().ftHorizontalEdgeFade(scroll).horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(stringResource(R.string.sp_chip_log), v.yScale == YScale.LOG) { actions.onViewChange(v.copy(yScale = if (v.yScale == YScale.LOG) YScale.LINEAR else YScale.LOG)) }
        // "per keV" and the K/U/Th windows need an energy scale.
        if (!state.uncalibrated) Chip("cps/keV", v.yUnit == YUnit.CPS_PER_KEV) { actions.onViewChange(v.copy(yUnit = if (v.yUnit == YUnit.COUNTS) YUnit.CPS_PER_KEV else YUnit.COUNTS)) }
        Chip(stringResource(R.string.sp_smooth), v.smooth) { actions.onViewChange(v.copy(smooth = !v.smooth)) }
        if (!state.uncalibrated) Chip(stringResource(R.string.sp_chip_peaks), v.showPeaks) { actions.onViewChange(v.copy(showPeaks = !v.showPeaks)) }
        if (!state.uncalibrated) Chip("K·U·Th", v.showRois) { actions.onViewChange(v.copy(showRois = !v.showRois)) }
        Chip(stringResource(R.string.sp_chip_bkg), v.showBackground && hasBg, enabled = hasBg && !(v.subtractBackground && state.subtractionAvailable)) {
            actions.onViewChange(v.copy(showBackground = !v.showBackground))
        }
        Chip(stringResource(R.string.sp_chip_minus_bkg), v.subtractBackground && state.subtractionAvailable, enabled = state.subtractionAvailable) {
            actions.onViewChange(v.copy(subtractBackground = !v.subtractBackground))
        }
        if (state.compare != null) Chip(stringResource(R.string.sp_chip_compare), v.showCompare) { actions.onViewChange(v.copy(showCompare = !v.showCompare)) }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(label, maxLines = 1) },
        shape = RoundedCornerShape(10.dp),
    )
}

@Composable
private fun MarkerChips(v: SpectrumViewOptions, actions: SpectrumActions, colors: SpectrumColors, modifier: Modifier) {
    val scroll = rememberScrollState()
    Row(modifier.fillMaxWidth().ftHorizontalEdgeFade(scroll).horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.sp_lines), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, end = 2.dp))
        for (s in MarkerSeries) {
            val selected = s in v.markers
            val c = colors.series(s)
            val chipCd = stringResource(R.string.sp_lines_cd, seriesShort(s))
            FilterChip(
                selected = selected,
                onClick = { actions.onViewChange(v.copy(markers = if (selected) v.markers - s else v.markers + s)) },
                label = { Text(seriesTiny(s), maxLines = 1) },
                modifier = Modifier.semantics { contentDescription = chipCd },
                leadingIcon = { Box(Modifier.size(10.dp).background(if (selected) c else c.copy(alpha = 0.45f), CircleShape)) },
                shape = RoundedCornerShape(10.dp),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = c.copy(alpha = if (colors.dark) 0.24f else 0.14f),
                    selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selected,
                    selectedBorderColor = c.copy(alpha = 0.6f),
                    selectedBorderWidth = 1.dp,
                ),
            )
        }
    }
}

internal fun seriesTiny(s: Series): String = when (s) {
    Series.U238 -> "U"
    Series.TH232 -> "Th"
    Series.K40 -> "K"
    Series.CS137 -> "Cs"
    Series.AM241 -> "Am"
    Series.U235 -> "U-235"
}

internal fun seriesShort(s: Series): String = when (s) {
    Series.U238 -> "U-238"
    Series.TH232 -> "Th-232"
    Series.K40 -> "K-40"
    Series.CS137 -> "Cs-137"
    Series.AM241 -> "Am-241"
    Series.U235 -> "U-235"
}

// ---------------------------------------------------------------------------------------------------
// Stats & controls
// ---------------------------------------------------------------------------------------------------

/**
 * Elapsed, live time, counts and cps, plus (on an energy axis) the total deposited energy and its rate. All of them
 * describe the whole measured spectrum: gross counts, every channel, whatever the zoom, smoothing or "−bkg" view shows.
 * [gross]: the plot shows the net spectrum, so the energy tile says that it is computed before subtraction.
 */
@Composable
private fun StatsRow(sp: SpectrumSeries, showEnergy: Boolean, gross: Boolean) {
    val d = sp.data
    val real = sp.realTimeS ?: d.liveTimeS
    val cps = if (d.liveTimeS > 0) d.totalCounts / d.liveTimeS else 0.0
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Four tiles need ~ 4 × 88 dp at 1× font; otherwise use a 2 × 2 grid so values never truncate.
        val perRow = if (maxWidth / LocalDensity.current.fontScale >= 352.dp) 4 else 2
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            maxItemsInEachRow = perRow,
        ) {
            StatTile(stringResource(R.string.sp_stat_time), Fmt.clock(real), Modifier.weight(1f))
            StatTile(stringResource(R.string.sp_stat_live), Fmt.clock(d.liveTimeS), Modifier.weight(1f))
            StatTile(stringResource(R.string.sp_stat_counts), countsText(d.totalCounts), Modifier.weight(1f))
            StatTile("cps", Fmt.decimal(Fmt.rate(cps), uiLocale()), Modifier.weight(1f))
            if (showEnergy) EnergyTile(sp, gross, Modifier.fillMaxWidth())
        }
    }
}

/**
 * Total deposited energy (Σ counts × channel energy) and its rate per live second, with an info button: the energy the
 * radiation left in the crystal, not a dose. See [SpectrumEnergy].
 */
@Composable
private fun EnergyTile(sp: SpectrumSeries, gross: Boolean, modifier: Modifier) {
    val energy = remember(sp) { SpectrumEnergy.of(sp.data, sp.realTimeS) } ?: return
    val scheme = MaterialTheme.colorScheme
    val locale = uiLocale()
    val total = DoseFormat.energy(energy.totalKeV, locale).toString()
    val rate = energy.rateKeVPerS?.let { DoseFormat.energyRate(it, locale).toString() } ?: DoseFormat.DASH
    Surface(modifier = modifier, shape = RoundedCornerShape(18.dp), color = scheme.surfaceContainer, border = cardBorder()) {
        Column(Modifier.padding(start = 10.dp, bottom = if (gross) 10.dp else 0.dp)) {
            val pad = Modifier.padding(top = 10.dp, bottom = if (gross) 2.dp else 10.dp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatValue(stringResource(R.string.sp_stat_energy), total, Modifier.weight(1f).then(pad))
                StatValue(stringResource(R.string.sp_stat_energy_rate), rate, Modifier.weight(1f).then(pad))
                FtInfoButton(stringResource(R.string.sp_info_energy_title), stringResource(R.string.sp_info_energy_body))
            }
            // The plot shows the net spectrum, these numbers do not: say so where they are read.
            if (gross) {
                Text(
                    stringResource(R.string.sp_stat_energy_gross_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier = modifier, shape = RoundedCornerShape(18.dp), color = scheme.surfaceContainer, border = cardBorder()) {
        StatValue(label, value, Modifier.padding(horizontal = 10.dp, vertical = 10.dp))
    }
}

/** A tile's label over its value, read as one item by TalkBack. */
@Composable
private fun StatValue(label: String, value: String, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            value,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ControlsCard(state: SpectrumUiState, actions: SpectrumActions, onReset: () -> Unit, onSave: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = scheme.surfaceContainer, border = cardBorder()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (state.isSnapshot) {
                // A saved snapshot: nothing to refresh, reset or save from the detector — export / share only.
                ExportButton(enabled = !state.busy, onExport = actions::onExport, modifier = Modifier.fillMaxWidth())
                return@Column
            }
            SectionLabel(stringResource(R.string.sp_source))
            ConnectedToggleRow(
                options = listOf(stringResource(R.string.sp_source_accumulated), stringResource(R.string.sp_source_since_reset)),
                selected = if (state.source == SpectrumSource.ACCUMULATED) 0 else 1,
                onSelect = { actions.onSourceChange(if (it == 0) SpectrumSource.ACCUMULATED else SpectrumSource.SINCE_RESET) },
            )
            SectionLabel(stringResource(R.string.sp_auto_refresh))
            ConnectedToggleRow(
                options = SpectrumUiState.AutoRefreshChoices.map { "$it s" },
                selected = SpectrumUiState.AutoRefreshChoices.indexOf(state.autoRefreshS),
                onSelect = { actions.onAutoRefreshChange(SpectrumUiState.AutoRefreshChoices[it]) },
            )
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (LocalDensity.current.fontScale > 1.15f) 1 else 2) {
                Button(onClick = onSave, enabled = !state.busy, modifier = Modifier.weight(1.4f), contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                    Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.sp_save_snapshot), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                ExportButton(enabled = !state.busy, onExport = actions::onExport, modifier = Modifier.weight(1f))
            }
            OutlinedButton(
                onClick = onReset,
                enabled = !state.busy && state.live,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.error),
                border = androidx.compose.foundation.BorderStroke(1.dp, if (state.live) scheme.error.copy(alpha = 0.6f) else scheme.outlineVariant),
            ) {
                Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.sp_reset_on_detector))
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Expressive connected button group with single selection. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ConnectedToggleRow(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    // At large font scales the labels would be clipped in one row: stack the options, each with its full label.
    if (LocalDensity.current.fontScale >= 1.5f) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            options.forEachIndexed { i, label ->
                ToggleButton(
                    checked = i == selected,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    onCheckedChange = { onSelect(i) },
                    modifier = Modifier.fillMaxWidth().semantics { role = Role.RadioButton },
                    colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                ) {
                    Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        options.forEachIndexed { i, label ->
            ToggleButton(
                checked = i == selected,
                contentPadding = PaddingValues(horizontal = 8.dp),
                onCheckedChange = { onSelect(i) },
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                shapes = connectedToggleButtonShapes(index = i, count = options.size, selectedIndex = selected),
            ) {
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ExportButton(enabled: Boolean, onExport: (SpectrumExportFormat) -> Unit, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        FilledTonalButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.fillMaxWidth(), contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
            Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.sp_export), maxLines = 1)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(16.dp)) {
            for (f in SpectrumExportFormat.entries) {
                DropdownMenuItem(
                    text = { Text(f.label) },
                    trailingIcon = { Text(".${f.extension}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = { open = false; onExport(f) },
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------------
// Dialogs & empty state
// ---------------------------------------------------------------------------------------------------

@Composable
internal fun ResetDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    FtAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.RestartAlt, contentDescription = null) },
        title = { Text(stringResource(R.string.sp_reset_title)) },
        text = { Text(stringResource(R.string.sp_reset_body)) },
        confirmButton = {
            FtDialogConfirmButton(onClick = onConfirm, destructive = true) { Text(stringResource(R.string.sp_reset)) }
        },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.sp_cancel)) } },
    )
}

@Composable
internal fun SaveSnapshotDialog(defaultName: String, onDismiss: () -> Unit, onSave: (String, Boolean) -> Unit) {
    var name by rememberSaveable { mutableStateOf(defaultName) }
    var asBg by rememberSaveable { mutableStateOf(false) }
    FtAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.BookmarkAdd, contentDescription = null) },
        title = { Text(stringResource(R.string.sp_save_snapshot)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.sp_name)) },
                    placeholder = { Text(stringResource(R.string.sp_save_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Checkbox(checked = asBg, onCheckedChange = { asBg = it })
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.sp_use_as_background), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.sp_background_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = { FtDialogConfirmButton(onClick = { onSave(name.trim(), asBg) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.sp_save)) } },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.sp_cancel)) } },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun EmptySpectrum(state: SpectrumUiState, actions: SpectrumActions, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(120.dp).background(scheme.primaryContainer, MaterialShapes.Cookie12Sided.toShape()),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(52.dp))
        }
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.sp_empty_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(
                when {
                    state.isSnapshot -> R.string.sp_empty_snapshot
                    state.live -> R.string.sp_empty_reading
                    else -> R.string.sp_empty_body
                },
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        FilledTonalButton(onClick = actions::onOpenSnapshots) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.sp_open_saved))
        }
    }
}

/** Sunlight mode: cards get a solid outline, since tonal surface steps vanish in bright light. */
internal val LocalHighContrast = staticCompositionLocalOf { false }

@Composable
internal fun cardBorder(): BorderStroke? =
    if (LocalHighContrast.current) BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline) else null
