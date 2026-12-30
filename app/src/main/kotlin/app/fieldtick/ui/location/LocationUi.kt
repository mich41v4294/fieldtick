@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.fieldtick.ui.location

import app.fieldtick.designsystem.FtAlertDialog
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.data.db.Find
import app.fieldtick.designsystem.FtNavRow
import app.fieldtick.designsystem.FtRowGroup
import app.fieldtick.designsystem.FtRowIcon
import app.fieldtick.geosearch.CoordinateStyle
import app.fieldtick.geosearch.GeoLinkResult
import app.fieldtick.geosearch.LinkSource
import app.fieldtick.geosearch.LocationLinks
import app.fieldtick.geosearch.ReceivedLocation
import app.fieldtick.geosearch.ShortLinkResolver
import app.fieldtick.model.SharingConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/** Opens the "Share location" sheet for a place. Provided by [ShareLocationHost]; a no-op outside the app shell. */
val LocalShareLocation = staticCompositionLocalOf<(ShareLocationRequest) -> Unit> { {} }

/** Holds the share sheet once for the whole app so every screen just calls [LocalShareLocation]. */
@Composable
fun ShareLocationHost(hidden: Boolean = false, content: @Composable () -> Unit) {
    var request by remember { mutableStateOf<ShareLocationRequest?>(null) }
    val open = remember { { r: ShareLocationRequest -> request = r } }
    CompositionLocalProvider(LocalShareLocation provides open) { content() }
    // [hidden]: the app is a picture-in-picture window. The sheet is its own window and would cover the live view; the
    // request is kept and the sheet comes back when the app is full size again.
    if (!hidden) request?.let { ShareLocationSheet(it, onDismiss = { request = null }) }
}

@Composable
fun ShareLocationSheet(request: ShareLocationRequest, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val actions = remember(context) { LocationShareActions(context) }
    val blurSetting by remember(context) { context.app.graph.settings.map { it.sharing.blurMeters } }.collectAsState(SharingConfig.DEFAULT_BLUR_M)
    var exact by remember(request) { mutableStateOf(LocationSharePolicy.defaultExact(request.privacy)) }
    var style by remember { mutableStateOf(actions.lastStyle()) }
    val point = LocationSharePolicy.resolve(request, exact, blurSetting)
    val label = request.label
    val noApp = stringResource(R.string.geo_no_app)
    val copied = stringResource(R.string.geo_copied)
    fun done(ok: Boolean) { if (ok) onDismiss() else Toast.makeText(context, noApp, Toast.LENGTH_SHORT).show() }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.geo_share_title), style = MaterialTheme.typography.titleLarge)
            Column {
                if (!label.isNullOrBlank()) Text(label, style = MaterialTheme.typography.titleMedium)
                Text(LocationLinks.decimal(point.lat, point.lon, point.decimals.coerceIn(2, 6)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (LocationSharePolicy.asksPrecision(request.privacy)) {
                val meters = LocationSharePolicy.approximateMeters(blurSetting)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(selected = exact, onClick = { exact = true }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text(stringResource(R.string.geo_share_exact)) }
                    SegmentedButton(selected = !exact, onClick = { exact = false }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text(stringResource(R.string.geo_share_approx, meters)) }
                }
                Text(
                    stringResource(if (request.privacy == LocationPrivacy.FIND_PRIVATE) R.string.geo_share_private_hint else R.string.geo_share_public_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FtRowGroup {
                row { s -> FtNavRow(stringResource(R.string.geo_open_google), { done(actions.openGoogleMaps(point)) }, shapes = s, leading = { FtRowIcon(Icons.Rounded.Map) }, showChevron = false) }
                if (actions.canNavigate()) {
                    row { s -> FtNavRow(stringResource(R.string.geo_navigate), { done(actions.navigate(point)) }, shapes = s, summary = stringResource(R.string.geo_navigate_summary), leading = { FtRowIcon(Icons.Rounded.NearMe) }, showChevron = false) }
                }
                row { s -> FtNavRow(stringResource(R.string.geo_open_mapy), { done(actions.openMapy(point, label)) }, shapes = s, leading = { FtRowIcon(Icons.Rounded.Map) }, showChevron = false) }
                row { s -> FtNavRow(stringResource(R.string.geo_open_any), { done(actions.openAnyMap(point, label)) }, shapes = s, summary = stringResource(R.string.geo_open_any_summary), leading = { FtRowIcon(Icons.AutoMirrored.Rounded.OpenInNew) }, showChevron = false) }
                row { s -> FtNavRow(stringResource(R.string.geo_share_text), { done(actions.shareText(point, label, style)) }, shapes = s, leading = { FtRowIcon(Icons.Rounded.Share) }, showChevron = false) }
                row { s ->
                    FtNavRow(
                        stringResource(R.string.geo_copy),
                        {
                            val ok = actions.copy(point, style)
                            if (ok) Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
                            done(ok)
                        },
                        shapes = s,
                        leading = { FtRowIcon(Icons.Rounded.ContentCopy) },
                        showChevron = false,
                    )
                }
            }
            Text(stringResource(R.string.geo_format_label), style = MaterialTheme.typography.labelLarge)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val styles = listOf(CoordinateStyle.DECIMAL to R.string.geo_format_decimal, CoordinateStyle.DMS to R.string.geo_format_dms, CoordinateStyle.BOTH to R.string.geo_format_both)
                styles.forEachIndexed { i, (st, res) ->
                    SegmentedButton(selected = style == st, onClick = { style = st; actions.rememberStyle(st) }, shape = SegmentedButtonDefaults.itemShape(i, styles.size)) { Text(stringResource(res)) }
                }
            }
        }
    }
}

/** What the receiving flow asks of the app shell (the shell owns the map, the data and the sweep tool). */
class IncomingLocationHandlers(
    /** Fly the map to the point and pin it. */
    val onShowOnMap: (ReceivedLocation, String) -> Unit,
    val onSaveFind: suspend (ReceivedLocation, String, String) -> Boolean,
    val onPlanSweep: (ReceivedLocation) -> Unit,
    val onClose: () -> Unit,
)

@Composable
fun sourceTitle(source: LinkSource): String = stringResource(
    when (source) {
        LinkSource.GOOGLE_MAPS -> R.string.geo_from_google
        LinkSource.MAPY -> R.string.geo_from_mapy
        LinkSource.OPEN_STREET_MAP -> R.string.geo_from_osm
        LinkSource.OSMAND -> R.string.geo_from_osmand
        LinkSource.PLUS_CODE -> R.string.geo_from_plus
        LinkSource.COORDINATES -> R.string.geo_from_coordinates
        LinkSource.GEO_URI -> R.string.geo_from_geo
        LinkSource.OTHER_MAP -> R.string.geo_from_other
    },
)

@Composable
private fun serviceName(source: LinkSource): String = stringResource(
    when (source) {
        LinkSource.MAPY -> R.string.geo_service_mapy
        LinkSource.OPEN_STREET_MAP -> R.string.geo_service_osm
        else -> R.string.geo_service_google
    },
)

/**
 * A location handed to FieldTick by another app (geo: link, shared text, map link). A short link is only looked up after
 * the user confirms (the one network request of this feature); everything else is read offline.
 */
@Composable
fun IncomingLocationFlow(result: GeoLinkResult, handlers: IncomingLocationHandlers) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var found by remember(result) { mutableStateOf((result as? GeoLinkResult.Found)?.location) }
    var working by remember(result) { mutableStateOf(false) }
    var message by remember(result) {
        mutableStateOf<Int?>(
            when (result) {
                GeoLinkResult.None -> R.string.geo_none
                is GeoLinkResult.Search -> R.string.geo_search_only
                else -> null
            },
        )
    }
    var confirmed by remember(result) { mutableStateOf(false) }
    val searchText = (result as? GeoLinkResult.Search)?.text.orEmpty()
    val unnamed = stringResource(R.string.geo_unnamed)

    found?.let { loc ->
        val title = loc.label ?: unnamed
        LaunchedEffect(loc) { handlers.onShowOnMap(loc, title) }
        ReceivedLocationSheet(loc, handlers, title)
        return
    }
    if (result is GeoLinkResult.ShortLink && !confirmed) {
        FtAlertDialog(
            onDismissRequest = handlers.onClose,
            title = { Text(stringResource(R.string.geo_short_title)) },
            text = { Text(stringResource(R.string.geo_short_body, serviceName(result.source))) },
            confirmButton = { FtDialogConfirmButton(onClick = { confirmed = true }) { Text(stringResource(R.string.geo_short_confirm)) } },
            dismissButton = { FtDialogDismissButton(onClick = handlers.onClose) { Text(stringResource(android.R.string.cancel)) } },
        )
        return
    }
    if (result is GeoLinkResult.ShortLink && confirmed && message == null) {
        LaunchedEffect(result) {
            working = true
            val r = withContext(Dispatchers.IO) { runCatching { ShortLinkResolver().resolve(result.url) }.getOrElse { ShortLinkResolver.Result.Failed(false) } }
            working = false
            when (r) {
                is ShortLinkResolver.Result.Ok -> found = r.location
                is ShortLinkResolver.Result.NoCoordinates -> message = R.string.geo_short_no_coordinates
                is ShortLinkResolver.Result.Failed -> message = if (r.offline) R.string.geo_short_offline else R.string.geo_short_failed
            }
        }
        if (working) {
            FtAlertDialog(
                onDismissRequest = {},
                confirmButton = {},
                title = { Text(stringResource(R.string.geo_short_working)) },
                text = { CircularProgressIndicator() },
            )
        }
        return
    }
    message?.let { m ->
        FtAlertDialog(
            onDismissRequest = handlers.onClose,
            text = { Text(if (m == R.string.geo_search_only) stringResource(m, searchText) else stringResource(m)) },
            confirmButton = { FtDialogConfirmButton(onClick = handlers.onClose) { Text(stringResource(android.R.string.ok)) } },
        )
    }
}

/** "Location from <app>": what to do with a received place. */
@Composable
private fun ReceivedLocationSheet(loc: ReceivedLocation, h: IncomingLocationHandlers, title: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val share = LocalShareLocation.current
    val actions = remember(context) { LocationShareActions(context) }
    val saved = stringResource(R.string.geo_saved)
    val saveFailed = stringResource(R.string.geo_save_failed)
    val copied = stringResource(R.string.geo_copied)
    val from = sourceTitle(loc.source)
    val findName = loc.label ?: stringResource(R.string.ft_map_find_placed)
    val note = from
    ModalBottomSheet(onDismissRequest = h.onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(from, style = MaterialTheme.typography.titleLarge)
            Column {
                loc.label?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                Text(LocationLinks.decimal(loc.lat, loc.lon, 5), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FtRowGroup {
                row { s -> FtNavRow(stringResource(R.string.ft_nav_to), { h.onShowOnMap(loc, title); h.onClose() }, shapes = s, leading = { FtRowIcon(Icons.Rounded.NearMe) }, showChevron = false) }
                row { s ->
                    FtNavRow(
                        stringResource(R.string.geo_save_find),
                        { scope.launch { val ok = h.onSaveFind(loc, findName, note); Toast.makeText(context, if (ok) saved else saveFailed, Toast.LENGTH_SHORT).show() } },
                        shapes = s,
                        leading = { FtRowIcon(Icons.Rounded.Save) },
                        showChevron = false,
                    )
                }
                row { s -> FtNavRow(stringResource(R.string.geo_plan_sweep), { h.onPlanSweep(loc); h.onClose() }, shapes = s, leading = { FtRowIcon(Icons.Rounded.Straighten) }, showChevron = false) }
                row { s ->
                    FtNavRow(
                        stringResource(R.string.geo_copy),
                        {
                            val p = SharedPoint(loc.lat, loc.lon, 0, 5)
                            if (actions.copy(p, actions.lastStyle())) Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
                        },
                        shapes = s,
                        leading = { FtRowIcon(Icons.Rounded.ContentCopy) },
                        showChevron = false,
                    )
                }
                row { s -> FtNavRow(stringResource(R.string.geo_share_title), { share(ShareLocationRequest(loc.lat, loc.lon, loc.label)) }, shapes = s, leading = { FtRowIcon(Icons.Rounded.Share) }, showChevron = false) }
            }
        }
    }
}

/** The Find saved from a received location: private, no dose (nothing was measured there). */
fun findFromReceived(loc: ReceivedLocation, name: String, note: String, wallMs: Long): Find =
    Find(wallMs = wallMs, lat = loc.lat, lon = loc.lon, name = name, note = note)
