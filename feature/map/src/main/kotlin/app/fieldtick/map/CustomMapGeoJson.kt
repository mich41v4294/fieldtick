package app.fieldtick.map

import app.fieldtick.model.Argb
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.CustomMapPath
import app.fieldtick.model.CustomMapPoint
import app.fieldtick.model.CustomMapStyle

/** GeoJSON projection of format-neutral custom layers. Kept pure so import/render tests need no map engine. */
object CustomMapGeoJson {
    const val P_ID = "custom_id"
    const val P_LAYER = "custom_layer"
    const val P_NAME = "custom_name"
    const val P_KIND = "custom_kind"
    /** Id of the stored layer a feature belongs to (string), so one layer's areas can be filtered on the map. */
    const val P_SRC = "custom_src"
    const val P_WIDTH = "custom_width"
    const val P_LINE_STYLE = "custom_line_style"
    /**
     * `"<layer index>:<waypoint index>"` of a waypoint in the list given to [layers]: the tap looks the point up there and
     * parses its details then, so no description text is copied into the map's GeoJSON.
     */
    const val P_POINT_REF = "custom_point_ref"

    /** `(layer index, waypoint index)` of a [P_POINT_REF] value, else null. */
    fun parsePointRef(ref: String?): Pair<Int, Int>? {
        val parts = ref?.split(':') ?: return null
        if (parts.size != 2) return null
        return (parts[0].toIntOrNull() ?: return null) to (parts[1].toIntOrNull() ?: return null)
    }

    internal const val DEFAULT_POINT = "#d97706"
    internal const val DEFAULT_ROUTE = "#1a73e8"
    internal const val DEFAULT_TRACK = "#7b1fa2"
    internal const val DEFAULT_AREA = "#388e3c"

    fun layers(layers: List<CustomMapLayer>): String {
        if (layers.isEmpty()) return GeoJsonBuilder.EMPTY
        val b = GeoJsonBuilder(layers.size * 1024)
        var feature = 0
        fun props(
            layer: CustomMapLayer,
            style: CustomMapStyle,
            fallbackColor: String,
            kind: String,
        ): Map<String, Any?> {
            val color = colorHex(style.color, fallbackColor)
            return mapOf(
                P_ID to "custom-${feature++}",
                P_LAYER to layer.name,
                P_NAME to layer.name,
                P_SRC to layer.sourceId.toString(),
                P_KIND to kind,
                OverlayGeoJson.P_COLOR to color,
                OverlayGeoJson.P_OPACITY to alpha(style.color),
                P_WIDTH to width(style.width),
                P_LINE_STYLE to (style.lineStyle?.lowercase()?.takeIf { it == "dashed" || it == "dotted" } ?: "solid"),
            )
        }

        layers.forEachIndexed { layerIndex, layer ->
            if (layer.style.hidden) return@forEachIndexed
            for ((pointIndex, point) in layer.waypoints.withIndex()) {
                if (!point.isValid) continue
                val style = merge(merge(layer.style, layer.pointGroups[point.type] ?: CustomMapStyle()), point.style)
                if (style.hidden) continue
                b.point(point.lat, point.lon, props(layer, style, DEFAULT_POINT, "point") + (P_POINT_REF to "$layerIndex:$pointIndex"))
            }
            for (path in layer.routes + layer.tracks) {
                val fallback = if (path.kind == app.fieldtick.model.CustomMapPathKind.ROUTE) DEFAULT_ROUTE else DEFAULT_TRACK
                val style = merge(layer.style, path.style)
                if (style.hidden) continue
                for (segment in path.segments) {
                    val points = segment.points.filter { it.isValid }
                    if (points.size == 1) {
                        val p = points.single()
                        b.point(p.lat, p.lon, props(layer, style, fallback, "path-point"))
                    } else if (points.size >= 2) {
                        b.lineString(points.map { LatLon(it.lat, it.lon) }, props(layer, style, fallback, "line"))
                    }
                }
            }
            for (area in layer.areas) {
                val style = merge(layer.style, area.style)
                if (style.hidden) continue
                for (ring in area.rings) {
                    val points = ring.filter { it.isValid }
                    if (points.size < 3) continue
                    val closed = if (points.first().lat == points.last().lat && points.first().lon == points.last().lon) points else points + points.first()
                    b.polygon(closed.map { LatLon(it.lat, it.lon) }, props(layer, style, DEFAULT_AREA, "area"))
                }
            }
        }
        return b.build()
    }

    /** OSMAND accepts hex colors, named colors and numeric ARGB values. */
    fun colorHex(raw: String?, fallback: String): String {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return fallback
        if (value.startsWith("#")) {
            val hex = value.substring(1)
            return when (hex.length) {
                3 -> "#" + hex.map { "$it$it" }.joinToString("")
                4 -> "#" + hex.substring(1).map { "$it$it" }.joinToString("")
                6 -> value
                8 -> "#" + hex.substring(2)
                else -> fallback
            }
        }
        namedColors[value.lowercase()]?.let { return it }
        value.toLongOrNull()?.let { number ->
            val argb = number and 0xffffffffL
            return Argb.hex(argb.toInt())
        }
        return fallback
    }

    fun alpha(raw: String?): Double {
        val value = raw?.trim().orEmpty()
        if (!value.startsWith("#")) return 1.0
        return when (value.length) {
            5 -> runCatching { value.substring(1, 2).toInt(16) / 15.0 }.getOrDefault(1.0)
            9 -> runCatching { value.substring(1, 3).toInt(16) / 255.0 }.getOrDefault(1.0)
            else -> 1.0
        }
    }

    fun width(raw: String?): Float = when (raw?.trim()?.lowercase()) {
        "thin" -> 1.5f
        "medium" -> 3f
        "bold" -> 5f
        "roadstyle" -> 3f
        else -> raw?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.5f, 24f) ?: 3f
    }

    private fun merge(base: CustomMapStyle, override: CustomMapStyle): CustomMapStyle = CustomMapStyle(
        color = override.color ?: base.color,
        width = override.width ?: base.width,
        lineStyle = override.lineStyle ?: base.lineStyle,
        showArrows = override.showArrows ?: base.showArrows,
        showStartFinish = override.showStartFinish ?: base.showStartFinish,
        icon = override.icon ?: base.icon,
        background = override.background ?: base.background,
        coloringType = override.coloringType ?: base.coloringType,
        colorPalette = override.colorPalette ?: base.colorPalette,
        hidden = base.hidden || override.hidden,
        pinned = override.pinned ?: base.pinned,
        // Per point on big layers: avoid building a union map when one side is empty (the common case).
        extensions = when {
            override.extensions.isEmpty() -> base.extensions
            base.extensions.isEmpty() -> override.extensions
            else -> base.extensions + override.extensions
        },
    )

    private val namedColors = mapOf(
        "black" to "#000000", "blue" to "#0000ff", "brown" to "#8b4513",
        "darkyellow" to "#808000", "gray" to "#808080", "grey" to "#808080",
        "green" to "#008000", "lightblue" to "#add8e6", "lightgreen" to "#90ee90",
        "orange" to "#ffa500", "purple" to "#800080", "red" to "#ff0000",
        "white" to "#ffffff", "yellow" to "#ffff00", "cyan" to "#00ffff",
        "magenta" to "#ff00ff", "navy" to "#000080", "olive" to "#808000",
        "teal" to "#008080", "silver" to "#c0c0c0", "maroon" to "#800000",
    )
}
