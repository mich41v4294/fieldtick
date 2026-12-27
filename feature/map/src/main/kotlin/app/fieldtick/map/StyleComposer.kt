package app.fieldtick.map

import app.fieldtick.map.pack.offlineCachingAllowed
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Builds the MapLibre style documents served by [MapProxy]. Pure Kotlin (JSON tree API).
 *
 * All network URLs in the produced styles point at the proxy's *stable* virtual host, never at an
 * upstream URL that changes over time (OpenFreeMap's TileJSON points at a dated build such as
 * `/planet/20261220_080001_pt/{z}/{x}/{y}.pbf`; its sprite path is versioned too). Stable URLs are
 * what MapLibre's offline database keys on, so downloaded regions keep rendering offline after
 * upstream rebuilds.
 */
object StyleComposer {
    const val DEM_SOURCE_ID = "fieldtick-dem"
    const val HILLSHADE_LAYER_ID = "fieldtick-hillshade"
    const val DEM_MAX_ZOOM = 12

    /** Lowest zoom of the ~30 m terrain hillshade shown as the LiDAR fallback. */
    const val FALLBACK_MIN_ZOOM = 4
    const val CZ_SOURCE_ID = "fieldtick-ortho-cz"
    const val SK_SOURCE_ID = "fieldtick-ortho-sk"

    /** OpenMapTiles vector max zoom on OpenFreeMap (TileJSON `maxzoom`, verified 2026-12-23). */
    const val OMT_MAX_ZOOM = 14

    val CZ_COVERAGE = GeoBounds(48.50, 12.00, 51.10, 18.90)
    val SK_COVERAGE = GeoBounds(47.70, 16.80, 49.65, 22.60)

    private const val OFM_ATTRIBUTION =
        "<a href=\"https://openfreemap.org\">OpenFreeMap</a> <a href=\"https://www.openmaptiles.org/\">© OpenMapTiles</a> " +
            "Data from <a href=\"https://www.openstreetmap.org/copyright\">OpenStreetMap</a>"
    private const val DEM_ATTRIBUTION =
        "Terrain (~30 m, not LiDAR): <a href=\"https://github.com/tilezen/joerd/blob/master/docs/attribution.md\">Mapzen Terrain Tiles</a>"

    private val json = Json { prettyPrint = false }

    /**
     * Rewrites an OpenFreeMap style (Liberty/Bright) so every URL goes through the proxy, and
     * optionally adds terrarium hill shading below water and roads.
     */
    fun composeOpenFreeMap(
        upstreamStyle: String,
        upstreamId: String,
        base: String,
        hillshade: Boolean,
        name: String,
        lidar: Boolean = false,
        layerSelection: MapLayerSelection = MapLayerSelection(),
        offline: Boolean = false,
    ): String {
        val selection = layerSelection.copy(lidar = layerSelection.lidar || lidar)
        val root = json.parseToJsonElement(upstreamStyle).jsonObject
        val out = LinkedHashMap<String, JsonElement>(root)
        out["name"] = JsonPrimitive(name)

        val sources = LinkedHashMap<String, JsonElement>()
        for ((id, el) in root["sources"]?.jsonObject ?: JsonObject(emptyMap())) {
            val src = LinkedHashMap(el.jsonObject)
            val url = (src["url"] as? JsonPrimitive)?.contentOrNullSafe()
            if (src["type"]?.jsonPrimitive?.contentOrNullSafe() == "vector" && url != null && url.startsWith(MapProxy.OFM_UPSTREAM)) {
                // TileJSON indirection → inline, stable tiles template.
                src.remove("url")
                src["tiles"] = buildJsonArray { add(JsonPrimitive("$base/ofm/omt/{z}/{x}/{y}.pbf")) }
                src["minzoom"] = JsonPrimitive(0)
                src["maxzoom"] = JsonPrimitive(OMT_MAX_ZOOM)
                src["attribution"] = JsonPrimitive(OFM_ATTRIBUTION)
            }
            src["tiles"]?.let { tiles ->
                src["tiles"] = JsonArray(tiles.jsonArray.map { t -> JsonPrimitive(proxied(t.jsonPrimitive.content, base)) })
            }
            sources[id] = JsonObject(src)
        }

        root["glyphs"]?.let { out["glyphs"] = JsonPrimitive(proxied(it.jsonPrimitive.content, base)) }
        root["sprite"]?.let { s ->
            out["sprite"] = when (s) {
                is JsonPrimitive -> JsonPrimitive("$base/ofm/sprite/$upstreamId")
                is JsonArray -> JsonArray(
                    s.map { e ->
                        val o = LinkedHashMap(e.jsonObject)
                        val id = o["id"]?.jsonPrimitive?.content ?: "default"
                        o["url"] = JsonPrimitive("$base/ofm/sprite/$upstreamId~$id")
                        JsonObject(o)
                    },
                )
                else -> s
            }
        }

        var layers = root["layers"]?.jsonArray?.toMutableList() ?: mutableListOf()
        if (hillshade || selection.lidar) {
            // With LiDAR on, the same terrain hillshade is the seamless fallback below the national
            // layers (and the only terrain shading at zoom levels where LiDAR is not requested).
            sources[DEM_SOURCE_ID] = demSource(base)
            val idx = hillshadeInsertIndex(layers)
            layers = layers.toMutableList().also { it.add(idx, hillshadeLayer(if (selection.lidar) FALLBACK_MIN_ZOOM else 8)) }
        }
        if (selection.lidar) {
            // Insert below labels and vector content. Reversing the registry keeps the same
            // SK-then-CZ drawing order as the satellite style when both border tiles intersect.
            val idx = hillshadeInsertIndex(layers)
            layers = layers.toMutableList()
            for (provider in lidarProviders(offline).asReversed()) {
                sources[provider.sourceId] = lidarSource(provider, base)
                layers.add(idx, lidarLayer(provider))
            }
        }
        addOptionalLayers(sources, layers, base, selection, offline)
        out["sources"] = JsonObject(sources)
        out["layers"] = JsonArray(layers)
        return JsonObject(out).toString()
    }

    /** Satellite style: national orthophotos of CZ and SK, optionally with the global fallback. */
    fun composeSatellite(
        base: String,
        lidar: Boolean = false,
        layerSelection: MapLayerSelection = MapLayerSelection(),
        offline: Boolean = false,
    ): String {
        val selection = layerSelection.copy(lidar = layerSelection.lidar || lidar)
        val sources = LinkedHashMap<String, JsonElement>()
        sources[CZ_SOURCE_ID] = rasterSource("$base/cz/{z}/{x}/{y}", CZ_COVERAGE, 7, 20, "<a href=\"https://www.cuzk.gov.cz/\">© ČÚZK – on-line</a> (CC BY 4.0)")
        sources[SK_SOURCE_ID] = rasterSource("$base/sk/{z}/{x}/{y}", SK_COVERAGE, 7, 19, "<a href=\"https://www.skgeodesy.sk/\">© GKÚ Bratislava, ÚGKK SR</a> (CC BY 4.0)")
        if (selection.lidar) for (provider in lidarProviders(offline)) sources[provider.sourceId] = lidarSource(provider, base)

        val layers = mutableListOf<JsonElement>()
        layers.add(buildJsonObject { put("id", "background"); put("type", "background"); put("paint", buildJsonObject { put("background-color", "#2b2f2a") }) })
        if (selection.satellite) {
            // National sources are already present. The helper adds their layers and the global
            // fallback in bottom-to-top order: global, SK, then CZ.
            addOptionalLayers(sources, layers, base, selection, offline, insertIndex = 1)
        } else {
            // SK first so CZ draws on top along the shared border.
            layers.add(rasterLayer("ortho-sk", SK_SOURCE_ID))
            layers.add(rasterLayer("ortho-cz", CZ_SOURCE_ID))
            // Terrain and tourist overlays are independent of the satellite switch. Add them
            // above the base imagery (and before LIDAR) so offline downloads contain them too.
            addOptionalLayers(sources, layers, base, selection, offline, insertIndex = layers.size)
        }
        if (selection.lidar) {
            // Seamless ~30 m terrain below the national layers, above the imagery.
            sources[DEM_SOURCE_ID] = demSource(base)
            layers.add(hillshadeLayer(FALLBACK_MIN_ZOOM))
            for (provider in lidarProviders(offline)) layers.add(lidarLayer(provider))
        }
        return buildJsonObject {
            put("version", 8)
            put("name", "FieldTick Aerial CZ+SK")
            put("sources", JsonObject(sources))
            put("layers", JsonArray(layers))
        }.toString()
    }

    /** Adds the enabled optional providers below labels and FieldTick's own content. */
    private fun addOptionalLayers(
        sources: LinkedHashMap<String, JsonElement>,
        layers: MutableList<JsonElement>,
        base: String,
        selection: MapLayerSelection,
        offline: Boolean,
        insertIndex: Int = hillshadeInsertIndex(layers),
    ) {
        val providers = MapLayerProviders.enabled(selection).filter { !offline || it.offlineCachingAllowed }
        for (provider in providers.asReversed()) {
            if (!sources.containsKey(provider.sourceId)) sources[provider.sourceId] = optionalSource(provider, base)
            if (layers.none { (it as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNullSafe() == provider.layerId }) {
                layers.add(insertIndex, optionalLayer(provider))
            }
        }
    }

    private fun optionalSource(provider: MapLayerProvider, base: String) = if (provider.sourceType == TileSourceType.RASTER_DEM) {
        buildJsonObject {
            put("type", "raster-dem")
            put("tiles", buildJsonArray { add(JsonPrimitive(provider.tileTemplate(base))) })
            put("encoding", "terrarium")
            put("tileSize", 256)
            put("minzoom", provider.minZoom)
            put("maxzoom", provider.maxZoom)
            put("bounds", buildJsonArray {
                add(JsonPrimitive(provider.coverage.west)); add(JsonPrimitive(provider.coverage.south))
                add(JsonPrimitive(provider.coverage.east)); add(JsonPrimitive(provider.coverage.north))
            })
            put("attribution", provider.attributionHtml)
        }
    } else {
        rasterSource(provider.tileTemplate(base), provider.coverage, provider.minZoom, provider.maxZoom, provider.attributionHtml)
    }

    private fun optionalLayer(provider: MapLayerProvider) = if (provider.sourceType == TileSourceType.RASTER_DEM) {
        buildJsonObject {
            put("id", provider.layerId)
            put("type", "hillshade")
            put("source", provider.sourceId)
            put(
                "paint",
                buildJsonObject {
                    put("hillshade-exaggeration", 0.4)
                    put("hillshade-shadow-color", "#4a4030")
                    put("hillshade-highlight-color", "#ffffff")
                    put("hillshade-accent-color", "#5a5040")
                },
            )
        }
    } else {
        buildJsonObject {
            put("id", provider.layerId)
            put("type", "raster")
            put("source", provider.sourceId)
            put(
                "paint",
                buildJsonObject {
                    put("raster-opacity", provider.opacity.toDouble())
                    put("raster-fade-duration", 0)
                },
            )
        }
    }

    /** Throws (IllegalArgumentException/SerializationException) unless [text] looks like a MapLibre style. */
    fun requireStyle(text: String) {
        val o = json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("style is not an object")
        require(o["sources"] is JsonObject && o["layers"] is JsonArray) { "style lacks sources/layers" }
    }

    /** The upstream sprite base URL (e.g. `https://tiles.openfreemap.org/sprites/ofm_f384/ofm`). */
    fun spriteBase(upstreamStyle: String, spriteId: String? = null): String? {
        val s = (json.parseToJsonElement(upstreamStyle) as? JsonObject)?.get("sprite") ?: return null
        return when (s) {
            is JsonPrimitive -> s.contentOrNullSafe()
            is JsonArray -> s.mapNotNull { it as? JsonObject }
                .firstOrNull { ((it["id"] as? JsonPrimitive)?.contentOrNullSafe() ?: "default") == (spriteId ?: "default") }
                ?.let { (it["url"] as? JsonPrimitive)?.contentOrNullSafe() }
            else -> null
        }
    }

    /** Tiles template from an OpenFreeMap TileJSON (dated build), validated to be on the OFM host. */
    fun tileTemplateFromTileJson(tileJson: String): String? {
        val tiles = json.parseToJsonElement(tileJson).jsonObject["tiles"]?.jsonArray ?: return null
        val t = tiles.firstOrNull()?.jsonPrimitive?.content ?: return null
        return t.takeIf { it.startsWith(MapProxy.OFM_UPSTREAM + "/") && "{z}" in it && "{x}" in it && "{y}" in it }
    }

    internal fun proxied(url: String, base: String): String =
        if (url.startsWith(MapProxy.OFM_UPSTREAM + "/")) "$base/ofm/" + url.removePrefix(MapProxy.OFM_UPSTREAM + "/") else url

    internal fun hillshadeInsertIndex(layers: List<JsonElement>): Int {
        val ids = layers.map { (it as? JsonObject)?.get("id")?.jsonPrimitive?.content.orEmpty() }
        val types = layers.map { (it as? JsonObject)?.get("type")?.jsonPrimitive?.content.orEmpty() }
        val water = ids.indexOfFirst { it.startsWith("water") }
        if (water >= 0) return water
        val symbol = types.indexOfFirst { it == "symbol" }
        return if (symbol >= 0) symbol else layers.size
    }

    private fun demSource(base: String) = buildJsonObject {
        put("type", "raster-dem")
        put("tiles", buildJsonArray { add(JsonPrimitive("$base/dem/{z}/{x}/{y}.png")) })
        put("encoding", "terrarium")
        put("tileSize", 256)
        put("minzoom", 0)
        put("maxzoom", DEM_MAX_ZOOM)
        put("attribution", DEM_ATTRIBUTION)
    }

    private fun hillshadeLayer(minZoom: Int) = buildJsonObject {
        put("id", HILLSHADE_LAYER_ID)
        put("type", "hillshade")
        put("source", DEM_SOURCE_ID)
        put("minzoom", minZoom)
        put(
            "paint",
            buildJsonObject {
                put("hillshade-exaggeration", 0.4)
                put("hillshade-shadow-color", "#4a4030")
                put("hillshade-highlight-color", "#ffffff")
                put("hillshade-accent-color", "#5a5040")
            },
        )
    }

    private fun rasterSource(template: String, b: GeoBounds, minZ: Int, maxZ: Int, attribution: String) = buildJsonObject {
        put("type", "raster")
        put("tiles", buildJsonArray { add(JsonPrimitive(template)) })
        put("tileSize", 256)
        put("minzoom", minZ)
        put("maxzoom", maxZ)
        put("bounds", buildJsonArray { add(JsonPrimitive(b.west)); add(JsonPrimitive(b.south)); add(JsonPrimitive(b.east)); add(JsonPrimitive(b.north)) })
        put("attribution", attribution)
    }

    private fun rasterLayer(id: String, source: String) = buildJsonObject {
        put("id", id)
        put("type", "raster")
        put("source", source)
        put("paint", buildJsonObject { put("raster-fade-duration", 0) })
    }

    /** Offline styles must not declare sources whose terms prohibit automatic harvesting. */
    private fun lidarProviders(offline: Boolean): List<LidarProvider> =
        LidarSources.ALL.filter { !offline || it.offlineCachingAllowed }

    private fun lidarSource(provider: LidarProvider, base: String) = rasterSource(
        provider.tileTemplate(base), provider.coverage, provider.minZoom, provider.maxZoom, provider.attributionHtml,
    )

    private fun lidarLayer(provider: LidarProvider) = buildJsonObject {
        put("id", provider.layerId)
        put("type", "raster")
        put("source", provider.sourceId)
        put(
            "paint",
            buildJsonObject {
                put("raster-opacity", 0.65)
                put("raster-fade-duration", 0)
            },
        )
    }

    private fun JsonPrimitive.contentOrNullSafe(): String? = if (isString) content else null
}
