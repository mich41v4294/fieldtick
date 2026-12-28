package app.fieldtick.sessions.ui

import app.fieldtick.model.SharingConfig
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.produceState
import app.fieldtick.signal.spectrum.MainChain
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import app.fieldtick.qr.label.PaperSize
import app.fieldtick.sessions.model.BrotherBatchOptions
import androidx.compose.ui.unit.dp
import app.fieldtick.brother.BrotherMedia
import app.fieldtick.brother.BrotherMedias
import app.fieldtick.brother.LinkKind
import app.fieldtick.export.CoordinateBlur
import app.fieldtick.qr.label.BrotherLabelRenderer
import app.fieldtick.qr.label.LabelContent
import app.fieldtick.qr.label.LabelFields
import app.fieldtick.qr.label.LabelFormat
import app.fieldtick.qr.label.LabelLayout
import app.fieldtick.qr.label.LabelOutput
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.BrotherJobUi
import app.fieldtick.sessions.model.BrotherPrinterUi
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.LabelOutputKind
import app.fieldtick.sessions.model.LabelPrintPort
import app.fieldtick.sessions.model.LabelRequest
import app.fieldtick.sessions.model.NoLabelPrint
import app.fieldtick.sessions.model.PrinterReadiness
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.fieldtick.designsystem.FtTonalButton

/** Longest note a label carries; a label has room for a short remark, not a story. */
private const val MAX_NOTE_CHARS = 140

/** Most copies of one label. */
private const val MAX_COPIES = 10

/** Brother printing and the remembered label choices; provided by the app (null in previews and tests). */
val LocalLabelPrint = staticCompositionLocalOf<LabelPrintPort?> { null }

/**
 * The text of each find's label, formatted for the current language, unit and time zone. A detail that is not selected
 * in [fields] (or that the find does not have) is left blank, which is how both the PDF and the Brother renderers know
 * to skip it. Coordinates are rounded to the user's sharing blur: labels travel with the sample.
 */
@Composable
internal fun rememberLabelContent(
    finds: List<FindItem>,
    display: SessionsDisplay,
    fields: LabelFields = LabelFields.DEFAULT,
    /** Analysis of each find's own spectrum (by find id), for finds without a rock measurement that carries a hint. */
    spectrumChains: Map<Long, MainChain> = emptyMap(),
): List<LabelContent> {
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val res = LocalContext.current.resources
    val titles = finds.map { findTitle(it) }
    return remember(finds, display.doseUnit, display.observerName, display.defaultBlurMeters, locale, zone, titles, fields, spectrumChains) {
        finds.mapIndexedNotNull { i, f ->
            if (!LabelContent.canLabel(f.uuid)) return@mapIndexedNotNull null
            val hint = if (fields.chain) BrotherTexts.chainText(res, labelChain(f, spectrumChains)) else null
            LabelContent(
                uuid = f.uuid.trim().lowercase(),
                name = if (fields.name) titles[i] else "",
                // An unnamed find is titled "Find <date>": then the date line would only repeat it, so show just the time.
                dateText = if (!fields.time) "" else if (f.name.isBlank()) SessionFormat.time(f.wallMs, locale, zone) else SessionFormat.dateTime(f.wallMs, locale, zone),
                doseText = if (fields.dose && f.hasReading) SessionFormat.doseRateWithUnit(f.headlineDoseRate, locale, display.doseUnit) else "",
                note = if (fields.note) f.note.trim().replace(Regex("\\s+"), " ").take(MAX_NOTE_CHARS) else "",
                person = if (fields.person) (f.observer?.takeIf { it.isNotBlank() } ?: display.observerName).trim() else "",
                locationText = if (fields.location && f.hasLocation) locationText(f, display.defaultBlurMeters) else "",
                chainText = hint.orEmpty(),
                showId = fields.id,
            )
        }
    }
}

/**
 * The chain a label names: the rock measurement's stored hint when it has one, else the analysis of the find's own
 * spectrum (finds with a spectrum but no rock measurement are labelled too).
 */
internal fun labelChain(f: FindItem, spectrumChains: Map<Long, MainChain>): MainChain? =
    f.rock?.let { MainChain.fromStored(it.isotopeHint, it.hintConfidence) } ?: spectrumChains[f.id]

/** [labels] with every place text rounded to the minimum publish blur (the user declined to share the exact location). */
internal fun labelsRoundedForPublish(labels: List<LabelContent>, finds: List<FindItem>): List<LabelContent> {
    val byUuid = finds.associateBy { it.uuid.trim().lowercase() }
    return labels.map { l ->
        val f = byUuid[l.uuid]
        if (f == null || l.locationText.isBlank()) l else l.copy(locationText = locationText(f, SharingConfig.MIN_PUBLISH_BLUR_M))
    }
}

private fun locationText(f: FindItem, blurMeters: Int): String {
    var lat = f.lat ?: return ""
    var lon = f.lon ?: return ""
    var decimals = 5
    if (blurMeters > 0) {
        val b = CoordinateBlur.blur(lat, lon, blurMeters)
        lat = b.lat; lon = b.lon
        decimals = if (blurMeters >= 1000) 2 else 3
    }
    return SessionFormat.latLon(lat, lon, decimals)
}

/**
 * "Make labels": pick what the label shows and where it goes. With a Brother printer set up the label goes straight to
 * it (Wi-Fi or Bluetooth) on the stock that is loaded; otherwise (or on request) it is a PDF, an image or the Android
 * print dialog. The preview is the exact bitmap that is printed. The QR code holds only the find's ID (see
 * [FindLink][app.fieldtick.qr.FindLink]); the sheet says so out loud, and warns when the location is chosen: labels
 * travel with the samples.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LabelSheet(
    finds: List<FindItem>,
    display: SessionsDisplay,
    onRequest: (LabelRequest) -> Unit,
    onDismiss: () -> Unit,
    /** Analyses the spectrum of a find (by spectrum id) for the "radiation chain" line; null = rock hints only. */
    chainFor: (suspend (Long) -> MainChain?)? = null,
) {
    val port = LocalLabelPrint.current ?: NoLabelPrint
    val printers by port.printers.collectAsState()
    val job by port.job.collectAsState()
    var mask by rememberSaveable { mutableIntStateOf(port.fieldsMask.value) }
    val fields = remember(mask) { LabelFields.fromMask(mask) }
    // The analysis runs off the main thread once, when the sheet opens (only finds that need it).
    val spectrumChains by produceState(emptyMap<Long, MainChain>(), finds, chainFor) {
        val analyse = chainFor ?: return@produceState
        val out = HashMap<Long, MainChain>()
        for (f in finds) {
            val sid = f.spectrumId ?: continue
            if (f.rock?.let { MainChain.fromStored(it.isotopeHint, it.hintConfidence) } != null) continue
            analyse(sid)?.let { out[f.id] = it }
        }
        value = out
    }
    val labelGuard = rememberExactLocationGuard()
    val baseLabels = rememberLabelContent(finds, display, fields, spectrumChains)
    var copies by rememberSaveable { mutableIntStateOf(1) }
    val labels = remember(baseLabels, copies) { baseLabels.flatMap { l -> List(copies) { l } } }

    // ---- target ----
    var brotherMode by rememberSaveable { mutableStateOf(true) }
    val hasPrinters = printers.isNotEmpty()
    val useBrother = hasPrinters && brotherMode
    var printerId by rememberSaveable { mutableStateOf<String?>(null) }
    val printer = printers.firstOrNull { it.id == printerId } ?: printers.firstOrNull { it.isDefault } ?: printers.firstOrNull()
    var mediaChoice by rememberSaveable { mutableStateOf<String?>(null) }
    val stockChoices = remember(printer?.model) { printer?.let { BrotherMedias.forModel(it.model) }.orEmpty() }
    val loadedMedia = (printer?.readiness as? PrinterReadiness.Ready)?.loaded
    val media: BrotherMedia? = stockChoices.firstOrNull { it.id == mediaChoice }
        ?: stockChoices.firstOrNull { it.id == loadedMedia?.id }
        ?: stockChoices.firstOrNull { it.id == printer?.defaultMediaId }
        ?: stockChoices.firstOrNull { it.id == "ql-c62" || it.id == "pt-tze24" }
        ?: stockChoices.firstOrNull()

    // ---- PDF / print dialog target ----
    var formatName by rememberSaveable { mutableStateOf(LabelFormat.BROTHER_DK_62.name) }
    var tiledOn by rememberSaveable { mutableStateOf(false) }
    val paperDefault = PaperSize.forCountry(currentLocale().country).name
    var paperName by rememberSaveable { mutableStateOf(paperDefault) }
    var tileKey by rememberSaveable { mutableStateOf("62x29") }
    var customW by rememberSaveable { mutableStateOf("60") }
    var customH by rememberSaveable { mutableStateOf("30") }
    var gutter by rememberSaveable { mutableIntStateOf(2) }
    val tileDims = if (tileKey == "custom") {
        (customW.replace(',', '.').toDoubleOrNull() ?: 0.0) to (customH.replace(',', '.').toDoubleOrNull() ?: 0.0)
    } else tileKey.split('x').let { it[0].toDouble() to it[1].toDouble() }
    val tiledFormat = LabelFormat.tiled(PaperSize.valueOf(paperName), tileDims.first, tileDims.second, gutter.toDouble())
    val format = if (tiledOn) tiledFormat ?: LabelFormat.A4_3X8 else LabelFormat.valueOf(formatName)
    var chain by rememberSaveable { mutableStateOf(true) }
    var cutAtEndOnly by rememberSaveable { mutableStateOf(false) }
    var halfCut by rememberSaveable { mutableStateOf(false) }
    var previewIndex by rememberSaveable { mutableIntStateOf(0) }
    var startCell by rememberSaveable { mutableIntStateOf(0) }
    val start = if (format.isSheet) startCell.coerceIn(0, format.perPage - 1) else 0
    val pageCount = if (labels.isEmpty()) 0 else LabelLayout.pageCount(format, labels.size, start)
    val previewCount = if (useBrother) labels.size else pageCount
    val shown = previewIndex.coerceIn(0, (previewCount - 1).coerceAtLeast(0))

    // A job left over from an earlier sheet is history; a running one is shown.
    LaunchedEffect(Unit) { if (job is BrotherJobUi.Finished || job is BrotherJobUi.Failed) port.clearJob() }
    LaunchedEffect(printer?.id) { printer?.let { port.refreshStatus(it.id) } }

    // ---- preview: the first label, rendered exactly like the output ----
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var previewNote by remember { mutableStateOf<PreviewNote?>(null) }
    LaunchedEffect(labels, format, start, shown, useBrother, printer?.model, media?.id, printer?.rotate180) {
        previewNote = null
        if (labels.isEmpty()) { preview = null; return@LaunchedEffect }
        if (useBrother && printer != null && media != null) {
            val r = withContext(Dispatchers.Default) { runCatching { BrotherLabelRenderer.render(printer.model, media, labels[shown], printer.rotate180) }.getOrNull() }
            preview = r?.let { BrotherLabelRenderer.toBitmap(it.canvas) }
            previewNote = r?.let { PreviewNote(printer.model.family.dotsToMm(it.plan.lengthDots).toInt(), it.plan.qrOmitted) }
        } else {
            preview = withContext(Dispatchers.Default) {
                runCatching {
                    val page = LabelLayout.paginate(format, labels.size, start)[shown]
                    LabelOutput.renderPage(page, labels, includeNote = true, dpi = if (format.isSheet) 90 else 200)
                }.getOrNull()
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Whatever the answer, go on: a refusal comes back as a clear "allow access" failure from the printer layer.
        if (printer != null && media != null) port.print(printer.id, media.id, labels, BrotherBatchOptions(chain, cutAtEndOnly, halfCut))
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // Print / Save / Share stay pinned below the scrolling options and preview.
        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.st_label_sheet_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Text(
                    pluralStringResource(R.plurals.st_labels_count, labels.size, labels.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (hasPrinters) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = brotherMode, onClick = { brotherMode = true },
                        shape = SegmentedButtonDefaults.itemShape(0, 2), modifier = Modifier.heightIn(min = 48.dp).fillMaxHeight(),
                    ) { Text(stringResource(R.string.st_br_target_brother)) }
                    SegmentedButton(
                        selected = !brotherMode, onClick = { brotherMode = false },
                        shape = SegmentedButtonDefaults.itemShape(1, 2), modifier = Modifier.heightIn(min = 48.dp).fillMaxHeight(),
                    ) { Text(stringResource(R.string.st_br_target_other)) }
                }
            }

            if (useBrother && printer != null) {
                PrinterBlock(
                    printers = printers,
                    printer = printer,
                    stockChoices = stockChoices,
                    media = media,
                    onPrinter = { printerId = it; mediaChoice = null },
                    onMedia = { mediaChoice = it },
                    onRefresh = { port.refreshStatus(printer.id) },
                )
            } else {
                Text(stringResource(R.string.st_label_size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (f in LabelFormat.entries) {
                        val on = !tiledOn && f == format
                        FilterChip(
                            selected = on,
                            onClick = { tiledOn = false; formatName = f.name; previewIndex = 0 },
                            label = { Text(stringResource(f.nameRes)) },
                            leadingIcon = if (on) ({ Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                    FilterChip(
                        selected = tiledOn,
                        onClick = { tiledOn = true; previewIndex = 0 },
                        label = { Text(stringResource(R.string.st_br_fmt_tiled)) },
                        leadingIcon = if (tiledOn) ({ Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
                if (tiledOn) TiledOptions(
                    paper = PaperSize.valueOf(paperName), onPaper = { paperName = it.name },
                    tileKey = tileKey, onTile = { tileKey = it }, customW = customW, customH = customH,
                    onCustomW = { customW = it }, onCustomH = { customH = it },
                    gutter = gutter, onGutter = { gutter = it }, fits = tiledFormat != null,
                )
            }

            // The label itself, white like the paper, with a hairline so it reads on any theme.
            Surface(
                color = androidx.compose.ui.graphics.Color.White,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(max = 260.dp),
            ) {
                val bmp = preview
                if (bmp != null) {
                    Image(
                        bmp.asImageBitmap(),
                        stringResource(R.string.st_label_preview_cd),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.heightIn(max = 260.dp),
                    )
                } else {
                    Box(Modifier.size(width = 200.dp, height = 120.dp))
                }
            }
            if (useBrother) {
                // Reserve the line so the controls below do not jump down when the preview (rendered off the main thread) arrives.
                if (previewNote == null) Spacer(Modifier.size(20.dp))
                previewNote?.let { n ->
                    Text(stringResource(R.string.st_br_preview_length, n.lengthMm), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterHorizontally))
                    if (n.qrOmitted) Text(stringResource(R.string.st_br_qr_omitted), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }

            if (previewCount > 1) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    IconButton(onClick = { previewIndex = (shown - 1).coerceAtLeast(0) }, enabled = shown > 0, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, stringResource(R.string.st_br_pager_prev))
                    }
                    Text(
                        stringResource(if (useBrother) R.string.st_br_label_of else R.string.st_br_page_of, shown + 1, previewCount),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    IconButton(onClick = { previewIndex = (shown + 1).coerceAtMost(previewCount - 1) }, enabled = shown < previewCount - 1, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, stringResource(R.string.st_br_pager_next))
                    }
                }
            }
            if (labels.isNotEmpty()) {
                val n = labels.size
                Text(
                    when {
                        useBrother && n > 1 && chain && cutAtEndOnly -> pluralStringResource(R.plurals.st_br_summary_chain_end, n, n)
                        useBrother && n > 1 && chain -> pluralStringResource(R.plurals.st_br_summary_chain_each, n, n)
                        useBrother -> pluralStringResource(R.plurals.st_br_summary_single, n, n)
                        else -> pluralStringResource(R.plurals.st_br_summary_pages, pageCount, n, pageCount)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterHorizontally).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            // Copies of each label (one for the bag, one for the sample).
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.st_br_copies), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = { copies = (copies - 1).coerceAtLeast(1) }, enabled = copies > 1, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.Remove, stringResource(R.string.st_br_copies_less)) }
                Text(copies.toString(), style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { copies = (copies + 1).coerceAtMost(MAX_COPIES) }, enabled = copies < MAX_COPIES, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.Add, stringResource(R.string.st_br_copies_more)) }
            }

            if (useBrother && printer != null && labels.size > 1) {
                BrotherBatchControls(chain, { chain = it }, cutAtEndOnly, { cutAtEndOnly = it }, halfCut, { halfCut = it }, printer.model.halfCut)
            }

            LabelFieldsPicker(
                fields = fields,
                hasPerson = display.observerName.isNotBlank() || finds.any { !it.observer.isNullOrBlank() },
                hasLocation = finds.any { it.hasLocation },
                hasChain = finds.any { labelChain(it, spectrumChains) != null },
                blurMeters = display.defaultBlurMeters,
                onChange = { next -> mask = next.toMask(); port.setFieldsMask(mask) },
            )

            if (!useBrother && format.isSheet) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { startCell = (start - 1).coerceAtLeast(0) }, enabled = start > 0, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, stringResource(R.string.st_label_start_less))
                    }
                    Text(
                        stringResource(R.string.st_label_start_at, start + 1, format.perPage),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                    )
                    IconButton(onClick = { startCell = (start + 1).coerceAtMost(format.perPage - 1) }, enabled = start < format.perPage - 1, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, stringResource(R.string.st_label_start_more))
                    }
                }
            }

            if (!hasPrinters) {
                FtTonalButton(onClick = { onDismiss(); port.openPrinters() }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.st_br_add_printer))
                }
            }
            Text(stringResource(R.string.st_label_privacy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val enabled = labels.isNotEmpty()
            val busy = job is BrotherJobUi.Running
            if (job !is BrotherJobUi.Idle && useBrother) {
                JobPanel(job, printer?.link, port, onClose = onDismiss, onSwitchMedia = { mediaChoice = it })
            } else {
                fun send(out: List<LabelContent>, kind: LabelOutputKind) = onRequest(LabelRequest(out, format, includeNote = true, start, kind))
                fun request(kind: LabelOutputKind) {
                    val publish = kind == LabelOutputKind.SAVE_PDF || kind == LabelOutputKind.SHARE_PDF || kind == LabelOutputKind.SHARE_PNG
                    if (!publish || display.defaultBlurMeters > 0 || labels.none { it.locationText.isNotBlank() }) { send(labels, kind); return }
                    // A label that leaves the app is a publish: exact coordinates need a per-share confirmation; declining rounds to 100 m.
                    labelGuard.run(display.defaultBlurMeters) { confirmed -> send(if (confirmed) labels else labelsRoundedForPublish(labels, finds), kind) }
                }
                if (useBrother && printer != null && media != null) {
                    Button(
                        onClick = {
                            val missing = port.requiredPermissions(printer.id)
                            if (missing.isEmpty()) port.print(printer.id, media.id, labels, BrotherBatchOptions(chain, cutAtEndOnly, halfCut)) else permissionLauncher.launch(missing.toTypedArray())
                        },
                        enabled = enabled && !busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) {
                        Icon(Icons.Rounded.Print, null, Modifier.size(20.dp)); Spacer(Modifier.size(10.dp))
                        Text(stringResource(R.string.st_br_print), style = MaterialTheme.typography.titleSmall)
                    }
                } else {
                    Button(onClick = { request(LabelOutputKind.PRINT) }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Icon(Icons.Rounded.Print, null, Modifier.size(20.dp)); Spacer(Modifier.size(10.dp))
                        Text(stringResource(R.string.st_label_print), style = MaterialTheme.typography.titleSmall)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(onClick = { request(LabelOutputKind.SAVE_PDF) }, enabled = enabled, modifier = Modifier.heightIn(min = 52.dp)) {
                            Icon(Icons.Rounded.Save, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.st_label_save_pdf))
                        }
                        OutlinedButton(onClick = { request(LabelOutputKind.SHARE_PDF) }, enabled = enabled, modifier = Modifier.heightIn(min = 52.dp)) {
                            Icon(Icons.Rounded.IosShare, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.st_label_share_pdf))
                        }
                        OutlinedButton(onClick = { request(LabelOutputKind.SHARE_PNG) }, enabled = enabled, modifier = Modifier.heightIn(min = 52.dp)) {
                            Icon(Icons.Rounded.IosShare, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.st_label_share_png))
                        }
                    }
                }
            }

        }
        }
    }
}

private class PreviewNote(val lengthMm: Int, val qrOmitted: Boolean)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrinterBlock(
    printers: List<BrotherPrinterUi>,
    printer: BrotherPrinterUi,
    stockChoices: List<BrotherMedia>,
    media: BrotherMedia?,
    onPrinter: (String) -> Unit,
    onMedia: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    val res = LocalContext.current.resources
    val loaded = (printer.readiness as? PrinterReadiness.Ready)?.loaded
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (printers.size > 1) {
            Text(stringResource(R.string.st_br_printer), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (p in printers) FilterChip(selected = p.id == printer.id, onClick = { onPrinter(p.id) }, label = { Text(p.name) }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(printer.name, style = MaterialTheme.typography.titleMedium)
                val status = when (val r = printer.readiness) {
                    PrinterReadiness.Unknown, PrinterReadiness.Checking -> stringResource(R.string.st_br_ready_checking)
                    is PrinterReadiness.Ready -> when {
                        r.errors.isNotEmpty() -> BrotherTexts.errorText(res, r.errors.minBy { it.ordinal })
                        r.loaded != null -> res.getString(R.string.st_br_ready_loaded, BrotherTexts.mediaTitle(res, r.loaded!!))
                        r.loadedWidthMm > 0 -> res.getString(R.string.st_br_ready_unsupported, r.loadedWidthMm)
                        else -> stringResource(R.string.st_br_ready_none)
                    }
                    PrinterReadiness.NoStatus -> stringResource(R.string.st_br_ready_nostatus)
                    is PrinterReadiness.Unreachable -> BrotherTexts.failureText(res, r.failure, printer.link)
                }
                Text(
                    status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (printer.readiness is PrinterReadiness.Unreachable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            IconButton(onClick = onRefresh, modifier = Modifier.size(56.dp)) { Icon(Icons.Rounded.Refresh, stringResource(R.string.st_br_ready_refresh)) }
        }
        var open by remember { mutableStateOf(false) }
        Text(stringResource(R.string.st_br_stock), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Text(media?.let { BrotherTexts.mediaTitle(res, it) }.orEmpty(), modifier = Modifier.weight(1f), textAlign = TextAlign.Start)
                Icon(Icons.Rounded.ArrowDropDown, null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for (m in stockChoices) {
                    val title = BrotherTexts.mediaTitle(res, m).let { if (m.id == loaded?.id) res.getString(R.string.st_br_stock_loaded, it) else it }
                    DropdownMenuItem(text = { Text(title) }, onClick = { open = false; onMedia(m.id) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
        }
    }
}

/**
 * Chips for the details a label shows (label ID, name, dose rate, date and time, radiation chain, person, location,
 * note). Chips for data that none of the finds has are disabled. Choosing the location shows the privacy warning.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LabelFieldsPicker(
    fields: LabelFields,
    onChange: (LabelFields) -> Unit,
    modifier: Modifier = Modifier,
    hasPerson: Boolean = true,
    hasLocation: Boolean = true,
    hasChain: Boolean = true,
    blurMeters: Int = 0,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.st_br_fields_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            @Composable
            fun chip(selected: Boolean, labelRes: Int, available: Boolean = true, reasonRes: Int? = null, set: (Boolean) -> Unit) {
                val name = stringResource(labelRes)
                val cd = if (available) name else stringResource(R.string.st_br_field_unavailable_cd, name)
                // A disabled chip says why on the chip itself, so the reason is never out of sight below the fold.
                val shown = if (!available && reasonRes != null) stringResource(R.string.st_br_field_with_reason, name, stringResource(reasonRes)) else name
                FilterChip(
                    selected = selected && available,
                    onClick = { set(!selected) },
                    enabled = available,
                    label = { Text(shown) },
                    leadingIcon = if (selected && available) ({ Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = cd },
                )
            }
            chip(fields.name, R.string.st_br_field_name) { onChange(fields.copy(name = it)) }
            chip(fields.id, R.string.st_br_field_id) { onChange(fields.copy(id = it)) }
            chip(fields.dose, R.string.st_br_field_dose) { onChange(fields.copy(dose = it)) }
            chip(fields.time, R.string.st_br_field_time) { onChange(fields.copy(time = it)) }
            chip(fields.chain, R.string.st_br_field_chain, hasChain, R.string.st_br_na_chain_short) { onChange(fields.copy(chain = it)) }
            chip(fields.person, R.string.st_br_field_person, hasPerson, R.string.st_br_na_person_short) { onChange(fields.copy(person = it)) }
            chip(fields.location, R.string.st_br_field_location, hasLocation, R.string.st_br_na_location_short) { onChange(fields.copy(location = it)) }
            chip(fields.note, R.string.st_br_field_note) { onChange(fields.copy(note = it)) }
        }
        val unavailable = buildList {
            if (!hasChain) add(R.string.st_br_na_chain)
            if (!hasPerson) add(R.string.st_br_na_person)
            if (!hasLocation) add(R.string.st_br_na_location)
        }
        for (res in unavailable) Text(stringResource(res), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (fields.location && hasLocation) {
            Text(stringResource(R.string.st_br_location_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (blurMeters > 0) {
                Text(stringResource(R.string.st_br_location_blurred, blurMeters), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun JobPanel(job: BrotherJobUi, link: LinkKind?, port: LabelPrintPort, onClose: () -> Unit, onSwitchMedia: (String) -> Unit) {
    val res = LocalContext.current.resources
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (job) {
            BrotherJobUi.Idle -> Unit
            is BrotherJobUi.Running -> {
                Text(stringResource(R.string.st_br_job_progress, (job.done + 1).coerceAtMost(job.total), job.total), style = MaterialTheme.typography.titleSmall)
                Text(job.currentName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LinearProgressIndicator(progress = { job.done.toFloat() / job.total.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = port::cancel, modifier = Modifier.heightIn(min = 52.dp)) { Text(stringResource(R.string.st_br_cancel)) }
            }
            is BrotherJobUi.Failed -> {
                Text(stringResource(R.string.st_br_job_failed_title, job.done + 1, job.total), style = MaterialTheme.typography.titleSmall)
                Text(BrotherTexts.failureText(res, job.failure, link), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                job.suggestedMedia?.let { m ->
                    Button(
                        onClick = { onSwitchMedia(m.id); port.resume(m.id) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) { Text(stringResource(R.string.st_br_use_layout, BrotherTexts.mediaTitle(res, m))) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { port.resume() }, modifier = Modifier.heightIn(min = 52.dp)) { Text(stringResource(R.string.st_br_retry)) }
                    if (job.total > job.done + 1) OutlinedButton(onClick = port::skipFailed, modifier = Modifier.heightIn(min = 52.dp)) { Text(stringResource(R.string.st_br_skip)) }
                    OutlinedButton(onClick = { port.cancel(); port.clearJob() }, modifier = Modifier.heightIn(min = 52.dp)) { Text(stringResource(R.string.st_br_cancel)) }
                }
            }
            is BrotherJobUi.Finished -> {
                Text(
                    if (job.unconfirmed) stringResource(R.string.st_br_job_unconfirmed, job.printerName) else pluralStringResource(R.plurals.st_br_job_done, job.total, job.total),
                    style = MaterialTheme.typography.titleSmall,
                )
                Button(onClick = { port.clearJob(); onClose() }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.st_br_close)) }
            }
        }
    }
}

private val LabelFormat.nameRes: Int
    get() = when (name) {
        "BROTHER_DK_62" -> R.string.st_label_fmt_brother
        "LABEL_50x30" -> R.string.st_label_fmt_50x30
        else -> R.string.st_label_fmt_a4
    }

/** Chain printing and cutting of a multi-label Brother job. */
@Composable
private fun BrotherBatchControls(
    chain: Boolean, onChain: (Boolean) -> Unit,
    cutAtEndOnly: Boolean, onCutEnd: (Boolean) -> Unit,
    halfCut: Boolean, onHalf: (Boolean) -> Unit, halfCutSupported: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(chain, role = Role.Switch, onValueChange = onChain), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.st_br_chain), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.st_br_chain_summary), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = chain, onCheckedChange = null)
        }
        if (chain) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(selected = !cutAtEndOnly, onClick = { onCutEnd(false) }, shape = SegmentedButtonDefaults.itemShape(0, 2), modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.st_br_cut_each)) }
                SegmentedButton(selected = cutAtEndOnly, onClick = { onCutEnd(true) }, shape = SegmentedButtonDefaults.itemShape(1, 2), modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.st_br_cut_end)) }
            }
        }
        if (halfCutSupported) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(halfCut, role = Role.Switch, onValueChange = onHalf), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.st_br_half_cut), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = halfCut, onCheckedChange = null)
            }
        }
    }
}

/** Paper, tile size and gutter of a tiled sheet (labels in a grid with cut guides). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TiledOptions(
    paper: PaperSize, onPaper: (PaperSize) -> Unit,
    tileKey: String, onTile: (String) -> Unit,
    customW: String, customH: String, onCustomW: (String) -> Unit, onCustomH: (String) -> Unit,
    gutter: Int, onGutter: (Int) -> Unit, fits: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.st_br_paper), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in PaperSize.entries) FilterChip(
                selected = p == paper, onClick = { onPaper(p) },
                label = { Text(stringResource(if (p == PaperSize.A4) R.string.st_br_paper_a4 else R.string.st_br_paper_letter)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
        Text(stringResource(R.string.st_br_tile_size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (k in listOf("62x29", "50x30", "38x25")) {
                val (w, h) = k.split('x').map { it.toInt() }
                FilterChip(selected = tileKey == k, onClick = { onTile(k) }, label = { Text(stringResource(R.string.st_br_tile_chip, w, h)) }, modifier = Modifier.heightIn(min = 48.dp))
            }
            FilterChip(selected = tileKey == "custom", onClick = { onTile("custom") }, label = { Text(stringResource(R.string.st_br_tile_custom)) }, modifier = Modifier.heightIn(min = 48.dp))
        }
        if (tileKey == "custom") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(customW, onCustomW, singleLine = true, label = { Text(stringResource(R.string.st_br_tile_w)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                OutlinedTextField(customH, onCustomH, singleLine = true, label = { Text(stringResource(R.string.st_br_tile_h)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
            }
        }
        Text(stringResource(R.string.st_br_gutter), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (g in listOf(0, 2)) FilterChip(selected = gutter == g, onClick = { onGutter(g) }, label = { Text(stringResource(R.string.st_br_gutter_value, g)) }, modifier = Modifier.heightIn(min = 48.dp))
        }
        Text(
            stringResource(if (fits) R.string.st_br_tile_hint else R.string.st_br_tile_toobig), style = MaterialTheme.typography.bodySmall,
            color = if (fits) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        )
    }
}
