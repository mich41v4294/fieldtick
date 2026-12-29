@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package app.fieldtick.importer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtOnContainerButton
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.importer.DetectorSettingsAction
import app.fieldtick.importer.ImportErrorCode
import app.fieldtick.importer.ImportHubUiState
import app.fieldtick.importer.ImportItemStatus
import app.fieldtick.importer.ImportKind
import app.fieldtick.importer.ImportOptions
import app.fieldtick.importer.ImportPreview
import app.fieldtick.importer.ImportQueueItem
import app.fieldtick.importer.ImportSizeCaps
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.R
import app.fieldtick.importer.TripImportMode
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Material 3 Expressive Import Hub screen / modal content. */
@Composable
fun ImportHubScreen(
    state: ImportHubUiState,
    onUpdateOptions: (itemId: String, transform: (ImportOptions) -> ImportOptions) -> Unit,
    onImportAll: () -> Unit,
    onOpenTarget: (OpenTarget) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    /** Offers "Report this file problem" on failed files (format name, error code name); never file content. Null hides it. */
    onReportProblem: ((format: String, error: String) -> Unit)? = null,
) {
    val glove = LocalGloveMode.current
    val buttonMinHeight = if (glove) 64.dp else 52.dp

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.imp_title))
                        val subtitle = when {
                            state.isInspecting -> stringResource(R.string.imp_state_inspecting)
                            state.isImporting -> stringResource(R.string.imp_state_importing)
                            state.onlyStagedBackups -> stringResource(R.string.imp_state_summary_backup_staged)
                            state.finished && state.failedCount > 0 ->
                                stringResource(R.string.imp_state_summary_done_failed, state.doneCount, state.failedCount)
                            state.finished -> stringResource(R.string.imp_state_summary_done, state.doneCount)
                            state.items.size > 1 -> stringResource(R.string.imp_subtitle_multiple, state.items.size)
                            else -> stringResource(R.string.imp_subtitle_single)
                        }
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(if (state.finished) R.string.imp_action_done else R.string.imp_action_cancel))
                    }
                },
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 3.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    if (state.isInspecting || state.isImporting) {
                        val p = state.progressFraction
                        if (p == null) {
                            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                        } else {
                            LinearWavyProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (state.finished) {
                            Button(
                                onClick = onCancel,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = buttonMinHeight),
                            ) {
                                Text(stringResource(R.string.imp_action_done))
                            }
                        } else {
                            OutlinedButton(
                                onClick = onCancel,
                                enabled = !state.isImporting,
                                modifier = Modifier.weight(1f).heightIn(min = buttonMinHeight),
                            ) {
                                Text(stringResource(R.string.imp_action_cancel))
                            }
                            val label = if (state.readyCount > 1) {
                                stringResource(R.string.imp_action_import_count, state.readyCount)
                            } else {
                                stringResource(R.string.imp_action_import)
                            }
                            Button(
                                onClick = onImportAll,
                                enabled = state.hasActionableItems,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.weight(1.4f).heightIn(min = buttonMinHeight),
                            ) {
                                Text(label)
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        if (state.items.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.imp_state_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.skippedOverLimit > 0) {
                    item(key = "share-limit") {
                        WarningBanner(stringResource(R.string.imp_share_limit, ImportSizeCaps.MAX_FILES_PER_SHARE, state.skippedOverLimit))
                    }
                }
                items(state.items, key = { it.id }) { item ->
                    ImportItemCard(
                        item = item,
                        glove = glove,
                        onUpdateOptions = { t -> onUpdateOptions(item.id, t) },
                        onOpenTarget = onOpenTarget,
                        onReportProblem = onReportProblem,
                    )
                }
            }
        }
    }
}

@Composable
private fun ImportItemCard(
    item: ImportQueueItem,
    glove: Boolean,
    onUpdateOptions: ((ImportOptions) -> ImportOptions) -> Unit,
    onOpenTarget: (OpenTarget) -> Unit,
    onReportProblem: ((format: String, error: String) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val kind = item.kind.takeIf { it != ImportKind.UNKNOWN } ?: item.preview?.kind ?: ImportKind.UNKNOWN
    val failed = item.status as? ImportItemStatus.Failed
    val done = item.status as? ImportItemStatus.Done
    val container = when {
        failed != null -> cs.errorContainer
        done != null -> cs.primaryContainer
        else -> cs.surfaceContainerLow
    }
    val content = when {
        failed != null -> cs.onErrorContainer
        done != null -> cs.onPrimaryContainer
        else -> cs.onSurface
    }

    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val badgeIcon = when {
                    failed?.securityViolation == true -> Icons.Rounded.Security
                    failed != null -> Icons.Rounded.Error
                    done != null -> Icons.Rounded.CheckCircle
                    else -> kind.icon()
                }
                val badgeBg = when {
                    failed != null -> cs.error
                    done != null -> cs.primary
                    else -> cs.secondaryContainer
                }
                val badgeFg = when {
                    failed != null -> cs.onError
                    done != null -> cs.onPrimary
                    else -> cs.onSecondaryContainer
                }
                Surface(
                    shape = MaterialShapes.Cookie4Sided.toShape(),
                    color = badgeBg,
                    contentColor = badgeFg,
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(badgeIcon, contentDescription = null, modifier = Modifier.size(22.dp))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    val headerText = if (failed?.securityViolation == true) {
                        stringResource(R.string.imp_error_security)
                    } else if (failed?.errorCode == ImportErrorCode.READ_FAILED) {
                        stringResource(R.string.imp_kind_unreadable)
                    } else {
                        stringResource(kind.labelRes())
                    }
                    Text(
                        headerText,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val nameLine = item.displayName +
                        (item.staged?.let { " · ${formatBytes(it.sizeBytes, LocalLocale.current.platformLocale)}" } ?: "")
                    if (nameLine.isNotBlank()) {
                        Text(
                            nameLine,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            when (val status = item.status) {
                ImportItemStatus.Inspecting -> {
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                }
                ImportItemStatus.Importing -> {
                    Text(stringResource(R.string.imp_state_importing), style = MaterialTheme.typography.bodyMedium)
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                }
                is ImportItemStatus.Failed -> {
                    val header = when {
                        status.securityViolation -> null
                        status.errorCode == ImportErrorCode.TOO_LARGE -> stringResource(R.string.imp_error_too_large)
                        status.errorCode == ImportErrorCode.UNSUPPORTED_FORMAT -> stringResource(R.string.imp_error_unsupported)
                        else -> null
                    }
                    if (header != null) {
                        Text(header, style = MaterialTheme.typography.labelLarge)
                    }
                    val detail = when (status.errorCode) {
                        ImportErrorCode.XML_ENTITY_FORBIDDEN -> stringResource(R.string.imp_error_xml_entity)
                        ImportErrorCode.UNSAFE_ZIP_PATH -> stringResource(R.string.imp_error_zip_slip)
                        ImportErrorCode.ZIP_BOMB -> stringResource(R.string.imp_error_zip_bomb)
                        ImportErrorCode.OUT_OF_MEMORY -> stringResource(R.string.imp_error_out_of_memory)
                        ImportErrorCode.READ_FAILED -> stringResource(R.string.imp_error_read_failed)
                        else -> status.reason
                    }
                    Text(detail, style = MaterialTheme.typography.bodyMedium)
                    if (status.errorCode == ImportErrorCode.READ_FAILED && status.reason.isNotBlank()) {
                        Text(
                            stringResource(R.string.imp_error_technical_detail, status.reason),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // Light-touch: a problem with the file (not a refused unsafe file) can be reported with its format and error class only.
                    if (onReportProblem != null && !status.securityViolation) {
                        FtOnContainerButton(
                            onClick = { onReportProblem(kind.name, status.errorCode?.name ?: "UNKNOWN") },
                            container = container,
                            onContainer = content,
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text(stringResource(R.string.imp_action_report_file))
                        }
                    }
                }
                is ImportItemStatus.Done -> {
                    Text(status.result.message, style = MaterialTheme.typography.bodyMedium)
                    val target = status.result.openTarget
                    if (target != null) {
                        val actionLabel = when (target) {
                            OpenTarget.BackupSettings -> stringResource(R.string.imp_action_review_backup)
                            is OpenTarget.DetectorPreview -> stringResource(R.string.imp_action_open_preview)
                            else -> stringResource(R.string.imp_action_open)
                        }
                        FtOnContainerButton(
                            onClick = { onOpenTarget(target) },
                            container = container,
                            onContainer = content,
                            modifier = Modifier.align(Alignment.End).heightIn(min = if (glove) 56.dp else 48.dp),
                        ) {
                            Text(actionLabel)
                        }
                    }
                }
                ImportItemStatus.Ready -> {
                    item.preview?.let { preview ->
                        PreviewContent(preview, item.options, onUpdateOptions)
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewContent(
    preview: ImportPreview,
    options: ImportOptions,
    onUpdateOptions: ((ImportOptions) -> ImportOptions) -> Unit,
) {
    when (preview) {
        is ImportPreview.Backup -> BackupPreview(preview)
        is ImportPreview.DetectorSettings -> DetectorSettingsPreview(preview, options, onUpdateOptions)
        is ImportPreview.Track -> TrackPreview(preview, options, onUpdateOptions)
        is ImportPreview.Gpx -> GpxPreview(preview, options, onUpdateOptions)
        is ImportPreview.Spectrum -> SpectrumPreview(preview, options, onUpdateOptions)
        is ImportPreview.Image -> ImagePreview(preview, options, onUpdateOptions)
        is ImportPreview.AppSettings -> AppSettingsPreview(preview, options, onUpdateOptions)
        is ImportPreview.DetectorConfig -> DetectorConfigPreview(preview)
        is ImportPreview.Trip -> TripPreview(preview, options, onUpdateOptions)
    }
}

@Composable
private fun BackupPreview(p: ImportPreview.Backup) {
    val m = p.manifest
    Text(
        stringResource(R.string.imp_backup_counts, m.sessions, m.finds, m.spectra, m.photos),
        style = MaterialTheme.typography.bodyMedium,
    )
    Text(
        listOfNotNull(
            stringResource(R.string.imp_backup_db_version, m.dbVersion),
            m.createdAt.takeIf { it > 0L }?.let(::formatDate),
        ).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    WarningBanner(stringResource(R.string.imp_backup_safety_note))
}

@Composable
private fun DetectorSettingsPreview(
    p: ImportPreview.DetectorSettings,
    options: ImportOptions,
    onUpdateOptions: ((ImportOptions) -> ImportOptions) -> Unit,
) {
    Text(p.title, style = MaterialTheme.typography.titleSmall)
    Text(
        stringResource(R.string.imp_det_settings_values, p.snapshot.values.size) +
            (p.snapshot.takenAtWallMs.takeIf { it > 0L }?.let { " · ${formatDate(it)}" } ?: ""),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (p.hasCalibration) {
        Text(stringResource(R.string.imp_det_settings_has_cal), style = MaterialTheme.typography.bodySmall)
    }
    if (p.isAnonymous) {
        WarningBanner(stringResource(R.string.imp_det_settings_anonymous))
    }
    if (!p.detectorConnected && options.detectorSettingsAction == DetectorSettingsAction.OPEN_PREVIEW) {
        Text(
            stringResource(R.string.imp_det_settings_disconnected),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    RadioRow(
        label = stringResource(R.string.imp_det_settings_action_preview),
        selected = options.detectorSettingsAction == DetectorSettingsAction.OPEN_PREVIEW,
        onClick = { onUpdateOptions { it.copy(detectorSettingsAction = DetectorSettingsAction.OPEN_PREVIEW) } },
    )
    RadioRow(
        label = stringResource(R.string.imp_det_settings_action_save),
        selected = options.detectorSettingsAction == DetectorSettingsAction.SAVE_SNAPSHOT,
        onClick = { onUpdateOptions { it.copy(detectorSettingsAction = DetectorSettingsAction.SAVE_SNAPSHOT) } },
    )
}

@Composable
private fun TrackPreview(
    p: ImportPreview.Track,
    options: ImportOptions,
    onUpdateOptions: ((ImportOptions) -> ImportOptions) -> Unit,
) {
    Text(p.trackName.ifBlank { p.title }, style = MaterialTheme.typography.titleSmall)
    val meta = listOfNotNull(
        p.formatLabel,
        p.deviceModel,
        p.deviceSerial,
    ).joinToString(" · ")
    Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(
        buildString {
            append(stringResource(R.string.imp_track_points, p.pointCount))
            if (p.skippedRows > 0) {
                append(" · ")
                append(stringResource(R.string.imp_track_skipped, p.skippedRows))
            }
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    if (p.maxDoseRateMicroSvH > 0.0) {
        val locale = LocalLocale.current.platformLocale
        Text(
            stringResource(R.string.imp_track_peak, "%.2f".format(locale, p.maxDoseRateMicroSvH)),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    p.warning?.let { WarningBanner(it) }
    if (p.duplicateSessionId != null) {
        WarningBanner(stringResource(R.string.imp_track_duplicate_warning, p.duplicateSessionId))
        SwitchOptionRow(
            label = stringResource(R.string.imp_track_import_anyway),
            checked = options.allowDuplicateTrack,
            onCheckedChange = { v -> onUpdateOptions { it.copy(allowDuplicateTrack = v) } },
        )
    }
}

@Composable
private fun TripPreview(
    p: ImportPreview.Trip,
    options: ImportOptions,
    onUpdateOptions: ((ImportOptions) -> ImportOptions) -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val day = remember(locale) { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, locale) }
    Text(p.tripTitle.ifBlank { p.title }, style = MaterialTheme.typography.titleSmall)
    if (p.author.isNotBlank()) {
        Text(
            stringResource(R.string.imp_trip_from, p.author),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text(
        stringResource(R.string.imp_trip_counts, p.sessionCount, p.findCount, p.photoCount, p.spectrumCount),
        style = MaterialTheme.typography.bodyMedium,
    )
    val start = p.startMs
    val end = p.endMs
    if (start != null && end != null) {
        val a = day.format(java.util.Date(start))
        val b = day.format(java.util.Date(end))
        Text(
            if (a == b) a else stringResource(R.string.imp_trip_dates, a, b),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text(
        stringResource(R.string.imp_trip_new, p.newSessionCount, p.newFindCount),
        style = MaterialTheme.typography.bodySmall,
    )
    if (p.roundedToM > 0) {
        Text(
            stringResource(R.string.imp_trip_rounded, p.roundedToM),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    p.warning?.let { WarningBanner(it) }
    RadioRow(
        label = stringResource(R.string.imp_trip_mode_merge),
        selected = options.tripMode == TripImportMode.MERGE,
        onClick = { onUpdateOptions { it.copy(tripMode = TripImportMode.MERGE) } },
    )
    RadioRow(
        label = stringResource(R.string.imp_trip_mode_layer),
        selected = options.tripMode == TripImportMode.LAYER_ONLY,
        onClick = { onUpdateOptions { it.copy(tripMode = TripImportMode.LAYER_ONLY) } },
    )
    if (options.tripMode == TripImportMode.MERGE && p.photoCount > 0) {
        SwitchOptionRow(
            label = stringResource(R.string.imp_trip_photos),
            checked = options.tripIncludePhotos,
            onCheckedChange = { v -> onUpdateOptions { it.copy(tripIncludePhotos = v) } },
        )
    }
    if (options.tripMode == TripImportMode.MERGE && p.voiceNoteCount > 0) {
        SwitchOptionRow(
            label = stringResource(R.string.imp_trip_voice, p.voiceNoteCount),
            checked = options.tripIncludeVoiceNotes,
            onCheckedChange = { v -> onUpdateOptions { it.copy(tripIncludeVoiceNotes = v) } },
        )
    }
    if (options.tripMode == TripImportMode.MERGE && p.areaCount > 0) {
        SwitchOptionRow(
            label = stringResource(R.string.imp_trip_areas, p.areaCount),
            checked = options.tripIncludeAreas,
            onCheckedChange = { v -> onUpdateOptions { it.copy(tripIncludeAreas = v) } },
        )
    }
}

@Composable
private fun GpxPreview(
    p: ImportPreview.Gpx,
    options: ImportOptions,
    onUpdateOptions: ((ImportOptions) -> ImportOptions) -> Unit,
) {
    val layer = p.layer
    Text(stringResource(R.string.imp_gpx_layer_name, layer.name.ifBlank { p.title }), style = MaterialTheme.typography.titleSmall)
    Text(
        stringResource(if (p.hasOsmAndExtensions) R.string.imp_gpx_format_osmand else R.string.imp_gpx_format),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        stringResource(
            R.string.imp_gpx_counts,
            // polygonCount also holds the closed outlines found in track segments; areaCount alone would read "Areas: 0"
            // right above "areas detected: 1".
            p.waypointCount, p.routeCount, p.trackCount, maxOf(p.areaCount, p.polygonCount),
        ),
        style = MaterialTheme.typography.bodyMedium,
    )
    Text(
        stringResource(R.string.imp_gpx_points_total, p.pointCount),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (p.segmentCount > 0) {
        Text(
            stringResource(R.string.imp_gpx_segments, p.segmentCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (layer.description.isNotBlank()) {
        Text(
            layer.description,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (p.errorCount > 0) {
        WarningBanner(stringResource(R.string.imp_gpx_errors, p.errorCount))
    }
    if (layer.unsupportedFeatures.isNotEmpty()) {
        WarningBanner(stringResource(R.string.imp_gpx_unsupported, layer.unsupportedFeatures.joinToString(", ")))
    }
    if (p.polygonCount > 0) {
        Text(
            stringResource(R.string.imp_gpx_areas_found, p.polygonCount, p.lineSegmentCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SwitchOptionRow(
            label = stringResource(R.string.imp_gpx_import_areas),
            checked = options.importMapAreas,
            onCheckedChange = { v -> onUpdateOptions { it.copy(importMapAreas = v) } },
        )
        if (p.nothingLeft(options.importMapAreas)) WarningBanner(stringResource(R.string.imp_gpx_only_areas))
    }
    if (p.duplicateLayerId != null) {
        WarningBanner(stringResource(R.string.imp_gpx_duplicate_warning, p.duplicateLayerId))
        SwitchOptionRow(
            label = stringResource(R.string.imp_gpx_import_anyway),
            checked = options.allowDuplicateMapLayer,
            onCheckedChange = { v -> onUpdateOptions { it.copy(allowDuplicateMapLayer = v) } },
        )
    }
}

@Composable
private fun SpectrumPreview(
    p: ImportPreview.Spectrum,
    options: ImportOptions,
    onUpdateOptions: ((ImportOptions) -> ImportOptions) -> Unit,
) {
    Text(p.spectrumName, style = MaterialTheme.typography.titleSmall)
    Text(
        listOfNotNull(p.formatLabel, p.model, p.serial).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val locale = LocalLocale.current.platformLocale
    Text(
        stringResource(R.string.imp_spec_channels, p.channels, "%,d".format(locale, p.totalCounts)),
        style = MaterialTheme.typography.bodyMedium,
    )
    Text(
        stringResource(R.string.imp_spec_time, "%.0f".format(locale, p.realTimeS)),
        style = MaterialTheme.typography.bodySmall,
    )
    if (p.energyMinKeV != null && p.energyMaxKeV != null) {
        Text(
            stringResource(R.string.imp_spec_energy, "%.0f".format(locale, p.energyMinKeV), "%.0f".format(locale, p.energyMaxKeV)),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (p.backgroundOnly) {
        Text(stringResource(R.string.imp_spec_bg_only), style = MaterialTheme.typography.labelLarge)
    } else if (p.hasBackground) {
        Text(stringResource(R.string.imp_spec_with_bg), style = MaterialTheme.typography.labelLarge)
        SwitchOptionRow(
            label = stringResource(R.string.imp_spec_opt_import_bg),
            checked = options.importSpectrumBackground,
            onCheckedChange = { v -> onUpdateOptions { it.copy(importSpectrumBackground = v) } },
        )
    } else if (p.spectrumCount == 1) {
        SwitchOptionRow(
            label = stringResource(R.string.imp_spec_opt_mark_bg),
            checked = options.markSpectrumAsBackground,
            onCheckedChange = { v -> onUpdateOptions { it.copy(markSpectrumAsBackground = v) } },
        )
    }
}

@Composable
private fun ImagePreview(
    p: ImportPreview.Image,
    options: ImportOptions,
    onUpdateOptions: ((ImportOptions) -> ImportOptions) -> Unit,
) {
    if (p.widthPx > 0 && p.heightPx > 0) {
        Text(
            stringResource(R.string.imp_img_dimensions, p.widthPx, p.heightPx) + " · " + p.mimeType,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text(
        if (p.exifLat != null && p.exifLon != null) {
            stringResource(R.string.imp_img_gps, p.exifLat, p.exifLon)
        } else {
            stringResource(R.string.imp_img_no_gps)
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    SwitchOptionRow(
        label = stringResource(R.string.imp_img_opt_strip_exif),
        checked = options.stripImageExif,
        onCheckedChange = { v -> onUpdateOptions { it.copy(stripImageExif = v) } },
    )
    HorizontalDivider()
    RadioRow(
        label = stringResource(R.string.imp_img_opt_new_find),
        selected = options.targetFindId == null,
        onClick = { onUpdateOptions { it.copy(targetFindId = null) } },
    )
    if (options.targetFindId == null) {
        OutlinedTextField(
            value = options.newFindName,
            onValueChange = { v -> onUpdateOptions { it.copy(newFindName = v) } },
            label = { Text(stringResource(R.string.imp_img_opt_new_find_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (p.existingFinds.isNotEmpty()) {
        Text(
            stringResource(R.string.imp_img_opt_existing_find),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(top = 4.dp),
        )
        p.existingFinds.take(6).forEach { find ->
            RadioRow(
                label = find.name.ifBlank { "#${find.id}" },
                selected = options.targetFindId == find.id,
                onClick = { onUpdateOptions { it.copy(targetFindId = find.id) } },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppSettingsPreview(
    p: ImportPreview.AppSettings,
    options: ImportOptions,
    onUpdateOptions: ((ImportOptions) -> ImportOptions) -> Unit,
) {
    Text(
        if (p.diffs.isEmpty()) stringResource(R.string.imp_app_settings_no_changes)
        else stringResource(R.string.imp_app_settings_changes, p.diffs.size),
        style = MaterialTheme.typography.titleSmall,
    )
    if (p.ignoredKeys.isNotEmpty()) {
        WarningBanner(stringResource(R.string.imp_app_settings_ignored, p.ignoredKeys.size))
    }
    if (p.sectionsPresent.isNotEmpty()) {
        Text(stringResource(R.string.imp_app_settings_sections), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            p.sectionsPresent.sorted().forEach { section ->
                val selected = section in options.selectedAppSettingsSections
                FilterChip(
                    selected = selected,
                    onClick = {
                        onUpdateOptions { o ->
                            val next = if (selected) o.selectedAppSettingsSections - section
                            else o.selectedAppSettingsSections + section
                            o.copy(selectedAppSettingsSections = next)
                        }
                    },
                    label = { Text(stringResource(sectionLabelRes(section))) },
                )
            }
        }
    }
    p.diffs.take(8).forEach { d ->
        Text(
            "${d.section}.${d.key}: ${d.before} → ${d.after}",
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DetectorConfigPreview(p: ImportPreview.DetectorConfig) {
    Text(p.envelope.displayName, style = MaterialTheme.typography.titleSmall)
    Text(
        stringResource(R.string.imp_det_cfg_driver, p.envelope.driverId, p.envelope.version),
        style = MaterialTheme.typography.bodyMedium,
    )
    Text(
        stringResource(R.string.imp_det_cfg_keys, p.configKeyCount),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (!p.pluginRegistered) {
        WarningBanner(stringResource(R.string.imp_det_cfg_no_plugin))
    } else if (!p.validation.valid) {
        WarningBanner(p.validation.errors.joinToString("\n").ifBlank { stringResource(R.string.imp_det_cfg_invalid) })
    }
}

@Composable
private fun WarningBanner(text: String) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Rounded.Warning, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SwitchOptionRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    // The whole row is the switch: 48 dp target and one TalkBack node ("label, switch, on").
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
    }
}

private fun ImportKind.icon(): ImageVector = when (this) {
    ImportKind.BACKUP_ZIP -> Icons.Rounded.Backup
    ImportKind.DETECTOR_SETTINGS -> Icons.Rounded.Tune
    ImportKind.TRACK -> Icons.Rounded.Route
    ImportKind.GPX -> Icons.Rounded.Route
    ImportKind.SPECTRUM -> Icons.Rounded.Equalizer
    ImportKind.IMAGE -> Icons.Rounded.Image
    ImportKind.APP_SETTINGS -> Icons.Rounded.Settings
    ImportKind.DETECTOR_CONFIG -> Icons.Rounded.Memory
    ImportKind.TRIP -> Icons.Rounded.Share
    ImportKind.UNKNOWN -> Icons.Rounded.ErrorOutline // a file kind, not an error state
}

private fun ImportKind.labelRes(): Int = when (this) {
    ImportKind.BACKUP_ZIP -> R.string.imp_kind_backup
    ImportKind.DETECTOR_SETTINGS -> R.string.imp_kind_detector_settings
    ImportKind.TRACK -> R.string.imp_kind_track
    ImportKind.GPX -> R.string.imp_kind_gpx
    ImportKind.SPECTRUM -> R.string.imp_kind_spectrum
    ImportKind.IMAGE -> R.string.imp_kind_image
    ImportKind.APP_SETTINGS -> R.string.imp_kind_app_settings
    ImportKind.DETECTOR_CONFIG -> R.string.imp_kind_detector_config
    ImportKind.TRIP -> R.string.imp_kind_trip
    ImportKind.UNKNOWN -> R.string.imp_kind_unknown
}

private fun sectionLabelRes(section: String): Int = when (section) {
    "alarm" -> R.string.imp_section_alarm
    "audio" -> R.string.imp_section_audio
    "display" -> R.string.imp_section_display
    "watch" -> R.string.imp_section_watch
    "map" -> R.string.imp_section_map
    "sharing" -> R.string.imp_section_sharing
    else -> R.string.imp_kind_app_settings
}

private fun formatBytes(bytes: Long, locale: Locale): String = when {
    bytes >= 1024L * 1024L -> "%.1f\u00A0MB".format(locale, bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.0f\u00A0kB".format(locale, bytes / 1024.0)
    else -> "$bytes\u00A0B"
}

private fun formatDate(wallMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(wallMs))
