package app.fieldtick.ui.map

import app.fieldtick.data.db.CustomMapLayerInfo
import app.fieldtick.export.ExportFormatException
import app.fieldtick.export.GpxAreas
import app.fieldtick.export.GpxReader
import app.fieldtick.export.layerindex.LayerIndex
import app.fieldtick.export.layerindex.LayerIndexBuilder
import app.fieldtick.map.IndexedCustomLayer
import app.fieldtick.map.IndexingLayer
import app.fieldtick.model.CustomMapLayer
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext

/**
 * What the map should draw for the visible custom layers: small layers as parsed models ([layers]), big ones served
 * from their on-disk spatial index ([indexed]), layers whose index is still being built ([indexing], with progress)
 * and the names of those that really failed ([failedNames]).
 */
data class CustomLayerSet(
    val layers: List<CustomMapLayer> = emptyList(),
    val failedNames: List<String> = emptyList(),
    val indexed: List<IndexedCustomLayer> = emptyList(),
    val indexing: List<IndexingLayer> = emptyList(),
    /** Per stored-layer id: the areas of the loaded layer. Layers still loading or failed are absent. */
    val areaCounts: Map<Long, LoadedAreas> = emptyMap(),
)

/** [count] areas (closed rings) in a loaded layer, which was loaded with the areas import option set to [imported]. */
data class LoadedAreas(val count: Int, val imported: Boolean)

/**
 * Loads persisted custom layers for the map without ever blocking the main thread and without letting one bad
 * layer take the others down.
 *
 * - A **small** layer (file up to [bigLayerBytes], within [MAX_DRAWN_POINTS] points) is parsed on [dispatcher]
 *   from its payload file (streamed, never a BLOB) into a model, cached by (id, content hash, file) so toggling
 *   another layer does not parse a 40 MB file again.
 * - A **big** layer (larger file, or one that exceeds [MAX_DRAWN_POINTS]) is never held in memory: on its first
 *   display a spatial index (see `LayerIndexBuilder`) is built once from the file, off the main thread with
 *   progress, into [indexDir] (outside `filesDir`, so it is neither backed up nor swept as an orphan payload).
 *   Later sessions just memory-map it, so a million-point layer costs no heap and opens instantly. Builds run in
 *   a loader-owned scope, one per layer key, so a visibility toggle that cancels the current load does not restart
 *   a half-built index.
 * - Real errors - missing file, malformed or oversized XML, running out of memory - are reported by layer name.
 */
class CustomLayerLoader(
    private val fileOf: (CustomMapLayerInfo) -> File?,
    private val parse: (InputStream) -> CustomMapLayer = { GpxReader.readForMap(it, maxPoints = MAX_DRAWN_POINTS).layer },
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** Where indexes live; null disables indexing (big layers then fail like before). */
    private val indexDir: File? = null,
    private val bigLayerBytes: Long = BIG_LAYER_BYTES,
    /** Per layer: show closed rings as areas (see `GpxAreas`); changing it rebuilds that layer. */
    private val importAreasOf: (CustomMapLayerInfo) -> Boolean = { true },
) {
    private class Entry(val key: String, val layer: CustomMapLayer?)

    private val cache = HashMap<Long, Entry>()

    // Indexed layers: one single-flight build per layer key; readers are memory maps.
    private class IndexJob(val key: String, val result: Deferred<LayerIndex?>)

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val jobs = HashMap<Long, IndexJob>()
    private val progress = MutableStateFlow<Map<Long, Float>>(emptyMap())

    /** Final state: waits for every index build that is needed. */
    suspend fun load(infos: List<CustomMapLayerInfo>): CustomLayerSet {
        var last = CustomLayerSet()
        loadProgressive(infos) { last = it }
        return last
    }

    /**
     * Like [load] but reports early: first everything that is ready (small layers, already indexed layers) with the
     * layers still being indexed listed in [CustomLayerSet.indexing], then again on every progress step and
     * completion. [emit] may be called from different coroutines but never concurrently.
     */
    suspend fun loadProgressive(infos: List<CustomMapLayerInfo>, emit: suspend (CustomLayerSet) -> Unit) {
        sweep(infos)
        val visible = infos.filter { it.visible }
        synchronized(cache) { cache.keys.retainAll(visible.map { it.id }.toSet()) }

        class Slot(val info: CustomMapLayerInfo, val layer: CustomMapLayer?, val job: IndexJob?, val imported: Boolean)
        val slots = ArrayList<Slot>(visible.size)
        for (info in visible) {
            if (indexDir != null && info.sizeBytes > bigLayerBytes) {
                slots += Slot(info, null, indexJobFor(info), importAreasOf(info))
                continue
            }
            val key = keyOf(info)
            val cached = synchronized(cache) { cache[info.id]?.takeIf { it.key == key } }
            val outcome = if (cached != null) Outcome(cached.layer, false) else loadOne(info).also { r ->
                if (!r.tooBig) synchronized(cache) { cache[info.id] = Entry(key, r.layer) }
            }
            slots += if (outcome.tooBig && indexDir != null) Slot(info, null, indexJobFor(info), importAreasOf(info)) else Slot(info, outcome.layer, null, importAreasOf(info))
        }

        val lock = Mutex()
        suspend fun publish() = lock.withLock {
            val layers = ArrayList<CustomMapLayer>()
            val indexed = ArrayList<IndexedCustomLayer>()
            val indexing = ArrayList<IndexingLayer>()
            val failed = ArrayList<String>()
            val areaCounts = HashMap<Long, LoadedAreas>()
            val progressNow = progress.value
            for (slot in slots) {
                val label = slot.info.name.ifBlank { slot.info.sourceLabel }
                val job = slot.job
                when {
                    job == null -> slot.layer?.let { layers += it; areaCounts[slot.info.id] = LoadedAreas(it.areas.size, slot.imported) } ?: run { failed += label }
                    job.result.isCompleted && !job.result.isCancelled -> {
                        val index = job.result.getCompleted()
                        if (index != null) { indexed += IndexedCustomLayer(slot.info.id, label, index); areaCounts[slot.info.id] = LoadedAreas(index.areaCount, slot.imported) } else failed += label
                    }
                    else -> indexing += IndexingLayer(slot.info.id, label, progressNow[slot.info.id] ?: 0f)
                }
            }
            emit(CustomLayerSet(layers, failed, indexed, indexing, areaCounts))
        }
        // Taken before the first publish: a job that completes in between is then still joined and published again
        // (taken after, it would stay listed as indexing in the last emitted set).
        val pending = slots.mapNotNull { it.job }.filter { !it.result.isCompleted }
        publish()
        if (pending.isEmpty()) return
        coroutineScope {
            val ticker = launch { progress.collect { publish() } }
            for (job in pending) {
                job.result.join()
                publish()
            }
            ticker.cancel()
        }
        publish()
    }

    private fun keyOf(info: CustomMapLayerInfo) = "${info.contentHash}|${info.fileName}|${info.sizeBytes}|a${if (importAreasOf(info)) 1 else 0}"

    private fun indexFile(info: CustomMapLayerInfo): File =
        File(indexDir, "ix-${info.contentHash.filter { it.isLetterOrDigit() }.take(40)}-${info.sizeBytes}-a${if (importAreasOf(info)) 1 else 0}-v${LayerIndexBuilder.VERSION}.ftidx")

    /** The (single) build or open of [info]'s index; an existing valid index file is simply mapped. */
    private fun indexJobFor(info: CustomMapLayerInfo): IndexJob = synchronized(jobs) {
        val key = keyOf(info)
        jobs[info.id]?.takeIf { it.key == key && !it.result.isCancelled }?.let { return it }
        val job = IndexJob(key, scope.async { openOrBuild(info) })
        jobs[info.id] = job
        job
    }

    private suspend fun openOrBuild(info: CustomMapLayerInfo): LayerIndex? {
        val source = fileOf(info)?.takeIf { it.isFile } ?: return null
        val target = indexFile(info)
        return try {
            if (LayerIndexBuilder.isCurrent(target, source.length())) LayerIndex.open(target)?.let { return it }
            val ctx = coroutineContext
            source.inputStream().buffered(256 * 1024).use { input ->
                LayerIndexBuilder.build(
                    input, source.length(), target,
                    progress = { p -> progress.update { it + (info.id to p) } },
                    checkCancelled = { ctx.ensureActive() },
                    importAreas = importAreasOf(info),
                )
            }
            LayerIndex.open(target)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        } finally {
            progress.update { it - info.id }
        }
    }

    /** Cancels builds of layers that are gone and deletes index files nothing refers to any more. */
    private fun sweep(all: List<CustomMapLayerInfo>) {
        val dir = indexDir ?: return
        val liveKeys = all.associate { it.id to keyOf(it) }
        synchronized(jobs) {
            val iterator = jobs.iterator()
            while (iterator.hasNext()) {
                val (id, job) = iterator.next()
                if (liveKeys[id] != job.key) {
                    job.result.cancel()
                    iterator.remove()
                }
            }
        }
        val keep = all.map { indexFile(it).name }.toSet()
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f.name.startsWith("ix-") && keep.none { f.name == it || f.name.startsWith("$it.") }) f.delete()
        }
    }

    private class Outcome(val layer: CustomMapLayer?, val tooBig: Boolean)

    private suspend fun loadOne(info: CustomMapLayerInfo): Outcome {
        val file = fileOf(info)?.takeIf { it.isFile } ?: return Outcome(null, false)
        return try {
            withContext(dispatcher) {
                val job = coroutineContext[Job]!!
                // Lets a newer layer list abandon a parse that is still streaming a large file.
                Outcome(GpxAreas.apply(file.inputStream().use { parse(CancellableStream(it, job)) }, importAreasOf(info)).copy(sourceId = info.id), false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ExportFormatException) {
            // Over the in-memory point budget: not an error, the layer is served from an index instead.
            Outcome(null, e.message.orEmpty().contains("too many to keep in memory"))
        } catch (e: Exception) {
            Outcome(null, false)
        } catch (e: OutOfMemoryError) {
            Outcome(null, false)
        }
    }

    companion object {
        /**
         * Most points a layer may hold to be parsed into an in-memory model and drawn as plain GeoJSON, every vertex at every
         * zoom. Above it (a 20 000-point track janked every pan frame at over a second) or with a file above [BIG_LAYER_BYTES]
         * the layer is drawn from its on-disk spatial index instead, which serves a zoom-dependent Douglas-Peucker
         * simplification and only the vertices of the viewport - there is no point limit for those.
         */
        const val MAX_DRAWN_POINTS = 5_000

        /** Files larger than this (about 6 MiB) go straight to the indexed path without a trial parse. */
        const val BIG_LAYER_BYTES = 6L * 1024 * 1024
    }

    private class CancellableStream(source: InputStream, private val job: Job) : FilterInputStream(source) {
        override fun read(): Int {
            job.ensureActive()
            return super.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            job.ensureActive()
            return super.read(b, off, len)
        }
    }
}
