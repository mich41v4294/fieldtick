package app.fieldtick.ui.offlinepack

import android.content.Context
import app.fieldtick.R
import app.fieldtick.community.CommunityGraph
import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.Capability
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.valueOrNull
import app.fieldtick.map.FieldTickMaps
import app.fieldtick.map.OfflineMapManager
import app.fieldtick.map.OfflineRequest
import app.fieldtick.map.RegionState
import app.fieldtick.map.pack.HostPolicy
import app.fieldtick.map.pack.OfflinePack
import app.fieldtick.map.pack.PackActivity
import app.fieldtick.map.pack.PackItemKind
import app.fieldtick.map.pack.PackPlan
import app.fieldtick.map.pack.PackPlanner
import app.fieldtick.map.pack.PackPorts
import app.fieldtick.map.pack.PackRequest
import app.fieldtick.map.pack.PackRunner
import app.fieldtick.map.pack.PackStore
import app.fieldtick.map.pack.PoliteHostInterceptor
import app.fieldtick.map.pack.SkipReason
import app.fieldtick.map.pack.StepResult
import app.fieldtick.map.pack.StepState
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.terrain.DemCache
import app.fieldtick.terrain.DemFailure
import app.fieldtick.terrain.DemFetcher
import app.fieldtick.terrain.DemLoad
import app.fieldtick.terrain.TerrainRepository
import app.fieldtick.ui.map.CommunitySources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.util.UUID

/** Process-wide access to the pack list and the controller. */
object OfflinePacks {
    @Volatile private var controller: OfflinePackController? = null

    fun storeFile(context: Context) = File(context.applicationContext.filesDir, "offline_packs.json")

    fun controller(context: Context): OfflinePackController =
        controller ?: synchronized(this) { controller ?: OfflinePackController(context.applicationContext).also { controller = it } }

    /** Keys of the elevation copies kept for packs (not trimmed, found by the sweep planner). */
    fun demKeys(context: Context): List<String> = PackStore(storeFile(context)).demKeys()
}

/**
 * Creates, runs, pauses, updates and deletes offline packs. The work itself is done by the engines that already exist:
 * the MapLibre offline region (tiles, incl. the allowed LiDAR/terrain overlays), the terrain repository (elevation for
 * the sweep planner) and the community loaders (cached lists). Everything starts from a user action; nothing is
 * downloaded in the background by itself except resuming a pack that was running when the app stopped.
 */
class OfflinePackController(private val app: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = PackStore(OfflinePacks.storeFile(app))
    private val jobs = HashMap<String, Job>()

    private val _packs = MutableStateFlow(store.all())
    val packs: StateFlow<List<OfflinePack>> = _packs.asStateFlow()
    private val _running = MutableStateFlow<Set<String>>(emptySet())
    val running: StateFlow<Set<String>> = _running.asStateFlow()
    private val _message = MutableStateFlow<Int?>(null)

    /** A one-shot string resource to show as a snackbar. */
    val message: StateFlow<Int?> = _message.asStateFlow()
    fun consumeMessage() { _message.value = null }

    private val demCache by lazy { DemCache(File(app.filesDir, "terrain")) }
    private val demRepo by lazy {
        val client = OkHttpClient.Builder()
            .addInterceptor(PoliteHostInterceptor(HostPolicy(minIntervalMs = 300, maxConcurrent = 1), isActive = { PackActivity.active }))
            .build()
        TerrainRepository(demCache, DemFetcher(client, FieldTickMaps.defaultUserAgent(app)))
    }

    init {
        // A pack that was downloading when the process ended continues; paused, finished and failed ones wait for the user.
        store.all().filter { !it.complete && !it.paused && it.steps.any { s -> s.state == StepState.RUNNING } }.forEach { start(it.id) }
    }

    /** Names of the community layers the user has switched on. */
    fun communityLayers(): List<String> {
        val prefs = CommunityGraph.prefs(app)
        return CommunitySources.all(app).filter { prefs.enabled(it.info.id, it.info.enabledByDefault) }.map { it.info.displayName }
    }

    fun plan(request: PackRequest): PackPlan = PackPlanner.plan(request, communityLayers())

    /** Saves a new pack for [request] and starts it. Returns null when the plan is not allowed. */
    fun create(request: PackRequest): String? {
        val plan = plan(request)
        if (!plan.allowed) return null
        val id = UUID.randomUUID().toString().take(8)
        store.upsert(OfflinePack.create(id, request, plan, System.currentTimeMillis()))
        publish()
        start(id)
        return id
    }

    fun start(id: String) {
        if (jobs[id]?.isActive == true) return
        _running.update { it + id }
        jobs[id] = scope.launch {
            try {
                PackRunner(store, Ports()).run(id)
            } catch (_: CancellationException) {
                // paused: the runner has stored the state
            } finally {
                _running.update { it - id }
                publish()
            }
        }
        publish()
    }

    fun pause(id: String) {
        jobs[id]?.cancel()
    }

    fun refresh(id: String) {
        store.update(id) { it.forRefresh(System.currentTimeMillis()) }
        publish()
        start(id)
    }

    fun delete(id: String) {
        val pack = store.get(id) ?: return
        jobs.remove(id)?.cancel()
        scope.launch {
            withContext(NonCancellable) {
                pack.regionId?.let { rid -> withContext(Dispatchers.Main) { runCatching { OfflineMapManager.get(app).delete(rid) } } }
                // A saved area's elevation also serves that area's own plan; it goes with the area.
                if (pack.savedAreaId == null) demCache.delete(pack.demKey)
                store.delete(id)
                publish()
            }
        }
    }

    /** Bytes the packs hold on the device (tiles as reported by the map engine, elevation, ...). */
    fun totalBytes(): Long = store.totalBytes()

    private fun publish() { _packs.value = store.all() }

    private inner class Ports : PackPorts {
        override suspend fun mapTiles(pack: OfflinePack, onRegion: (Long) -> Unit): StepResult = withContext(Dispatchers.Main) {
            val manager = try { OfflineMapManager.get(app) } catch (e: Throwable) { return@withContext StepResult.Failed(e.message ?: "map engine", retryable = false) }
            manager.state.first { !it.busy }
            val baseMap = pack.baseMap ?: return@withContext StepResult.Failed("unknown base map", retryable = false)
            fun region(id: Long) = manager.state.map { s -> s.regions.firstOrNull { it.id == id } }
            var id = pack.regionId?.takeIf { rid -> manager.state.value.regions.any { it.id == rid } }
            if (id == null) {
                val request = OfflineRequest(app.getString(R.string.offline_pack_region_name, pack.name), baseMap, pack.bounds, pack.minZoom, pack.maxZoom, layers = pack.layers)
                id = manager.download(request).getOrElse { return@withContext StepResult.Failed(it.message ?: "download", retryable = false) }
                onRegion(id)
                // The region reports "paused" until its first status arrives; wait for it to start.
                withTimeoutOrNull(20_000) { region(id).first { it == null || it.state != RegionState.PAUSED } }
            } else {
                onRegion(id)
                val ui = manager.state.value.regions.first { it.id == id }
                if (ui.state == RegionState.LIMIT_REACHED && !pack.refreshing) {
                    return@withContext StepResult.Failed(app.getString(R.string.offline_pack_err_limit), retryable = false)
                }
                when {
                    pack.refreshing -> manager.refresh(id)
                    ui.state != RegionState.COMPLETE -> manager.resume(id)
                }
            }
            val finished = try {
                region(id).first { it == null || it.state == RegionState.COMPLETE || it.state == RegionState.LIMIT_REACHED || it.state == RegionState.PAUSED }
            } catch (e: CancellationException) {
                withContext(NonCancellable) { manager.pause(id) }
                throw e
            }
            when {
                finished == null -> StepResult.Failed("region removed", retryable = false)
                finished.state == RegionState.COMPLETE -> StepResult.Done(finished.completedBytes)
                finished.state == RegionState.LIMIT_REACHED -> StepResult.Failed(app.getString(R.string.offline_pack_err_limit), retryable = false)
                else -> StepResult.Failed(app.getString(R.string.offline_pack_err_paused), retryable = false)
            }
        }

        override suspend fun dem(pack: OfflinePack): StepResult {
            val b = pack.bounds
            val polygon = GeoPolygon(listOf(GeoPoint(b.south, b.west), GeoPoint(b.south, b.east), GeoPoint(b.north, b.east), GeoPoint(b.north, b.west)))
            val r = runInterruptible(Dispatchers.IO) { demRepo.load(pack.demKey, polygon, fetchOnline = true, refresh = pack.refreshing) }
            return when (r) {
                is DemLoad.Ok -> StepResult.Done(demCache.sizeOf(pack.demKey), r.info.label)
                is DemLoad.Failed -> when (r.reason) {
                    DemFailure.NO_NETWORK -> StepResult.Failed(app.getString(R.string.offline_pack_err_network))
                    DemFailure.TOO_LARGE, DemFailure.BAD_AREA -> StepResult.Skipped(SkipReason.AREA_TOO_LARGE)
                    DemFailure.NO_DATA -> StepResult.Skipped(SkipReason.NO_COVERAGE)
                }
                DemLoad.NeedsNetwork -> StepResult.Failed(app.getString(R.string.offline_pack_err_network))
            }
        }

        override suspend fun community(pack: OfflinePack): StepResult {
            val prefs = CommunityGraph.prefs(app)
            val sources = CommunitySources.all(app).filter { prefs.enabled(it.info.id, it.info.enabledByDefault) }
            if (sources.isEmpty()) return StepResult.Skipped(SkipReason.NOT_REQUESTED)
            val force = pack.refreshing
            val parts = ArrayList<String>()
            var offline = false
            for (s in sources) {
                val area = if (s.info.coverage is Coverage.Bulk) null else AreaQuery(pack.bounds, VIEW_ZOOM)
                var count = 0
                // Only lists the viewer already loads (whole list / stations / routes in the box), never per-item details.
                val points = s.points(area, force)
                points.valueOrNull()?.let { count += it.data.size } ?: run { offline = true }
                if (s.info.has(Capability.STATIONS)) s.stations(force).valueOrNull()?.let { count += it.data.size }
                if (s.info.has(Capability.ROUTES)) s.routesIn(pack.bounds, VIEW_ZOOM, force).valueOrNull()?.let { count += it.data.size }
                parts += "${s.info.displayName} · $count"
            }
            return if (offline && parts.isEmpty()) StepResult.Failed(app.getString(R.string.offline_pack_err_network)) else StepResult.Done(0, parts.joinToString("; "))
        }
    }

    private companion object {
        const val VIEW_ZOOM = 12.0
    }
}
