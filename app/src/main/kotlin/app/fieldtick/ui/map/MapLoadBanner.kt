package app.fieldtick.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.R
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtBannerAction
import app.fieldtick.designsystem.FtTone
import app.fieldtick.feedback.BugReportSheet
import app.fieldtick.map.BaseMap
import app.fieldtick.map.OfflineMapManager
import app.fieldtick.map.OfflineRegionUi
import app.fieldtick.model.MapStyle
import app.fieldtick.map.RegionState
import app.fieldtick.map.ui.SurveyMapController
import kotlinx.coroutines.flow.MutableStateFlow
import app.fieldtick.map.OfflineRegionsUiState

/**
 * Over the map while the base map cannot be drawn (style or tiles failed, typically no network): says so, and offers the
 * way out. "Use offline pack" shows only when a downloaded pack covers the middle of the view.
 */
@Composable
internal fun MapLoadBanner(
    controller: SurveyMapController,
    modifier: Modifier = Modifier,
    currentBaseMap: BaseMap? = null,
    onUseBaseMap: (MapStyle) -> Unit = {},
) {
    val context = LocalContext.current
    val manager = remember { runCatching { OfflineMapManager.get(context.applicationContext) }.getOrNull() }
    val none = remember { MutableStateFlow(OfflineRegionsUiState()) }
    val regions by (manager?.state ?: none).collectAsStateWithLifecycle()
    val center = controller.viewport?.center
    val pack = center?.let { OfflinePackChoice.pick(regions.regions, it, currentBaseMap) }
    var report by remember { mutableStateOf(false) }
    // A pack of the style on screen is already served when the device is offline; a pack of another style needs the switch.
    val otherStyle = pack != null && OfflinePackChoice.otherStyle(pack, currentBaseMap)
    val useOffline = if (pack != null && (otherStyle || (!controller.forcedOffline && !controller.deviceOffline))) {
        FtBannerAction(stringResource(R.string.ft_map_load_use_pack)) {
            if (otherStyle) pack.baseMap?.let { onUseBaseMap(it.mapStyle) }
            controller.useOfflineData()
        }
    } else null
    FtBanner(
        message = stringResource(
            when {
                !(controller.forcedOffline || controller.deviceOffline) -> R.string.ft_map_load_problem
                // Blaming "the offline packs" is wrong when none was ever downloaded (QA pass 1): say what is missing instead.
                regions.regions.none { it.state == RegionState.COMPLETE } -> R.string.ft_map_load_problem_no_packs
                else -> R.string.ft_map_load_problem_offline
            },
        ),
        modifier = modifier,
        tone = FtTone.Warn,
        actionLabel = stringResource(R.string.ft_map_load_retry),
        onAction = { controller.retryLoad() },
        secondaryActions = listOfNotNull(useOffline, FtBannerAction(stringResource(R.string.ft_map_load_report)) { report = true }),
    )
    if (report) BugReportSheet({ report = false })
}

/** Which downloaded pack the banner offers: one that covers the view, the pack of the style on screen first. */
internal object OfflinePackChoice {
    fun pick(regions: List<OfflineRegionUi>, center: app.fieldtick.map.LatLon, current: BaseMap?): OfflineRegionUi? {
        val covering = regions.filter { it.state == RegionState.COMPLETE && it.bounds?.contains(center) == true }
        return covering.firstOrNull { it.baseMap == current } ?: covering.firstOrNull { it.baseMap != null } ?: covering.firstOrNull()
    }

    /** Using [pack] means switching to its style. */
    fun otherStyle(pack: OfflineRegionUi, current: BaseMap?): Boolean = pack.baseMap != null && pack.baseMap != current
}
