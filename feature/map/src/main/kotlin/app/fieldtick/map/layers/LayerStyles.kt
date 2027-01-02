package app.fieldtick.map.layers

import java.net.URLDecoder
import java.net.URLEncoder

/** What is on the map: the chosen background and the overlays that are switched on (the switches, not what draws). */
data class LayerSelection(val background: LayerId, val on: Set<LayerId>)

/**
 * A map style (preset): a background and the set of styled layers that are on; every other styled layer is off.
 * Built-in styles have an empty [name] (the UI has their names in string resources); user styles carry their own name.
 */
data class LayerStyle(val id: String, val background: LayerId, val layers: Set<LayerId>, val name: String = "") {
    val builtIn: Boolean get() = name.isEmpty()
}

/** One difference between the map and a style. */
sealed interface StyleChange {
    data class Background(val from: LayerId, val to: LayerId) : StyleChange
    data class Layer(val id: LayerId, val turnOn: Boolean) : StyleChange
}

/** What applying a style does: the new background and the new state of every styled layer. */
data class StylePlan(val background: LayerId, val layers: Map<LayerId, Boolean>)

object LayerStyles {
    const val FIELD = "field"
    const val PROSPECTING = "prospecting"
    const val HISTORY = "history"
    const val TERRAIN = "terrain"
    const val RADIATION = "radiation"

    const val MAX_USER_STYLES = 6
    const val MAX_NAME_LENGTH = 24

    /** The curated presets, in card order. Survey heat is the live heat grid; the all-surveys history heat belongs to Radiation. */
    val builtIn: List<LayerStyle> = listOf(
        LayerStyle(FIELD, LayerId.BG_TOPO, setOf(LayerId.TRACK, LayerId.FINDS, LayerId.SURVEY_HEAT)),
        LayerStyle(
            PROSPECTING, LayerId.BG_TOPO,
            setOf(LayerId.GEOLOGY, LayerId.LIDAR, LayerId.RELIEF, LayerId.TRACK, LayerId.FINDS, LayerId.SURVEY_HEAT),
        ),
        LayerStyle(HISTORY, LayerId.BG_HISTORIC, setOf(LayerId.TRACK, LayerId.FINDS)),
        LayerStyle(TERRAIN, LayerId.BG_SATELLITE, setOf(LayerId.LIDAR, LayerId.RELIEF, LayerId.TERRAIN_3D, LayerId.CONTOURS)),
        LayerStyle(
            RADIATION, LayerId.BG_TOPO,
            setOf(LayerId.ZHAVA, LayerId.SAFECAST, LayerId.BFS, LayerId.HISTORY_HEAT, LayerId.FINDS, LayerId.RELIEF),
        ),
    )

    fun find(id: String, user: List<LayerStyle>): LayerStyle? = builtIn.firstOrNull { it.id == id } ?: user.firstOrNull { it.id == id }

    /** The number of layers a style turns on. */
    fun layerCount(style: LayerStyle): Int = style.layers.count { LayerCatalog[it].styled }

    /**
     * Differences between the map and [style], in layer order. [relevant] narrows the layers counted (the sheet ignores CZ-only
     * layers that are hidden abroad, so "+N changes" only counts what the user can see).
     */
    fun changes(current: LayerSelection, style: LayerStyle, relevant: (LayerId) -> Boolean = { true }): List<StyleChange> = buildList {
        if (current.background != style.background) add(StyleChange.Background(current.background, style.background))
        for (def in LayerCatalog.styled) {
            if (!relevant(def.id)) continue
            val want = def.id in style.layers
            if (want != (def.id in current.on)) add(StyleChange.Layer(def.id, want))
        }
    }

    fun plan(style: LayerStyle): StylePlan = StylePlan(style.background, LayerCatalog.styled.associate { it.id to (it.id in style.layers) })

    /**
     * The highlighted style: the one the user applied last ([storedId]) while it still exists, else the style the map matches exactly,
     * else none.
     */
    fun activeId(current: LayerSelection, storedId: String, styles: List<LayerStyle>, relevant: (LayerId) -> Boolean = { true }): String? {
        styles.firstOrNull { it.id == storedId }?.let { return it.id }
        return styles.firstOrNull { changes(current, it, relevant).isEmpty() }?.id
    }

    /** A user style from the map as it is now. Non-styled layers (coverage, group, imports) are not part of a style. */
    fun capture(id: String, name: String, current: LayerSelection): LayerStyle =
        LayerStyle(id, current.background, current.on.filter { LayerCatalog[it].styled }.toSet(), cleanName(name))

    fun cleanName(name: String): String = name.trim().replace(Regex("\\s+"), " ").take(MAX_NAME_LENGTH).ifEmpty { "?" }

    fun newUserId(existing: List<LayerStyle>): String {
        var n = 1
        while (existing.any { it.id == "u$n" }) n++
        return "u$n"
    }

    /** Adds [style]; when the limit is reached the new style is refused (null). */
    fun save(user: List<LayerStyle>, style: LayerStyle): List<LayerStyle>? =
        if (user.size >= MAX_USER_STYLES) null else user + style

    /** The result of [saveCurrent]: the new list of user styles and the id of the style that was created or overwritten. */
    data class Saved(val styles: List<LayerStyle>, val id: String)

    /**
     * "Save current style": overwrites the user style [overwriteId] (keeping its name; a stale id falls back to a new style) or
     * adds a new one called [name]. Null when a new style is needed and the limit is reached.
     */
    fun saveCurrent(user: List<LayerStyle>, overwriteId: String?, name: String, current: LayerSelection): Saved? {
        if (overwriteId != null && user.any { it.id == overwriteId }) return Saved(update(user, overwriteId, current), overwriteId)
        val id = newUserId(user)
        return save(user, capture(id, name, current))?.let { Saved(it, id) }
    }

    fun rename(user: List<LayerStyle>, id: String, name: String): List<LayerStyle> =
        user.map { if (it.id == id) it.copy(name = cleanName(name)) else it }

    /** Overwrites a user style with the current map, keeping its name. */
    fun update(user: List<LayerStyle>, id: String, current: LayerSelection): List<LayerStyle> =
        user.map { if (it.id == id) capture(id, it.name, current) else it }

    fun delete(user: List<LayerStyle>, id: String): List<LayerStyle> = user.filterNot { it.id == id }

    // ---- storage: one line per style, `id|name|background|layer,layer` (name URL-encoded); unknown ids and bad lines are dropped.

    fun encode(styles: List<LayerStyle>): String = styles.joinToString("\n") {
        listOf(it.id, URLEncoder.encode(it.name, "UTF-8"), it.background.id, it.layers.joinToString(",") { l -> l.id }).joinToString("|")
    }

    fun decode(stored: String): List<LayerStyle> = stored.lines().mapNotNull { line ->
        val p = line.split('|')
        if (p.size != 4 || p[0].isEmpty() || p[0] in builtIn.map { it.id }) return@mapNotNull null
        val name = runCatching { URLDecoder.decode(p[1], "UTF-8") }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val bg = LayerId.fromId(p[2])?.takeIf { LayerCatalog[it].kind == LayerKind.BACKGROUND } ?: return@mapNotNull null
        val layers = p[3].split(',').mapNotNull { LayerId.fromId(it) }.filter { LayerCatalog[it].styled }.toSet()
        LayerStyle(p[0], bg, layers, name.take(MAX_NAME_LENGTH))
    }.distinctBy { it.id }.take(MAX_USER_STYLES)
}
