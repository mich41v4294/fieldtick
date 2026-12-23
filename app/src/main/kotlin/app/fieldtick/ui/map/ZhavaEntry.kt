package app.fieldtick.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.zhava.ZhavaRoute
import app.fieldtick.zhava.data.OwnFind

/**
 * The Žhavá místa viewer (feature:zhava) fed with what the Map tab already knows: base map, dose
 * colours (alarm ladder + captured background), phone position and the user's finds.
 */
@Composable
fun ZhavaEntry(onBack: () -> Unit, onNavigateTo: (Double, Double, String) -> Unit, onOpenFind: (Long) -> Unit) {
    val vm = mapViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val finds = remember(state.finds) {
        state.finds.map { OwnFind(it.id, it.lat, it.lon, it.title, it.doseRateMicroSvH) }
    }
    ZhavaRoute(
        onBack = onBack,
        onNavigateTo = onNavigateTo,
        baseMap = state.baseMap,
        colorScale = state.colorScale,
        position = state.position,
        ownFinds = finds,
        onOpenOwnFind = { id -> id.toLongOrNull()?.let(onOpenFind) },
    )
}
