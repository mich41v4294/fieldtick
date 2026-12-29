package app.fieldtick.sessions.ui

import android.graphics.Bitmap
import android.util.Size
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HideImage
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtSwitch
import app.fieldtick.export.FindCard
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.SharingConfig
import app.fieldtick.sessions.R
import app.fieldtick.sessions.card.FindCardFormat
import app.fieldtick.sessions.card.FindCardRequest
import app.fieldtick.sessions.card.FindCardStyle
import app.fieldtick.sessions.card.renderFindCard
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.model.SessionsMapper
import app.fieldtick.sessions.photo.PhotoImage
import app.fieldtick.sessions.photo.rememberPhoto
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.levelLabel
import app.fieldtick.sessions.ui.theme.LocalDisplayZone

/**
 * Builds the localised card text and style for [find]. The card is a picture that travels: its coordinates
 * are never exact (≥ 100 m, coarse decimals; a place name replaces them), and the device line shows the
 * model and firmware (`RadiaCode-110 · fw 4.15`), never the serial.
 */
@Composable
fun rememberFindCard(
    find: FindItem,
    display: SessionsDisplay,
    blurMeters: Int,
    includePlace: Boolean,
    placeName: String?,
): Pair<FindCard, FindCardStyle> {
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val labels = FindCard.Labels(
        findFallbackTitle = findTitle(find),
        ratioPattern = stringResource(R.string.st_card_ratio_pattern),
        footer = "FieldTick",
    )
    val exported = SessionsMapper.exportFind(find).let {
        if (find.hasReading) it else it.copy(doseRateMicroSvH = Double.NaN, cps = null, ratio = null)
    }
    val card = FindCard.build(
        // Model (and firmware below), never the serial: it identifies the owner's detector.
        exported.copy(device = find.deviceModel.ifBlank { null }),
        hero = display.hero,
        doseUnit = display.doseUnit,
        locale = locale,
        zone = zone,
        placeName = if (includePlace) placeName else null,
        blurMeters = if (includePlace) blurMeters else null,
        alarms = display.alarms,
        labels = labels,
        firmware = find.deviceFirmware.ifBlank { null },
        transport = find.transport?.badge,
    )
    val observer = find.observer?.takeIf { it.isNotBlank() } ?: display.observerName.takeIf { it.isNotBlank() }
    val rockLine = find.rock?.let { r ->
        stringResource(
            R.string.st_card_rock_line,
            app.fieldtick.sessions.format.SessionFormat.withSigma(r.netMicroSvH, r.netMicroSvHSigma, locale, display.doseUnit),
            stringResource(if (r.settled) R.string.st_rock_settled else R.string.st_rock_cut_short).lowercase(locale),
            display.doseUnit.label,
        )
    }
    val style = FindCardStyle(
        levelLabel = levelLabel(card.level),
        rockLine = rockLine,
        observerLine = observer?.let { stringResource(R.string.st_measured_by, it) },
    )
    return card to style
}

/**
 * Text painted by [renderFindCard], in top-to-bottom reading order. Keep the style-only lines here:
 * [FindCard.lines] describes the base model, while the image also paints the level, rock and observer.
 */
internal fun renderedFindCardLines(card: FindCard, style: FindCardStyle): List<String> = buildList {
    style.levelLabel?.takeIf { it.isNotBlank() }?.let(::add)
    if (style.showWordmark) add(card.footer.ifBlank { "FieldTick" })
    add(card.title)
    add("${card.value} ${card.unit}")
    card.ratio?.takeIf { it.isNotBlank() }?.let(::add)
    card.secondary?.takeIf { it.isNotBlank() }?.let(::add)
    style.rockLine?.takeIf { it.isNotBlank() }?.let(::add)
    style.observerLine?.takeIf { it.isNotBlank() }?.let(::add)
    listOfNotNull(
        card.device?.takeIf { it.isNotBlank() },
        card.transport?.takeIf { it.isNotBlank() },
    ).joinToString(" · ").ifEmpty { null }?.let(::add)
    card.date.takeIf { it.isNotBlank() }?.let(::add)
    card.place?.takeIf { it.isNotBlank() }?.let(::add)
}

/** Compose preview of the rendered share card (renders at [previewWidthPx] for speed). */
@Composable
fun FindCardImage(
    photo: Bitmap?,
    card: FindCard,
    style: FindCardStyle,
    format: FindCardFormat,
    modifier: Modifier = Modifier,
    previewWidthPx: Int = 540,
) {
    val h = previewWidthPx * format.height / format.width
    val bmp = remember(photo, card, style, format, previewWidthPx) {
        renderFindCard(photo, card, style, Size(previewWidthPx, h)).asImageBitmap()
    }
    Image(
        bmp,
        stringResource(R.string.st_card_preview_cd) + ": " + renderedFindCardLines(card, style).joinToString(", "),
        modifier.aspectRatio(format.width.toFloat() / format.height),
    )
}

/** Share-card composer: format, photo, place toggle, live preview, Share. */
@Composable
fun ShareCardContent(
    find: FindItem,
    display: SessionsDisplay,
    blurMeters: Int,
    placeName: String?,
    onShare: (FindCardRequest) -> Unit,
    modifier: Modifier = Modifier,
    /** A kept friend's find whose owner has not allowed public sharing: the card cannot be shared (the reason is shown). */
    blockedMessage: String? = null,
) {
    var format by rememberSaveable { mutableStateOf(FindCardFormat.PORTRAIT) }
    var photoIndex by rememberSaveable { mutableIntStateOf(if (find.photos.isEmpty()) -1 else 0) }
    // Private finds hide the place by default; coordinates are always blurred as configured.
    var includePlace by rememberSaveable { mutableStateOf(!find.isPrivate && find.hasLocation) }
    val photo = find.photos.getOrNull(photoIndex)
    val (card, style) = rememberFindCard(find, display, blurMeters, includePlace, placeName)
    val bmp = rememberPhoto(photo, 1080)?.asAndroidBitmap()

    // The Share button stays pinned below the scrolling composer (preview, format, photos, toggle).
    Column(modifier.padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(stringResource(R.string.st_card_title), style = MaterialTheme.typography.headlineSmall)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            FindCardImage(
                bmp, card, style, format,
                Modifier.heightIn(max = 420.dp).widthIn(max = 360.dp).clip(MaterialTheme.shapes.large),
            )
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            FindCardFormat.entries.forEachIndexed { i, f ->
                SegmentedButton(
                    selected = format == f,
                    onClick = { format = f },
                    shape = SegmentedButtonDefaults.itemShape(i, FindCardFormat.entries.size),
                    label = {
                        Text(
                            stringResource(
                                when (f) {
                                    FindCardFormat.PORTRAIT -> R.string.st_card_portrait
                                    FindCardFormat.SQUARE -> R.string.st_card_square
                                    FindCardFormat.STORY -> R.string.st_card_story
                                },
                            ),
                        )
                    },
                )
            }
        }
        if (find.photos.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 2.dp)) {
                items(find.photos.indices.toList() + listOf(-1)) { i ->
                    val sel = i == photoIndex
                    val label = if (i >= 0) stringResource(R.string.st_photo_cd, i + 1, find.photos.size) else stringResource(R.string.st_card_no_photo)
                    Surface(
                        selected = sel,
                        onClick = { photoIndex = i },
                        shape = MaterialTheme.shapes.medium,
                        border = if (sel) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.size(64.dp).semantics { contentDescription = label },
                    ) {
                        if (i >= 0) {
                            PhotoImage(find.photos[i], null, Modifier.size(64.dp), maxSidePx = 200)
                        } else {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.HideImage, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        if (find.hasLocation || placeName != null) {
            Row(
                Modifier.fillMaxWidth().toggleable(value = includePlace, role = Role.Switch, onValueChange = { includePlace = it }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.st_card_include_place), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.st_card_place_blur, blurLabel(maxOf(blurMeters, SharingConfig.MIN_PUBLISH_BLUR_M))),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FtSwitch(includePlace, null)
            }
        }
    }
        blockedMessage?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        FtPrimaryButton(
            onClick = { onShare(FindCardRequest(find.id, photo, format, card, style, includePlace)) },
            enabled = blockedMessage == null,
            modifier = Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 52.dp),
        ) {
            Icon(Icons.Rounded.IosShare, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.st_share))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareCardSheet(
    find: FindItem,
    display: SessionsDisplay,
    blurMeters: Int,
    placeName: String?,
    onShare: (FindCardRequest) -> Unit,
    onDismiss: () -> Unit,
    blockedMessage: String? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        ShareCardContent(find, display, blurMeters, placeName, { onShare(it); onDismiss() }, Modifier.navigationBarsPadding(), blockedMessage)
    }
}

@Preview(widthDp = 360, heightDp = 450)
@Composable
private fun FindCardImagePreview() {
    val card = FindCard(
        title = "Halda Jáchymov – šachta Svornost", value = "2,35", unit = "μSv/h", ratio = "×17 pozadí",
        secondary = "182 cps", device = "RadiaCode-110 · fw 4.15", date = "19. 12. 2026 11:57",
        place = "Jáchymov", level = AlarmLevel.WARNING, footer = "FieldTick",
    )
    FindCardImage(null, card, FindCardStyle(levelLabel = "Vysoké", rockLine = "Kámen 1,84 ± 0,06 μSv/h netto · ustáleno"), FindCardFormat.PORTRAIT)
}
