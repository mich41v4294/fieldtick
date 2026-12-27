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
import app.fieldtick.map.OfflineMapManager
import app.fieldtick.map.RegionState
import app.fieldtick.map.ui.SurveyMapController
import kotlinx.coroutines.flow.MutableStateFlow
import app.fieldtick.map.OfflineRegionsUiState

/**
 * Over the map while the base map cannot be drawn (style or tiles failed, typically no network): says so, and offers the
 * way out. "Use offline pack" shows only when a downloaded pack covers the middle of the view.
 */
@Composable
internal fun MapLoadBanner(controller: SurveyMapController, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val manager = remember { runCatching { OfflineMapManager.get(context.applicationContext) }.getOrNull() }
    val none = remember { MutableStateFlow(OfflineRegionsUiState()) }
    val regions by (manager?.state ?: none).collectAsStateWithLifecycle()
    val center = controller.viewport?.center
    val packCovers = center != null && regions.regions.any { it.state == RegionState.COMPLETE && it.bounds?.contains(center) == true }
    var report by remember { mutableStateOf(false) }
    val useOffline = if (packCovers && !controller.forcedOffline) {
        FtBannerAction(stringResource(R.string.ft_map_load_use_pack)) { controller.useOfflineData() }
    } else null
    FtBanner(
        message = stringResource(if (controller.forcedOffline) R.string.ft_map_load_problem_offline else R.string.ft_map_load_problem),
        modifier = modifier,
        tone = FtTone.Warn,
        actionLabel = stringResource(R.string.ft_map_load_retry),
        onAction = { controller.retryLoad() },
        secondaryActions = listOfNotNull(useOffline, FtBannerAction(stringResource(R.string.ft_map_load_report)) { report = true }),
    )
    if (report) BugReportSheet({ report = false })
}
