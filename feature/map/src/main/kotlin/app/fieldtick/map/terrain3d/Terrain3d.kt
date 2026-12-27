package app.fieldtick.map.terrain3d

import app.fieldtick.map.MapProxy
import app.fieldtick.map.StyleComposer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Pure numbers and decisions of the tilted 3D view. MapLibre Native Android 13.8.1 has no `terrain`, `sky` or `fog` style
 * properties, so the view is a tilted camera over a `raster-dem` hillshade: relief is shading, not a displaced mesh, and every
 * overlay (heat, tracks, finds, coverage, sweep lines) is drawn on the ground plane, i.e. it drapes by construction.
 */
object Terrain3d {
    const val MIN_EXAGGERATION = 1f
    const val MAX_EXAGGERATION = 3f
    const val DEFAULT_EXAGGERATION = 1.5f
    const val EXAGGERATION_STEP = 0.5f

    /** The camera's pitch limit while the view is on (MapLibre's default is 60). */
    const val MAX_PITCH = 70.0
    const val DEFAULT_PITCH = 60.0

    /** Pitch below which the camera counts as flat (2D). */
    const val FLAT_PITCH = 1.0

    /** The Tilt button cycles flat, 45, 60 degrees. */
    val TILT_STEPS = listOf(0.0, 45.0, 60.0)

    const val HILLSHADE_LAYER_ID = "fieldtick-hillshade-3d"

    fun clampExaggeration(v: Float): Float =
        if (v.isNaN()) DEFAULT_EXAGGERATION else (Math.round(v / EXAGGERATION_STEP) * EXAGGERATION_STEP).coerceIn(MIN_EXAGGERATION, MAX_EXAGGERATION)

    /** `hillshade-exaggeration` (0..1) for a relief strength of 1x..3x; 1x is a clear step above the flat map's 0.4. */
    fun hillshadeStrength(exaggeration: Float): Float = (0.25f + 0.25f * clampExaggeration(exaggeration)).coerceIn(0.4f, 1f)

    /** The next Tilt-button step: flat -> 45 -> 60 -> flat. */
    fun nextTilt(currentPitch: Double): Double = when {
        currentPitch < 10.0 -> TILT_STEPS[1]
        currentPitch < 50.0 -> TILT_STEPS[2]
        else -> TILT_STEPS[0]
    }

    fun isTilted(pitch: Double): Boolean = pitch > FLAT_PITCH

    /** Opacity of the horizon haze: none below 30 degrees, rising to 0.85 at the pitch limit. */
    fun hazeAlpha(pitch: Double): Float =
        if (pitch.isNaN() || pitch <= 30.0) 0f else (((pitch - 30.0) / (MAX_PITCH - 30.0)).coerceIn(0.0, 1.0) * 0.85).toFloat()
}

/** Why the view cannot be on. */
enum class Terrain3dBlock { LOW_RAM, BATTERY_SAVER, TOO_SLOW, NO_ENGINE }

sealed interface Terrain3dAvailability {
    data object Available : Terrain3dAvailability
    data class Blocked(val reason: Terrain3dBlock) : Terrain3dAvailability
}

/** What the platform says about the device (read by the caller from ActivityManager / PowerManager). */
data class DeviceFacts(
    val lowRamDevice: Boolean,
    val powerSave: Boolean,
    val memoryClassMb: Int,
    val engineReady: Boolean = true,
)

/** Safeguards for the tilted view; pure so every branch is testable. */
object Terrain3dGate {
    /** A tilted view loads far more tiles per frame; below this heap class the map is already tight. */
    const val MIN_MEMORY_CLASS_MB = 128

    /** [tooSlow] is set by the frame-time monitor and stays until the user switches the view on again. */
    fun decide(facts: DeviceFacts, tooSlow: Boolean): Terrain3dAvailability = when {
        !facts.engineReady -> Terrain3dAvailability.Blocked(Terrain3dBlock.NO_ENGINE)
        facts.lowRamDevice || facts.memoryClassMb in 1 until MIN_MEMORY_CLASS_MB -> Terrain3dAvailability.Blocked(Terrain3dBlock.LOW_RAM)
        facts.powerSave -> Terrain3dAvailability.Blocked(Terrain3dBlock.BATTERY_SAVER)
        tooSlow -> Terrain3dAvailability.Blocked(Terrain3dBlock.TOO_SLOW)
        else -> Terrain3dAvailability.Available
    }
}

/** The raster-dem source and hillshade layer the view needs, as plain data (the plugin builds typed layers from it). */
data class Terrain3dLayerSpec(
    val sourceId: String,
    val tilesTemplate: String,
    val maxZoom: Int,
    val layerId: String,
    val strength: Float,
) {
    fun sourceJson(): JsonObject = buildJsonObject {
        put("type", "raster-dem")
        put("tiles", buildJsonArray { add(JsonPrimitive(tilesTemplate)) })
        put("encoding", "terrarium")
        put("tileSize", 256)
        put("minzoom", 0)
        put("maxzoom", maxZoom)
    }

    fun layerJson(): JsonObject = buildJsonObject {
        put("id", layerId)
        put("type", "hillshade")
        put("source", sourceId)
        put(
            "paint",
            buildJsonObject {
                put("hillshade-exaggeration", strength.toDouble())
                put("hillshade-shadow-color", "#4a4030")
                put("hillshade-highlight-color", "#ffffff")
                put("hillshade-accent-color", "#5a5040")
            },
        )
    }

    companion object {
        /** Reuses the style's own DEM source (the Topo style has it) and the proxy's cached Terrarium tiles. */
        fun forExaggeration(exaggeration: Float, base: String = MapProxy.BASE_URL) = Terrain3dLayerSpec(
            sourceId = StyleComposer.DEM_SOURCE_ID,
            tilesTemplate = "$base/dem/{z}/{x}/{y}.png",
            maxZoom = StyleComposer.DEM_MAX_ZOOM,
            layerId = Terrain3d.HILLSHADE_LAYER_ID,
            strength = Terrain3d.hillshadeStrength(exaggeration),
        )
    }
}

/** Where the extra hillshade goes: under the first water layer, else under the first symbol layer, else null (caller's anchor). */
fun hillshadeAnchor(layerIds: List<String>, layerTypes: List<String>): String? {
    layerIds.firstOrNull { it.startsWith("water") }?.let { return it }
    val symbol = layerTypes.indexOf("symbol")
    return if (symbol >= 0) layerIds.getOrNull(symbol) else null
}

/**
 * Frame-time safeguard. Feed it the time of every rendered frame; after a full window it says whether the view is too slow
 * (the 90th-percentile frame is slower than [slowFrameMs]). Gaps over [pauseGapMs] (app paused, screen off) restart the window.
 */
class FrameTimeMonitor(
    private val windowFrames: Int = 120,
    private val slowFrameMs: Double = 50.0,
    private val pauseGapMs: Double = 500.0,
) {
    private val intervals = DoubleArray(windowFrames)
    private var count = 0
    private var last = Long.MIN_VALUE

    /** Frame-time of the last full window (p90, ms); NaN before the first. */
    var lastP90Ms: Double = Double.NaN
        private set

    /** True when a full window was too slow. */
    fun onFrame(nowNanos: Long): Boolean {
        val prev = last
        last = nowNanos
        if (prev == Long.MIN_VALUE) return false
        val ms = (nowNanos - prev) / 1_000_000.0
        if (ms > pauseGapMs || ms < 0) { count = 0; return false }
        intervals[count++] = ms
        if (count < windowFrames) return false
        count = 0
        val sorted = intervals.sortedArray()
        lastP90Ms = sorted[(windowFrames * 0.9).toInt().coerceAtMost(windowFrames - 1)]
        return lastP90Ms > slowFrameMs
    }

    fun reset() { count = 0; last = Long.MIN_VALUE; lastP90Ms = Double.NaN }
}
