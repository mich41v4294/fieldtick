package app.fieldtick.map.layers

import app.fieldtick.geo.GeoBounds

/** What the current view does with a layer. Only the layers that are on have an ON_* state. */
enum class LayerStatus {
    OFF,
    ON_VISIBLE,

    /** On, but zoomed out below the layer's first zoom level. */
    ON_OUT_OF_ZOOM,

    /** On, but the view is outside the layer's coverage. */
    ON_OUT_OF_COVERAGE,

    /** On, but another raster above it hides it (for example LiDAR at a high opacity). */
    ON_COVERED,
}

/** One layer's evaluated state for a view. */
data class LayerEntry(
    val def: LayerDef,
    val status: LayerStatus,
    /** The view is inside the layer's coverage. */
    val availableHere: Boolean,
    /** For [LayerStatus.ON_COVERED]: the layer on top. */
    val coveredBy: LayerId? = null,
) {
    val on: Boolean get() = status != LayerStatus.OFF

    /** Shown in the lists and counted: everything except a layer that only exists elsewhere (CZ-only layers abroad). */
    val listed: Boolean get() = availableHere || !def.hideOutsideCoverage

    /** On and listed, but nothing of it is drawn right now. */
    val notShowing: Boolean get() = on && listed && status != LayerStatus.ON_VISIBLE

    /** Zoom level to zoom in to, for [LayerStatus.ON_OUT_OF_ZOOM]. */
    val zoomIn: Int? get() = if (status == LayerStatus.ON_OUT_OF_ZOOM) def.zoom.min else null
}

/** The evaluated layers of one view. Backgrounds are included: the chosen one is on, the others off. */
class LayerReport(val background: LayerId, private val entries: Map<LayerId, LayerEntry>) {
    operator fun get(id: LayerId): LayerEntry = entries.getValue(id)

    val all: Collection<LayerEntry> get() = entries.values

    /** Overlay layers that are on and not hidden by coverage: the count the button, the sheet and the legend show. */
    val onLayers: List<LayerEntry> get() = entries.values.filter { it.def.kind != LayerKind.BACKGROUND && it.on && it.listed }

    val onCount: Int get() = onLayers.size

    /** On but drawing nothing here: out of zoom, out of coverage (not hidden ones) or covered. */
    val notShowing: List<LayerEntry> get() = onLayers.filter { it.notShowing }

    /** Layers to list for one purpose (hidden CZ-only layers are left out). */
    fun listed(purpose: LayerPurpose): List<LayerEntry> =
        entries.values.filter { it.def.purpose == purpose && it.listed }

    /** "n on / m listed" of a purpose group. */
    fun onIn(purpose: LayerPurpose): Int = listed(purpose).count { it.on }
}

/** The status engine: pure rules, no Android. */
object LayerStatusEngine {
    /** LiDAR (or any raster with an opacity slider) hides what is below it from this opacity up. */
    const val COVERING_OPACITY = 0.9f

    /**
     * @param background the chosen background (one of the `BG_*` ids).
     * @param on the overlay layers that are switched on.
     * @param bounds the visible area, null before the first camera report.
     * @param zoom the camera zoom, null before the first camera report.
     * @param opacity the opacity of layers that have one (default 1).
     * @param covers coverage test, injectable for tests.
     */
    fun evaluate(
        background: LayerId,
        on: Set<LayerId>,
        bounds: GeoBounds?,
        zoom: Double?,
        opacity: (LayerId) -> Float = { 1f },
        covers: (LayerDef, GeoBounds?) -> Boolean = LayerCatalog::covers,
    ): LayerReport {
        require(LayerCatalog[background].kind == LayerKind.BACKGROUND) { "not a background: $background" }
        fun isOn(def: LayerDef) = if (def.kind == LayerKind.BACKGROUND) def.id == background else def.id in on
        val base = LayerCatalog.all.associate { def ->
            val here = covers(def, bounds)
            val status = when {
                !isOn(def) -> LayerStatus.OFF
                !here -> LayerStatus.ON_OUT_OF_COVERAGE
                zoom != null && zoom < def.zoom.min -> LayerStatus.ON_OUT_OF_ZOOM
                else -> LayerStatus.ON_VISIBLE
            }
            def.id to LayerEntry(def, status, here)
        }
        // Covered: a visible raster with a high opacity hides every visible raster (and the historic background) drawn below it.
        val coverers = base.values.filter {
            it.def.kind == LayerKind.RASTER_OVERLAY && it.status == LayerStatus.ON_VISIBLE && it.def.hasOpacity && opacity(it.def.id) >= COVERING_OPACITY
        }
        val result = base.mapValues { (_, e) ->
            val below = e.def.kind != LayerKind.DATA_LAYER && e.status == LayerStatus.ON_VISIBLE &&
                (e.def.kind == LayerKind.RASTER_OVERLAY || e.def.id == LayerId.BG_HISTORIC)
            val top = if (below) coverers.firstOrNull { it.def.band > e.def.band } else null
            if (top != null) e.copy(status = LayerStatus.ON_COVERED, coveredBy = top.def.id) else e
        }
        return LayerReport(background, result)
    }
}
