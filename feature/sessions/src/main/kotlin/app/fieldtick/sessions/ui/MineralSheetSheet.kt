package app.fieldtick.sessions.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAction
import app.fieldtick.designsystem.FtButtonKind
import app.fieldtick.designsystem.FtButtonRow
import app.fieldtick.qr.label.PaperSize
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.model.SharingConfig
import app.fieldtick.sessions.model.Catalogue
import app.fieldtick.sessions.model.CatalogueItem
import app.fieldtick.sessions.model.LabelOutputKind
import app.fieldtick.sessions.model.PhotoRef
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.photo.LocalPhotoLoader
import app.fieldtick.sessions.photo.PhotoDecoder
import app.fieldtick.sessions.sheet.MineralCards
import app.fieldtick.sessions.sheet.MineralSheetOptions
import app.fieldtick.sessions.sheet.MineralSheetPdf
import app.fieldtick.sessions.sheet.MineralSheetRequest
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Mineral sheet": one A4 / Letter page per rock, or a catalogue grid of cards with cut guides. The preview is the very
 * bitmap the PDF page is drawn from. Printing goes through the system print dialog; the PDF can be shared or saved.
 * Place names are on by default, coordinates never are, and never for finds that are not the user's own.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MineralSheetSheet(
    items: List<CatalogueItem>,
    display: SessionsDisplay,
    onRequest: (MineralSheetRequest) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        MineralSheetContent(items, display, onRequest)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MineralSheetContent(
    items: List<CatalogueItem>,
    display: SessionsDisplay,
    onRequest: (MineralSheetRequest) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val res = context.resources
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val photos = LocalPhotoLoader.current
    val shown = remember(items) { items.take(Catalogue.MAX_SHEET_CARDS) }
    var grid by rememberSaveable { mutableStateOf(items.size > 1) }
    var paperName by rememberSaveable { mutableStateOf(MineralCards.defaultPaper(locale).name) }
    var photo by rememberSaveable { mutableStateOf(true) }
    var place by rememberSaveable { mutableStateOf(true) }
    var coords by rememberSaveable { mutableStateOf(false) }
    var note by rememberSaveable { mutableStateOf(true) }
    var qr by rememberSaveable { mutableStateOf(true) }
    val paper = PaperSize.valueOf(paperName)
    val format = remember(grid, paper) { if (grid) MineralSheetPdf.catalogueFormat(paper) else MineralSheetPdf.singleFormat(paper) }
    val options = MineralSheetOptions(photo = photo, place = place, coordinates = coords, note = note, qr = qr)
    val photoPx = if (grid) MineralSheetPdf.PHOTO_PX_CARD else MineralSheetPdf.PHOTO_PX_PAGE
    val anyCoordinates = shown.any { it.coordinatesAllowed }
    val anyOthers = shown.any { it.fromOthers }

    val loadPhoto = { ref: PhotoRef, px: Int ->
        // A fresh bitmap each time: the painter recycles it. An in-memory copy when the loader has one, else a decode.
        photos.peek(ref, px)?.copy(Bitmap.Config.ARGB_8888, false) ?: PhotoDecoder.decode(context.contentResolver, ref, px)
    }
    fun buildCards(blurMeters: Int) = MineralCards.build(
        shown, options, res, locale, zone, display.doseUnit, blurMeters, photoPx, loadPhoto = loadPhoto,
    )
    val cards = remember(shown, options, res, locale, zone, display, photoPx) { buildCards(display.defaultBlurMeters) }
    val pages = MineralSheetPdf.pageCount(format, cards.size)
    val preview by produceState<Bitmap?>(null, cards, format) {
        value = withContext(Dispatchers.Default) { runCatching { MineralSheetPdf.renderPage(format, cards, 0, 90) }.getOrNull() }
    }
    val job = stringResource(R.string.st_ms_print_job)
    val guard = rememberExactLocationGuard()
    fun send(kind: LabelOutputKind) {
        val publish = kind == LabelOutputKind.SHARE_PDF || kind == LabelOutputKind.SAVE_PDF
        if (!publish || !(coords && anyCoordinates)) {
            onRequest(MineralSheetRequest(cards, format, kind, job))
            return
        }
        // A PDF that leaves the app is a publish: with an "exact" blur it asks per share (never stored); declining rounds to 100 m.
        guard.run(display.defaultBlurMeters) { confirmed ->
            val blur = SharingConfig.publishBlur(display.defaultBlurMeters, confirmed)
            val out = if (blur == display.defaultBlurMeters) cards else buildCards(blur)
            onRequest(MineralSheetRequest(out, format, kind, job))
        }
    }

    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(stringResource(R.string.st_ms_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        if (items.size > 1) {
            Text(stringResource(R.string.st_ms_mode), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f) {
                // The segmented control has a fixed height: at large text the labels clip, so stack the two options instead.
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !grid, onClick = { grid = false }, modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.st_ms_mode_page)) },
                        leadingIcon = if (!grid) ({ Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
                    )
                    FilterChip(
                        selected = grid, onClick = { grid = true }, modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.st_ms_mode_grid)) },
                        leadingIcon = if (grid) ({ Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
                    )
                }
            } else {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(selected = !grid, onClick = { grid = false }, shape = SegmentedButtonDefaults.itemShape(0, 2)) {
                        Text(stringResource(R.string.st_ms_mode_page), maxLines = 2)
                    }
                    SegmentedButton(selected = grid, onClick = { grid = true }, shape = SegmentedButtonDefaults.itemShape(1, 2)) {
                        Text(stringResource(R.string.st_ms_mode_grid), maxLines = 2)
                    }
                }
            }
        }
        Text(stringResource(R.string.st_ms_paper), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in PaperSize.entries) {
                FilterChip(
                    selected = paper == p,
                    onClick = { paperName = p.name },
                    label = { Text(stringResource(if (p == PaperSize.A4) R.string.st_ms_paper_a4 else R.string.st_ms_paper_letter)) },
                    leadingIcon = if (paper == p) ({ Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
                )
            }
        }
        Text(stringResource(R.string.st_ms_include), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OptionChip(R.string.st_ms_photo, photo) { photo = it }
            OptionChip(R.string.st_ms_place, place) { place = it }
            OptionChip(R.string.st_ms_coords, coords && anyCoordinates, enabled = anyCoordinates) { coords = it }
            OptionChip(R.string.st_ms_note, note) { note = it }
            OptionChip(R.string.st_ms_qr, qr) { qr = it }
        }
        if (coords && anyCoordinates) {
            Text(
                if (display.defaultBlurMeters > 0) stringResource(R.string.st_ms_coords_blur, SessionFormat.distance(display.defaultBlurMeters.toDouble(), locale))
                else stringResource(R.string.st_ms_coords_exact),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (anyOthers) {
            Text(stringResource(R.string.st_ms_coords_others), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (qr) Text(stringResource(R.string.st_ms_qr_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (items.size > shown.size) {
            Text(stringResource(R.string.st_ms_truncated, shown.size, items.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val previewDescription = stringResource(R.string.st_ms_preview_cd)
        Box(
            Modifier.fillMaxWidth().widthIn(max = 420.dp).align(Alignment.CenterHorizontally)
                .aspectRatio((format.pageWidthMm / format.pageHeightMm).toFloat())
                .background(androidx.compose.ui.graphics.Color.White)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                .semantics { contentDescription = previewDescription },
            contentAlignment = Alignment.Center,
        ) {
            preview?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxWidth(), contentScale = ContentScale.Fit) }
        }
        Text(
            pluralStringResource(R.plurals.st_ms_pages, pages, pages),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FtButtonRow(
            listOf(
                FtAction(stringResource(R.string.st_ms_print), { send(LabelOutputKind.PRINT) }, FtButtonKind.Filled, Icons.Rounded.Print),
                FtAction(stringResource(R.string.st_ms_share), { send(LabelOutputKind.SHARE_PDF) }, FtButtonKind.Tonal, Icons.Rounded.IosShare),
                FtAction(stringResource(R.string.st_ms_save), { send(LabelOutputKind.SAVE_PDF) }, FtButtonKind.Text, Icons.Rounded.Save),
            ),
        )
    }
}

@Composable
private fun OptionChip(label: Int, selected: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    FilterChip(
        selected = selected,
        enabled = enabled,
        onClick = { onChange(!selected) },
        label = { Text(stringResource(label)) },
        leadingIcon = if (selected) ({ Icon(Icons.Rounded.Done, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
    )
}
