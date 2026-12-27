package app.fieldtick.ui.map

import android.content.Context
import app.fieldtick.map.FieldTickMaps
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.terrain.ElevationSamplesCodec
import app.fieldtick.terrain.DemCache
import app.fieldtick.model.terrain.TerrainKind
import app.fieldtick.terrain.DemFailure
import app.fieldtick.terrain.DemFetcher
import app.fieldtick.terrain.DemLoad
import app.fieldtick.terrain.TerrainRepository
import app.fieldtick.ui.offlinepack.OfflinePacks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The plan preview's elevation: the copy kept on the phone for the area (works without signal), fetched when the user presses
 * "Get elevation for this area" (a national model where one is verified, else coarse worldwide terrain tiles), with the
 * altitudes of a walked boundary as the fallback. Files live in `filesDir/terrain`, not the cache directory, so the system
 * cannot clear them before a field day.
 */
internal class DemTerrainSource(context: Context) : TerrainSource {
    private val appContext = context.applicationContext
    private val repo: TerrainRepository by lazy {
        val app = context.applicationContext
        val cache = DemCache(File(app.filesDir, "terrain")).also { it.trim(MAX_CACHE_BYTES, keep = OfflinePacks.demKeys(app).toSet()) }
        TerrainRepository(cache, DemFetcher.create(FieldTickMaps.defaultUserAgent(app)))
    }

    override suspend fun cached(areaId: Long, polygon: GeoPolygon, walkSamples: String?): TerrainLoad = withContext(Dispatchers.IO) {
        when (val r = repo.load(key(areaId), polygon, ElevationSamplesCodec.decode(walkSamples), fetchOnline = false)) {
            is DemLoad.Ok -> r.toLoad(null)
            // Nothing for this area itself: an offline pack made for a bigger area may hold its elevation.
            DemLoad.NeedsNetwork, is DemLoad.Failed -> fromPacks(polygon) ?: TerrainLoad(null, null)
        }
    }

    /**
     * The source chain, one source per area: the copy on the phone, a national model, coarse worldwide tiles (all inside
     * [TerrainRepository] and only now that the user asked), then the user's own walks. The walks are looked at last, so a failed
     * fetch can still be reported ([TerrainLoad.failure]) while the plan falls back to them.
     */
    override suspend fun fetch(areaId: Long, polygon: GeoPolygon, walkSamples: String?, onProgress: (String) -> Unit): TerrainLoad = withContext(Dispatchers.IO) {
        val walks = ElevationSamplesCodec.decode(walkSamples)
        val online = repo.load(key(areaId), polygon, emptyList(), fetchOnline = true, onProgress = onProgress)
        if (online is DemLoad.Ok) return@withContext online.toLoad(null)
        val failure = when ((online as? DemLoad.Failed)?.reason) {
            DemFailure.TOO_LARGE -> ElevationFailure.TOO_LARGE
            DemFailure.NO_DATA, DemFailure.BAD_AREA -> ElevationFailure.NO_DATA
            DemFailure.NO_NETWORK, null -> ElevationFailure.OFFLINE
        }
        when (val own = repo.load(key(areaId), polygon, walks, fetchOnline = false)) {
            is DemLoad.Ok -> own.toLoad(failure)
            else -> TerrainLoad(null, null, failure)
        }
    }

    private fun DemLoad.Ok.toLoad(failure: ElevationFailure?) = TerrainLoad(grid, info, failure, savedOnDevice = info.kind != TerrainKind.WALKS)

    /** Forgets the elevation copy of a deleted area. */
    override fun forget(areaId: Long) { repo.delete(key(areaId)) }

    private fun fromPacks(polygon: GeoPolygon): TerrainLoad? {
        for (k in OfflinePacks.demKeys(appContext)) {
            val r = repo.load(k, polygon, emptyList(), fetchOnline = false)
            if (r is DemLoad.Ok) return r.toLoad(null)
        }
        return null
    }

    private fun key(areaId: Long) = "area-$areaId"

    private companion object {
        const val MAX_CACHE_BYTES = 150L * 1024 * 1024
    }
}
