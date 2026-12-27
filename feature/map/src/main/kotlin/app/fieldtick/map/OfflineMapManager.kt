package app.fieldtick.map

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import org.maplibre.android.storage.FileSource
import java.io.File
import kotlin.coroutines.resume

/**
 * Offline areas on top of MapLibre's offline database.
 *
 * - Regions, their tiles and our [RegionMetadata] live in MapLibre's SQLite DB, so they survive
 *   restarts. On start the manager lists them and resumes the ones the user left downloading
 *   (MapLibre itself does not persist the "active" state).
 * - Every download is pre-checked by [OfflinePlanner] (provider tile/byte limits) and guarded at
 *   runtime by a byte cap stored in the metadata.
 * - App-scoped singleton ([get]); all methods must be called on the main thread (MapLibre posts
 *   its callbacks there).
 */
class OfflineMapManager private constructor(private val context: Context) {

    private val offline: OfflineManager
    private val main = Handler(Looper.getMainLooper())
    private val regions = LinkedHashMap<Long, Entry>()

    private class Entry(val region: OfflineRegion, var meta: RegionMetadata?, var ui: OfflineRegionUi)

    private val _state = MutableStateFlow(OfflineRegionsUiState(busy = true))
    val state: StateFlow<OfflineRegionsUiState> = _state.asStateFlow()

    init {
        FieldTickMaps.ensure(context)
        offline = OfflineManager.getInstance(context)
        reload()
    }

    /** Re-reads every region from the database. */
    @MainThread
    fun reload() {
        offline.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                // Keep existing entries (their OfflineRegion wrappers hold FileSource activations
                // that must stay balanced); only add new ids and drop vanished ones.
                val listed = offlineRegions.orEmpty()
                val ids = listed.map { it.id }.toSet()
                val gone = regions.keys.filter { it !in ids }
                for (id in gone) regions.remove(id)?.region?.setObserver(null)
                for (r in listed) if (!regions.containsKey(r.id)) track(r, resumeIfWanted = true)
                publish(busy = false)
            }

            override fun onError(error: String) {
                Log.w(TAG, "list regions: $error")
                publish(busy = false, message = context.getString(R.string.offline_msg_read_failed, error))
            }
        })
    }

    fun estimate(request: OfflineRequest): OfflineEstimate = OfflinePlanner.estimate(request)

    /** Starts a new download. Fails fast (no network) if the estimate is over a provider limit. */
    @MainThread
    suspend fun download(request: OfflineRequest): Result<Long> {
        val est = OfflinePlanner.estimate(request)
        est.blocked?.let {
            val text = OfflineTexts.blocked(context.resources, it)
            publish(message = text)
            return Result.failure(IllegalArgumentException(text))
        }
        val meta = RegionMetadata(
            name = request.name.ifBlank { context.getString(R.string.offline_default_name, regions.size + 1) }.take(80),
            styleId = request.baseMap.styleId,
            bounds = request.bounds,
            minZoom = request.minZoom,
            maxZoom = request.maxZoom,
            createdWallMs = System.currentTimeMillis(),
            wantActive = true,
            estimatedBytes = est.bytes,
            byteGuard = est.byteGuard ?: 0L,
        )
        val definition = OfflineTilePyramidRegionDefinition(
            request.baseMap.styleUrl(request.effectiveLayers, offline = true),
            LatLngBounds.from(request.bounds.north, request.bounds.east, request.bounds.south, request.bounds.west),
            request.minZoom.toDouble(),
            request.maxZoom.toDouble(),
            context.resources.displayMetrics.density,
            false,
        )
        return suspendCancellableCoroutine { cont ->
            offline.createOfflineRegion(definition, meta.encode(), object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    track(offlineRegion, resumeIfWanted = true)
                    publish(message = context.getString(R.string.offline_msg_downloading, meta.name))
                    if (cont.isActive) cont.resume(Result.success(offlineRegion.id))
                }

                override fun onError(error: String) {
                    publish(message = context.getString(R.string.offline_msg_start_failed, error))
                    if (cont.isActive) cont.resume(Result.failure(IllegalStateException(error)))
                }
            })
        }
    }

    @MainThread
    fun pause(id: Long) {
        val e = regions[id] ?: return
        e.region.setDownloadState(OfflineRegion.STATE_INACTIVE)
        updateMeta(e) { it.copy(wantActive = false) }
        e.ui = e.ui.copy(state = if (e.ui.state == RegionState.COMPLETE) RegionState.COMPLETE else RegionState.PAUSED)
        publish()
    }

    @MainThread
    fun resume(id: Long) {
        val e = regions[id] ?: return
        if (e.meta?.limitReached == true) {
            publish(message = context.getString(R.string.offline_msg_limit_resume))
            return
        }
        updateMeta(e) { it.copy(wantActive = true) }
        e.region.setDownloadState(OfflineRegion.STATE_ACTIVE)
        e.ui = e.ui.copy(state = RegionState.DOWNLOADING, lastError = null)
        publish()
    }

    /**
     * Marks every stored resource of the region stale and downloads again (conditional requests, so unchanged tiles
     * are re-validated, not re-fetched). The old data stays usable until it is replaced.
     */
    @MainThread
    fun refresh(id: Long) {
        val e = regions[id] ?: return
        // Show "downloading" at once so callers waiting for COMPLETE do not see the old state.
        e.ui = e.ui.copy(state = RegionState.DOWNLOADING, lastError = null)
        publish()
        e.region.invalidate(object : OfflineRegion.OfflineRegionInvalidateCallback {
            override fun onInvalidate() {
                if (regions[id] !== e) return
                updateMeta(e) { it.copy(wantActive = true, limitReached = false) }
                e.region.setDownloadState(OfflineRegion.STATE_ACTIVE)
            }

            override fun onError(error: String) {
                // Nothing was invalidated: the stored copy is still complete.
                e.ui = e.ui.copy(state = RegionState.COMPLETE)
                publish(message = context.getString(R.string.offline_msg_start_failed, error))
            }
        })
    }

    @MainThread
    fun delete(id: Long) {
        val e = regions[id] ?: return
        e.region.setObserver(null)
        e.region.setDownloadState(OfflineRegion.STATE_INACTIVE)
        e.region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
            override fun onDelete() {
                regions.remove(id)
                publish()
                refreshDatabaseSize()
            }

            override fun onError(error: String) {
                publish(message = context.getString(R.string.offline_msg_delete_failed, error))
            }
        })
    }

    /** Drops cached tiles that are not part of any downloaded area. */
    @MainThread
    fun clearAmbientCache() {
        offline.clearAmbientCache(object : OfflineManager.FileSourceCallback {
            override fun onSuccess() {
                publish(message = context.getString(R.string.offline_msg_cache_cleared))
                refreshDatabaseSize()
            }

            override fun onError(message: String) = publish(message = context.getString(R.string.offline_msg_cache_failed, message))
        })
    }

    @MainThread
    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    /** Sets [OfflineRegionsUiState.visibleAreaEstimate] (call on camera idle with the visible bounds). */
    @MainThread
    fun setVisibleArea(
        baseMap: BaseMap,
        bounds: GeoBounds?,
        zoom: Double,
        lidarEnabled: Boolean = false,
        layers: MapLayerSelection = MapLayerSelection(),
    ) {
        val est = bounds?.takeIf { it.isValid }?.let {
            val minZ = (zoom.toInt() - 4).coerceIn(5, 12)
            val maxZ = OfflinePlanner.suggestMaxZoom(baseMap, it, minZ, lidarEnabled, layers) ?: baseMap.maxUsefulZoom
            OfflinePlanner.estimate(OfflineRequest("", baseMap, it, minZ, maxZ, lidarEnabled, layers))
        }
        _state.update { it.copy(visibleAreaEstimate = est) }
    }

    /** Recomputes the database file size off the main thread. */
    suspend fun refreshDatabaseSizeNow() {
        val size = withContext(Dispatchers.IO) {
            try {
                File(FileSource.getResourcesCachePath(context), DB_FILE).takeIf { it.exists() }?.length()
            } catch (_: Exception) {
                null
            }
        }
        _state.update { it.copy(databaseBytes = size) }
    }

    private fun refreshDatabaseSize() {
        Thread {
            val size = try {
                File(FileSource.getResourcesCachePath(context), DB_FILE).takeIf { it.exists() }?.length()
            } catch (_: Exception) {
                null
            }
            main.post { _state.update { it.copy(databaseBytes = size) } }
        }.apply { isDaemon = true; name = "ft-offline-size" }.start()
    }

    private fun track(r: OfflineRegion, resumeIfWanted: Boolean) {
        if (regions.containsKey(r.id)) return // already tracked (e.g. onCreate raced the initial list)
        val meta = RegionMetadata.decode(r.metadata)
        val entry = Entry(r, meta, initialUi(r, meta))
        regions[r.id] = entry
        r.setDeliverInactiveMessages(true)
        r.setObserver(object : OfflineRegion.OfflineRegionObserver {
            override fun onStatusChanged(status: OfflineRegionStatus) {
                if (regions[r.id] === entry) onStatus(entry, status)
            }

            override fun onError(error: OfflineRegionError) {
                // Connection/server errors are retried by MapLibre; just surface the latest one.
                entry.ui = entry.ui.copy(lastError = "${error.reason}: ${error.message}")
                publish()
            }

            override fun mapboxTileCountLimitExceeded(limit: Long) {
                stopForLimit(entry)
            }
        })
        r.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
            override fun onStatus(status: OfflineRegionStatus?) {
                if (status == null || regions[r.id] !== entry) return
                onStatus(entry, status)
                // Re-read the entry's *current* metadata: a pause/delete may have happened meanwhile.
                val now = entry.meta
                if (regions[r.id] !== entry) return
                if (resumeIfWanted && !status.isComplete && now?.wantActive == true && !now.limitReached) {
                    r.setDownloadState(OfflineRegion.STATE_ACTIVE)
                    entry.ui = entry.ui.copy(state = RegionState.DOWNLOADING)
                    publish()
                }
            }

            override fun onError(error: String?) {
                Log.w(TAG, "status ${r.id}: $error")
            }
        })
    }

    private fun onStatus(entry: Entry, s: OfflineRegionStatus) {
        val guard = entry.meta?.byteGuard ?: 0L
        // Tiles only: glyphs/sprites/style are shared between regions and also counted as "completed"
        // when they were already in the database.
        if (!s.isComplete && guard > 0 && s.completedTileSize > guard) {
            stopForLimit(entry)
            return
        }
        val state = when {
            s.isComplete -> RegionState.COMPLETE
            entry.meta?.limitReached == true -> RegionState.LIMIT_REACHED
            s.downloadState == OfflineRegion.STATE_ACTIVE -> RegionState.DOWNLOADING
            else -> RegionState.PAUSED
        }
        entry.ui = entry.ui.copy(
            state = state,
            completedBytes = s.completedResourceSize,
            completedResources = s.completedResourceCount,
            requiredResources = s.requiredResourceCount,
            requiredPrecise = s.isRequiredResourceCountPrecise,
            lastError = if (state == RegionState.COMPLETE) null else entry.ui.lastError,
        )
        if (s.isComplete) {
            entry.region.setDownloadState(OfflineRegion.STATE_INACTIVE)
            if (entry.meta?.wantActive == true) updateMeta(entry) { it.copy(wantActive = false) }
            refreshDatabaseSize()
        }
        publish()
    }

    private fun stopForLimit(entry: Entry) {
        if (entry.ui.state == RegionState.LIMIT_REACHED) return
        entry.region.setDownloadState(OfflineRegion.STATE_INACTIVE)
        updateMeta(entry) { it.copy(wantActive = false, limitReached = true) }
        entry.ui = entry.ui.copy(state = RegionState.LIMIT_REACHED)
        publish(message = context.getString(R.string.offline_msg_limit_stopped, entry.ui.name))
    }

    private fun updateMeta(entry: Entry, f: (RegionMetadata) -> RegionMetadata) {
        val m = entry.meta ?: return
        val next = f(m)
        entry.meta = next
        entry.region.updateMetadata(next.encode(), object : OfflineRegion.OfflineRegionUpdateMetadataCallback {
            override fun onUpdate(metadata: ByteArray) = Unit
            override fun onError(error: String) { Log.w(TAG, "metadata ${entry.region.id}: $error") }
        })
    }

    private fun initialUi(r: OfflineRegion, meta: RegionMetadata?): OfflineRegionUi {
        val def = r.definition as? OfflineTilePyramidRegionDefinition
        val bounds = meta?.bounds ?: def?.bounds?.let { GeoBounds(it.latitudeSouth, it.longitudeWest, it.latitudeNorth, it.longitudeEast) }
        return OfflineRegionUi(
            id = r.id,
            name = meta?.name ?: context.getString(R.string.offline_unnamed, r.id.toInt()),
            baseMap = meta?.styleId?.let { BaseMap.byStyleId(it) } ?: BaseMap.entries.firstOrNull { it.styleUrl == def?.styleURL },
            bounds = bounds,
            minZoom = meta?.minZoom ?: def?.minZoom?.toInt() ?: 0,
            maxZoom = meta?.maxZoom ?: def?.maxZoom?.toInt() ?: 0,
            createdWallMs = meta?.createdWallMs ?: 0L,
            state = if (meta?.limitReached == true) RegionState.LIMIT_REACHED else RegionState.PAUSED,
            completedBytes = 0,
            completedResources = 0,
            requiredResources = 0,
            requiredPrecise = false,
            estimatedBytes = meta?.estimatedBytes ?: 0L,
        )
    }

    private fun publish(busy: Boolean? = null, message: String? = null) {
        val list = regions.values.map { it.ui }.sortedByDescending { it.createdWallMs }
        _state.update { it.copy(regions = list, busy = busy ?: it.busy, message = message ?: it.message) }
    }

    companion object {
        private const val TAG = "OfflineMapManager"
        private const val DB_FILE = "mbgl-offline.db"

        @SuppressLint("StaticFieldLeak") // application context only
        @Volatile
        private var instance: OfflineMapManager? = null

        @MainThread
        fun get(context: Context): OfflineMapManager =
            instance ?: synchronized(this) { instance ?: OfflineMapManager(context.applicationContext).also { instance = it } }
    }
}
