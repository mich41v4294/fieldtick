@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.material3.IconButton
import app.fieldtick.model.AlarmLevel

/** A scrolling page showing every shared component; drives previews and screenshot tests.
 * Pages: 0 rows and status, 1 feedback, 2 buttons, 3 labels and misc, 4 tokens, 5 sheets, 6 cards and states ([GALLERY_PAGES]).
 * Every new design-system component gets an entry here; GalleryCoverageTest fails otherwise. */
@Composable
internal fun FtGallery(page: Int = 0) {
    val snackbar = remember { SnackbarHostState() }
    FtScreenScaffold(
        title = stringResource(R.string.ft_gal_title),
        subtitle = stringResource(R.string.ft_gal_subtitle),
        onBack = {},
        actions = { IconButton(onClick = {}) { Icon(Icons.Rounded.Share, contentDescription = stringResource(R.string.ft_gal_share)) } },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = FtSpacing.l, end = FtSpacing.l,
                top = padding.calculateTopPadding() + FtSpacing.xs,
                bottom = padding.calculateBottomPadding() + FtSpacing.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(FtSpacing.m),
        ) {
            when (page) {
                0 -> {
                    item { GalleryRows() }
                    item { GalleryStatus() }
                }
                1 -> item { GalleryFeedback() }
                2 -> item { GalleryButtons() }
                3 -> item { GalleryLabelsAndMisc() }
                5 -> item { GallerySheets() }
                6 -> item { GalleryCardsAndStates() }
                else -> item { GalleryTokens() }
            }
        }
    }
}

@Composable
private fun GalleryCardsAndStates() {
    Column(verticalArrangement = Arrangement.spacedBy(FtSpacing.m)) {
        FtCard(Modifier.fillMaxWidth()) { Text("FtCard: neutral, 28 dp, surfaceContainerHigh", Modifier.padding(FtSpacing.l)) }
        FtCard(Modifier.fillMaxWidth(), onClick = {}) { Text("Tappable FtCard", Modifier.padding(FtSpacing.l)) }
        FtCard(Modifier.fillMaxWidth()) { FtEmptyHint("No printers yet. Add one below.") }
        FtCard(Modifier.fillMaxWidth()) { FtLoadingRow("Searching for printers…") }
        FtCard(Modifier.fillMaxWidth()) { FtErrorState("The map pack could not be downloaded. Check the connection.", onRetry = {}) }
        FtCard(Modifier.fillMaxWidth()) { FtEmptyState("No records yet", message = "Start a survey and it shows up here.", actionLabel = "Start survey", onAction = {}) }
        FtProgressBar(progress = { 0.4f })
    }
}

@Composable
private fun GalleryRows() {
    var checked by remember { mutableStateOf(true) }
    var radio by remember { mutableIntStateOf(1) }
    FtRowGroup(header = stringResource(R.string.ft_gal_alarms), supporting = stringResource(R.string.ft_gal_alarms_note)) {
        row { FtSwitchRow(stringResource(R.string.ft_gal_phone_alarms), checked, { checked = it }, shapes = it, summary = stringResource(R.string.ft_gal_phone_alarms_sum), leading = { FtRowIcon(Icons.Rounded.Bolt) }) }
        row {
            FtSliderRow(
                stringResource(R.string.ft_gal_volume), 0.6f, 0f..1f, {}, { "${(it * 100).toInt()} %" }, shapes = it,
                summary = stringResource(R.string.ft_gal_volume_sum), leading = { FtRowIcon(Icons.Rounded.Settings) },
            )
        }
        row { FtValueRow(stringResource(R.string.ft_gal_threshold), stringResource(R.string.ft_gal_threshold_value), {}, shapes = it, summary = stringResource(R.string.ft_gal_threshold_sum)) }
        row { FtNavRow(stringResource(R.string.ft_gal_layers), {}, shapes = it, summary = stringResource(R.string.ft_gal_layers_sum), leading = { FtRowIcon(Icons.Rounded.Map) }) }
    }
    FtRowGroup(header = stringResource(R.string.ft_gal_units)) {
        row { FtRadioRow(stringResource(R.string.ft_gal_unit_usv), radio == 0, { radio = 0 }, shapes = it) }
        row { FtRadioRow(stringResource(R.string.ft_gal_unit_cps), radio == 1, { radio = 1 }, shapes = it, summary = stringResource(R.string.ft_gal_unit_cps_sum)) }
        row { FtRadioRow(stringResource(R.string.ft_gal_unit_disabled), false, {}, shapes = it, enabled = false) }
    }
}

@Composable
private fun GalleryStatus() {
    FtSection(header = stringResource(R.string.ft_gal_status), supporting = stringResource(R.string.ft_gal_status_note)) {
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(FtSpacing.s),
            verticalArrangement = Arrangement.spacedBy(FtSpacing.s),
        ) {
            FtStatusChip(stringResource(R.string.ft_gal_st_connected), FtTone.Ok)
            FtStatusChip(stringResource(R.string.ft_gal_st_low_battery), FtTone.Warn)
            FtStatusChip(stringResource(R.string.ft_gal_st_link_lost), FtTone.Error)
            FtStatusChip(stringResource(R.string.ft_gal_st_offline), FtTone.Offline)
            FtStatusChip(stringResource(R.string.ft_gal_st_syncing), FtTone.Syncing)
            FtStatusChip(stringResource(R.string.ft_gal_st_simulator), FtTone.Neutral)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            FtAvatar("MK", levelColor(AlarmLevel.NONE))
            FtAvatar("AB", levelColor(AlarmLevel.NOTICE), shapeSeed = 1)
            FtAvatar("JN", Color(0xFF7E57C2), shapeSeed = 2)
            FtAvatar("Z", Color(0xFF00ACC1), shapeSeed = 3)
            FtAvatar("PQ", Color(0xFFE53935), shapeSeed = 4, size = 56.dp)
        }
        FtLegend(
            listOf(
                FtLegendItem(stringResource(R.string.ft_gal_lv_normal), levelColor(AlarmLevel.NONE)),
                FtLegendItem(stringResource(R.string.ft_gal_lv_notice), levelColor(AlarmLevel.NOTICE)),
                FtLegendItem(stringResource(R.string.ft_gal_lv_warning), levelColor(AlarmLevel.WARNING)),
                FtLegendItem(stringResource(R.string.ft_gal_lv_danger), levelColor(AlarmLevel.DANGER)),
                FtLegendItem(stringResource(R.string.ft_gal_lv_lost), levelColor(AlarmLevel.CONNECTION_LOST), MaterialShapes.Diamond.toShape()),
            ),
        )
    }
    FtSection(header = stringResource(R.string.ft_gal_live_values)) {
        FtHeroValue(stringResource(R.string.ft_gal_hero_value), unit = "μSv/\u2060h")
        Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
            FtMetricTile(stringResource(R.string.ft_gal_count_rate), stringResource(R.string.ft_gal_tile_cps), Modifier.weight(1f), unit = "cps")
            FtMetricTile(stringResource(R.string.ft_gal_detector_temp), "23", Modifier.weight(1f), unit = "°C", tone = FtTone.Warn)
            FtMetricTile(stringResource(R.string.ft_gal_members), "4", Modifier.weight(1f), tone = FtTone.Ok)
        }
    }
    FtDoseComparison(microSv = 250.0)
    FtDoseComparison(microSv = 250.0, initiallyExpanded = true)
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun GallerySheets() {
    FtSection(header = "Map detail sheet") {
        FtMapDetailSheet(
            title = "Find 12", subtitle = "Imported layer · 49.12345, 17.54321", onClose = {},
            actions = {
                FtTonalButton(onClick = {}) { Text("Navigate") }
                FtDialogConfirmButton(onClick = {}) { Text("Open") }
            },
        ) { Text("Free text of the point, scrolling when it is long.", style = MaterialTheme.typography.bodyMedium) }
    }
    FtSection(header = "Modal sheet header") {
        Surface(color = FtSheetChrome.containerColor, shape = MaterialTheme.shapes.extraLarge) {
            Column {
                FtSheetHandle(label = "Pull down to close", onClick = null)
                FtSheetHeader(onClose = null, closeLabel = "Close") { FtSheetTitle("Pick a unit") }
            }
        }
    }
    FtSection(header = "Map sheet (non-modal card over the map)") {
        FtMapSheet(
            onClose = {},
            header = { FtSheetTitle("Custom header") },
            actions = { FtTonalButton(onClick = {}) { Text("Action") } },
        ) { Text("Body of a map window; the map behind stays pannable.", style = MaterialTheme.typography.bodyMedium) }
    }
    FtSection(header = "Modal sheet and alert dialog (open on tap)") {
        var modal by remember { mutableStateOf(false) }
        var dialog by remember { mutableStateOf(false) }
        Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
            FtTonalButton(onClick = { modal = true }) { Text("Modal sheet") }
            FtTonalButton(onClick = { dialog = true }) { Text("Alert dialog") }
        }
        if (modal) FtModalSheet(onDismissRequest = { modal = false }, title = "Pick a unit") { Text("Sheet content scrolls when it is taller than the screen.") }
        if (dialog) FtAlertDialog(
            onDismissRequest = { dialog = false }, title = "Delete track?", message = "This cannot be undone.",
            confirmLabel = "Delete", onConfirm = { dialog = false }, dismissLabel = "Cancel", destructive = true,
        )
    }
    FtSection(header = "Info dialog") { FtInfoButton("Residual", "How far a peak ends up from the fit.") }
}

@Composable
private fun GalleryFeedback() {
    FtBannerStack {
    FtBanner("Bluetooth is turned off. Turn it on to reconnect.", tone = FtTone.Warn, title = "Detector not connected", actionLabel = "Turn on", onAction = {}, onDismiss = {})
    FtBanner("Backup finished.", tone = FtTone.Ok)
    FtBanner("Could not reach the detector. Move closer and try again.", tone = FtTone.Error, actionLabel = "Retry", onAction = {})
    FtBanner("Group data stays on your devices.", tone = FtTone.Neutral)
    }
    FtSection(header = "Actions") {
        FtButtonRow(
            listOf(
                FtAction("Share", {}, FtButtonKind.Filled, Icons.Rounded.Share),
                FtAction("Export", {}, FtButtonKind.Tonal, Icons.Rounded.Download),
                FtAction("Cancel", {}, FtButtonKind.Outlined),
                FtAction("Skip", {}, FtButtonKind.Text),
            ),
        )
    }
    FtSection(header = "Loading") {
        Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.l), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            FtLoadingIndicator()
            FtLoadingIndicator(contained = true)
        }
        FtProgressBar(progress = { 0.6f })
    }
    FtSection(header = "Empty state", contentPadding = PaddingValues(0.dp)) {
        FtEmptyState("No records yet", message = "Start a survey and it shows up here.", actionLabel = "Start survey", onAction = {})
    }
}

@Preview(showBackground = true, widthDp = 412, heightDp = 1500)
@Composable
private fun FtGalleryRowsPreview() = FieldTickTheme(colorScheme = FieldTickPalettes.light) { FtGallery(0) }

@Preview(showBackground = true, widthDp = 412, heightDp = 1500, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun FtGalleryFeedbackDarkPreview() = FieldTickTheme(colorScheme = FieldTickPalettes.dark, darkTheme = true) { FtGallery(1) }

/** Number of gallery pages. */
internal const val GALLERY_PAGES = 7
