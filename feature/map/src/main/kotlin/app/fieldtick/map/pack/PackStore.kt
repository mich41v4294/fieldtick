package app.fieldtick.map.pack

import app.fieldtick.map.GeoBounds
import app.fieldtick.map.MapLayerSelection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException

/**
 * The list of offline packs as one small JSON file (atomic writes). Not in Room on purpose: derived, device-local state
 * that is not part of a backup. Thread-safe; every call re-reads nothing but its own cache.
 */
class PackStore(private val file: File) {
    private val lock = Any()
    private var cache: List<OfflinePack>? = null

    fun all(): List<OfflinePack> = synchronized(lock) { load() }

    fun get(id: String): OfflinePack? = all().firstOrNull { it.id == id }

    fun upsert(pack: OfflinePack) = synchronized(lock) {
        val list = load().toMutableList()
        val i = list.indexOfFirst { it.id == pack.id }
        if (i >= 0) list[i] = pack else list.add(pack)
        save(list)
    }

    /** Applies [f] to the stored pack (if any) and persists the result. */
    fun update(id: String, f: (OfflinePack) -> OfflinePack): OfflinePack? = synchronized(lock) {
        val list = load().toMutableList()
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return null
        val next = f(list[i])
        list[i] = next
        save(list)
        next
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        val list = load()
        if (list.none { it.id == id }) return false
        save(list.filterNot { it.id == id })
        true
    }

    /** Bytes the packs hold on the device, summed over all steps. */
    fun totalBytes(): Long = all().sumOf { it.storedBytes }

    /** Keys of the elevation copies that belong to packs. */
    fun demKeys(): List<String> = all().filter { it.step(PackItemKind.DEM)?.state == StepState.DONE }.map { it.demKey }

    private fun load(): List<OfflinePack> {
        cache?.let { return it }
        val list = try {
            if (!file.isFile) emptyList() else decode(file.readText())
        } catch (_: Exception) {
            emptyList()
        }
        cache = list
        return list
    }

    private fun save(list: List<OfflinePack>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(encode(list))
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) { tmp.delete(); throw IOException("cannot store offline packs") }
        }
        cache = list
    }

    companion object {
        private const val VERSION = 1

        fun encode(list: List<OfflinePack>): String = buildJsonObject {
            put("v", VERSION)
            put("packs", buildJsonArray { list.forEach { add(pack(it)) } })
        }.toString()

        fun decode(text: String): List<OfflinePack> {
            val root = Json.parseToJsonElement(text).jsonObject
            return root["packs"]?.jsonArray.orEmpty().mapNotNull { runCatching { unpack(it.jsonObject) }.getOrNull() }
        }

        private fun pack(p: OfflinePack) = buildJsonObject {
            put("id", p.id); put("name", p.name)
            put("s", p.bounds.south); put("w", p.bounds.west); put("n", p.bounds.north); put("e", p.bounds.east)
            put("minz", p.minZoom); put("maxz", p.maxZoom)
            put("base", p.baseMapId)
            put("lidar", p.layers.lidar); put("sat", p.layers.satellite); put("ter", p.layers.terrain); put("tour", p.layers.tourist)
            put("dem", p.includeDem); put("comm", p.includeCommunity)
            put("area", p.savedAreaId)
            put("created", p.createdMs); put("updated", p.updatedMs); put("completed", p.completedMs)
            put("est", p.estimatedBytes); put("region", p.regionId); put("demKey", p.demKey); put("paused", p.paused); put("refr", p.refreshing)
            put("steps", buildJsonArray {
                p.steps.forEach { s ->
                    add(buildJsonObject {
                        put("k", s.kind.name); put("st", s.state.name); put("b", s.bytes)
                        put("skip", s.skip?.name); put("err", s.error); put("d", s.detail)
                    })
                }
            })
        }

        private fun JsonObject.str(k: String) = this[k]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
        private fun JsonObject.lng(k: String) = this[k]?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull
        private fun JsonObject.bool(k: String) = this[k]?.jsonPrimitive?.booleanOrNull ?: false

        private fun unpack(o: JsonObject): OfflinePack {
            fun dbl(k: String) = o.getValue(k).jsonPrimitive.doubleOrNull!!
            return OfflinePack(
                id = o.str("id")!!, name = o.str("name").orEmpty(),
                bounds = GeoBounds(dbl("s"), dbl("w"), dbl("n"), dbl("e")),
                minZoom = o.getValue("minz").jsonPrimitive.intOrNull!!, maxZoom = o.getValue("maxz").jsonPrimitive.intOrNull!!,
                baseMapId = o.str("base")!!,
                layers = MapLayerSelection(o.bool("lidar"), o.bool("sat"), o.bool("ter"), o.bool("tour")),
                includeDem = o.bool("dem"), includeCommunity = o.bool("comm"),
                savedAreaId = o.lng("area"),
                createdMs = o.lng("created") ?: 0, updatedMs = o.lng("updated") ?: 0, completedMs = o.lng("completed"),
                estimatedBytes = o.lng("est") ?: 0, regionId = o.lng("region"), demKey = o.str("demKey").orEmpty(),
                paused = o.bool("paused"), refreshing = o.bool("refr"),
                steps = o["steps"]?.jsonArray.orEmpty().mapNotNull { e ->
                    val s = e.jsonObject
                    val kind = PackItemKind.entries.firstOrNull { it.name == s.str("k") } ?: return@mapNotNull null
                    PackStep(
                        kind,
                        StepState.entries.firstOrNull { it.name == s.str("st") } ?: StepState.PENDING,
                        s.lng("b") ?: 0,
                        s.str("skip")?.let { n -> SkipReason.entries.firstOrNull { it.name == n } },
                        s.str("err"), s.str("d"),
                    )
                },
            )
        }
    }
}
