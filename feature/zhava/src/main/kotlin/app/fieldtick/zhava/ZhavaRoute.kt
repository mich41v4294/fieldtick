package app.fieldtick.zhava

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.location.LocationTracker
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.toMapPosition
import app.fieldtick.zhava.data.CachingImageLoader
import app.fieldtick.zhava.data.OwnFind
import app.fieldtick.zhava.data.ZhavaApi
import app.fieldtick.zhava.data.ZhavaCache
import app.fieldtick.zhava.data.ZhavaColors
import app.fieldtick.zhava.data.ZhavaImageLoader
import app.fieldtick.zhava.data.ZhavaKind
import app.fieldtick.zhava.data.ZhavaRepository
import app.fieldtick.zhava.ui.LocalZhavaImageLoader
import app.fieldtick.zhava.ui.ZhavaActions
import app.fieldtick.zhava.ui.ZhavaMapScreen
import app.fieldtick.zhava.ui.ZhavaViewModel
import java.io.File

/** Process-wide singletons of the viewer (one cache, one politeness gate for the whole app). */
object ZhavaGraph {
    @Volatile private var repo: ZhavaRepository? = null
    @Volatile private var images: ZhavaImageLoader? = null

    fun repository(context: Context): ZhavaRepository = repo ?: synchronized(this) {
        repo ?: ZhavaRepository(
            ZhavaApi(userAgent = ZhavaApi.userAgent(appVersion(context))),
            ZhavaCache(File(context.applicationContext.cacheDir, "zhava/api")),
        ).also { repo = it }
    }

    fun imageLoader(context: Context): ZhavaImageLoader = images ?: synchronized(this) {
        images ?: CachingImageLoader(
            File(context.applicationContext.cacheDir, "zhava/photos"),
            ZhavaApi.userAgent(appVersion(context)),
        ).also { images = it }
    }

    private fun appVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "0"
}

private const val PREFS = "zhava_viewer"
private const val KEY_INTRO = "intro_seen"

/**
 * The Žhavá místa viewer screen, ready to drop into a navigation graph.
 *
 * @param onNavigateTo "Navigate here": the host shows its navigate-to card on its own map.
 * @param baseMap the user's base map choice (shared styles of feature:map).
 * @param colorScale the app's dose colours (alarm ladder + captured background).
 * @param position the phone position the host already tracks (null → last known fix, else map centre).
 * @param ownFinds the user's finds, for "compare with my finds".
 * @param onOpenOwnFind opens one of [ownFinds] by its id.
 */
@Composable
fun ZhavaRoute(
    onBack: () -> Unit,
    onNavigateTo: (lat: Double, lon: Double, name: String) -> Unit,
    baseMap: BaseMap = BaseMap.TOPO,
    colorScale: DoseColorScale = DoseColorScale(),
    position: MapPosition? = null,
    ownFinds: List<OwnFind> = emptyList(),
    onOpenOwnFind: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val vm: ZhavaViewModel = viewModel(factory = remember { factory(context.applicationContext) })
    val state by vm.state.collectAsStateWithLifecycle()
    val uri = LocalUriHandler.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    var introSeen by remember { mutableStateOf(prefs.getBoolean(KEY_INTRO, false)) }
    // Without a host position, fall back once to the platform's last known fix (no GPS start).
    val fallback = remember {
        runCatching { LocationTracker(context).takeIf { it.hasPermission() }?.lastKnownFix()?.toMapPosition(stale = true) }.getOrNull()
    }
    val pos = position ?: fallback
    LaunchedEffect(pos) { vm.setPosition(pos) }
    LaunchedEffect(ownFinds) { vm.setOwnFinds(ownFinds) }
    val navigate by rememberUpdatedState(onNavigateTo)
    val colors = remember(colorScale) { ZhavaColors(colorScale) }
    val shown = state.copy(showIntro = !introSeen)
    CompositionLocalProvider(LocalZhavaImageLoader provides remember { ZhavaGraph.imageLoader(context) }) {
        ZhavaMapScreen(
            state = shown,
            baseMap = baseMap,
            colors = colors,
            cameraRequests = vm.camera,
            initialCenter = pos?.let { LatLon(it.lat, it.lon) },
            actions = ZhavaActions(
                onBack = onBack,
                onRefresh = { vm.refresh(force = true) },
                onFilter = vm::setFilter,
                onResetFilters = vm::resetFilters,
                onPanel = vm::showPanel,
                onPointClick = { vm.selectPoint(it) },
                onStationClick = { vm.selectStation(it) },
                onRouteClick = { vm.selectRoute(it.id, it) },
                onNearbyClick = { n ->
                    if (n.kind == ZhavaKind.STATION) vm.selectStation(n.id, fly = true) else vm.selectPoint(n.id, fly = true)
                },
                onEmptyMapClick = vm::clearSelection,
                onCloseSelection = vm::clearSelection,
                onRetryDetail = vm::retryDetail,
                onViewport = vm::onViewport,
                onSearchOpen = vm::openSearch,
                onSearchQuery = vm::onSearchQuery,
                onSearchSubmit = vm::submitSearch,
                onSearchClose = vm::closeSearch,
                onSearchRow = vm::selectSearchRow,
                onNavigate = { lat, lon, name -> navigate(lat, lon, name) },
                onOpenUrl = { runCatching { uri.openUri(it) } },
                onOpenOwnFind = onOpenOwnFind,
                onDismissIntro = {
                    introSeen = true
                    prefs.edit().putBoolean(KEY_INTRO, true).apply()
                },
            ),
        )
    }
}

private fun factory(app: Context) = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = ZhavaViewModel(ZhavaGraph.repository(app)) as T
}
