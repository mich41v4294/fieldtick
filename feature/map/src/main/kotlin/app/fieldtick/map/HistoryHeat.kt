package app.fieldtick.map

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.Argb

/*
 * The all-surveys ("history") heat map: model, colour ramp and GeoJSON. Pure Kotlin (no Android, no
 * MapLibre, no database): the app layer fills [HistoryHeatSource] from `core:data`, the renderer is
 * [app.fieldtick.map.ui.HistoryHeatPlugin], and everything in between is unit-tested on the JVM.
 */

/** Which per-cell statistic colours the heat map. */
enum class HeatStat { MAX, MEAN }

/** One cell of the all-surveys heat map. [samples] counts the GPS-tagged samples of every matching session. */
data class HistoryHeatCell(
    val bounds: GeoBounds,
    val samples: Int,
    val meanMicroSvH: Double,
    val maxMicroSvH: Double,
) {
    fun value(stat: HeatStat): Double = if (stat == HeatStat.MAX) maxMicroSvH else meanMicroSvH
}

/** Answer to a viewport query. [cellMeters] is the cell edge at the viewport centre; [truncated] = cells were dropped. */
data class HistoryHeat(
    val cells: List<HistoryHeatCell>,
    val cellMeters: Double = 0.0,
    val truncated: Boolean = false,
) {
    companion object { val EMPTY = HistoryHeat(emptyList()) }
}

/** Provides heat cells for what the map currently shows. The app implements it on top of the database. */
fun interface HistoryHeatSource {
    /** Cells for [viewport] at map [zoom], restricted by [prefs]' range / detector / session filters. */
    suspend fun load(viewport: GeoBounds, zoom: Double, prefs: HeatHistoryPrefs): HistoryHeat
}

/**
 * Colour ramp of the heat map: viridis (perceptually uniform, monotonic in lightness, readable with every
 * common colour-vision deficiency, and legible in greyscale) laid over the app's own dose ladder. A
 * dose's position on that ladder ([DoseColorScale.heatPosition]: calm → elevated → notice → warning →
 * danger, using the user's alarm thresholds and background) picks the colour, so "yellow" always means
 * "at or beyond the danger level" and the notice/warning levels sit at fixed points of the ramp.
 */
object HeatRamp {
    /** viridis, 10 evenly spaced stops, dark purple (calm) to yellow (danger). */
    val STOPS: IntArray = intArrayOf(
        0xFF440154.toInt(), 0xFF482878.toInt(), 0xFF3E4989.toInt(), 0xFF31688E.toInt(), 0xFF26828E.toInt(),
        0xFF1F9E89.toInt(), 0xFF35B779.toInt(), 0xFF6ECE58.toInt(), 0xFFB5DE2B.toInt(), 0xFFFDE725.toInt(),
    )

    /** [t] in 0..1. */
    fun colorAt(t: Double): Int {
        val x = t.coerceIn(0.0, 1.0) * (STOPS.size - 1)
        val i = x.toInt().coerceAtMost(STOPS.size - 2)
        return DoseColorScale.lerpArgb(STOPS[i], STOPS[i + 1], x - i)
    }

    fun colorArgb(scale: DoseColorScale, doseMicroSvH: Double): Int =
        colorAt(scale.heatPosition(doseMicroSvH) / MapBand.DANGER.ordinal)

    fun colorHex(scale: DoseColorScale, doseMicroSvH: Double): String = Argb.hex(colorArgb(scale, doseMicroSvH))

    /** A labelled point on the legend bar. */
    data class Tick(val band: MapBand, val microSvH: Double, val argb: Int, val fraction: Float)

    /** Legend ticks: where the elevated / notice / warning / danger levels sit on the ramp. */
    fun ticks(scale: DoseColorScale): List<Tick> =
        listOf(MapBand.ELEVATED, MapBand.NOTICE, MapBand.WARNING, MapBand.DANGER).map { band ->
            val v = scale.absoluteAnchorMicroSvH(band)
            val t = scale.heatPosition(v) / MapBand.DANGER.ordinal
            Tick(band, v, colorAt(t), t.coerceIn(0.0, 1.0).toFloat())
        }

    /** CIE L* (0..100) of an sRGB ARGB colour; the ramp's lightness must rise monotonically. */
    fun lightness(argb: Int): Double {
        fun lin(c: Int): Double {
            val s = c / 255.0
            return if (s <= 0.04045) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        val r = lin((argb ushr 16) and 0xFF)
        val g = lin((argb ushr 8) and 0xFF)
        val b = lin(argb and 0xFF)
        val y = 0.2126 * r + 0.7152 * g + 0.0722 * b
        return if (y > 216.0 / 24389.0) 116.0 * Math.cbrt(y) - 16.0 else 24389.0 / 27.0 * y
    }
}

/** How the marker of a find looks, in two redundant channels: colour (the same ramp) and shape. */
/** [UNMEASURED]: a hollow grey ring for a find with no dose rate at all (it must not look like a measured, normal one). */
enum class FindShape { CIRCLE, DIAMOND, SQUARE, TRIANGLE, STAR, UNMEASURED }

object FindStyle {
    /** Band → shape. A band that is only colour-coded would be unreadable for ~8 % of men. */
    fun shape(band: MapBand): FindShape = when (band) {
        MapBand.CALM -> FindShape.CIRCLE
        MapBand.ELEVATED -> FindShape.DIAMOND
        MapBand.NOTICE -> FindShape.SQUARE
        MapBand.WARNING -> FindShape.TRIANGLE
        MapBand.DANGER -> FindShape.STAR
    }

    /** A find without any dose rate and without an alarm level: there is nothing to rate, so no band is shown for it. */
    fun isUnmeasured(find: MapFind): Boolean = find.doseRateMicroSvH == null && find.level == AlarmLevel.NONE

    /** Marker shape of a find: its band's shape, or the hollow ring when it was never measured. */
    fun shapeOf(find: MapFind, scale: DoseColorScale): FindShape = if (isUnmeasured(find)) FindShape.UNMEASURED else shape(band(find, scale))

    /** Marker band of a find: from its own dose rate, raised to the alarm level seen when it was marked. */
    fun band(find: MapFind, scale: DoseColorScale): MapBand =
        maxOf(find.doseRateMicroSvH?.let { scale.band(it) } ?: MapBand.CALM, find.level.toBand())

    /** Outline grey of the unmeasured marker. */
    const val UNMEASURED_ARGB: Int = 0xFF8A8F89.toInt()

    /** Number of ramp colours a marker image exists for. */
    const val BUCKETS = 12

    private fun position(find: MapFind, scale: DoseColorScale): Double {
        val band = band(find, scale)
        val byDose = find.doseRateMicroSvH?.let { scale.heatPosition(it) } ?: 0.0
        return maxOf(byDose, band.ordinal.toDouble()).coerceIn(0.0, MapBand.DANGER.ordinal.toDouble())
    }

    /** Ramp colour bucket 0 until [BUCKETS] (markers are pre-rendered images, one per shape and bucket). */
    fun bucket(find: MapFind, scale: DoseColorScale): Int =
        Math.round(position(find, scale) / MapBand.DANGER.ordinal * (BUCKETS - 1)).toInt()

    fun bucketArgb(bucket: Int): Int = HeatRamp.colorAt(bucket.coerceIn(0, BUCKETS - 1).toDouble() / (BUCKETS - 1))

    /** Fill colour: the heat-map ramp at the find's position on the dose ladder (never below its band). */
    fun colorArgb(find: MapFind, scale: DoseColorScale): Int =
        if (isUnmeasured(find)) UNMEASURED_ARGB else HeatRamp.colorAt(position(find, scale) / MapBand.DANGER.ordinal)

    /** Image name of the shape in the map style ("ft-find-circle", ...). */
    fun imageName(shape: FindShape, bucket: Int): String = "ft-find-${shape.name.lowercase()}-$bucket"
}

/**
 * What the user chose for the all-surveys heat map. Persisted by the app (UI prefs); pure data here.
 * [rangeDays] 0 = all time. [sessionIds] non-empty = only those sessions.
 */
data class HeatHistoryPrefs(
    val enabled: Boolean = false,
    val stat: HeatStat = HeatStat.MAX,
    val opacity: Float = DEFAULT_OPACITY,
    val rangeDays: Int = 0,
    val deviceKey: String? = null,
    val sessionIds: Set<Long> = emptySet(),
) {
    val isFiltered: Boolean get() = rangeDays > 0 || deviceKey != null || sessionIds.isNotEmpty()

    companion object {
        const val DEFAULT_OPACITY = 0.7f
        const val MIN_OPACITY = 0.2f
        val RANGES_DAYS = listOf(0, 7, 30, 90, 365)
    }
}

/** A recorded session the user can pick in the heat-map filter. */
data class HeatSessionChoice(val id: Long, val title: String, val startWallMs: Long, val samples: Int)

/** A detector the user can pick in the heat-map filter. */
data class HeatDetectorChoice(val key: String, val title: String)

/** GeoJSON of the all-surveys heat map. Property names are the contract with [app.fieldtick.map.ui.HistoryHeatPlugin]. */
object HistoryHeatGeoJson {
    const val P_COLOR = "color"
    /** Per-cell opacity factor 0.5..1: a cell backed by a single sample is fainter than one walked over many times. */
    const val P_CONFIDENCE = "a"

    fun confidence(samples: Int): Double = when {
        samples <= 0 -> 0.0
        samples >= 4 -> 1.0
        else -> 0.55 + (samples - 1) * 0.15
    }

    /** At most [maxCells] cells are drawn: the ones with the highest value win. */
    fun build(cells: List<HistoryHeatCell>, scale: DoseColorScale, stat: HeatStat, maxCells: Int = 12_000): String {
        if (cells.isEmpty()) return GeoJsonBuilder.EMPTY
        val list = if (cells.size > maxCells) cells.sortedBy { it.value(stat) }.takeLast(maxCells) else cells
        val b = GeoJsonBuilder(list.size * 170)
        // Hottest last: where cells touch, the more significant one draws on top.
        for (c in if (list === cells) cells.sortedBy { it.value(stat) } else list) {
            b.rectangle(
                c.bounds,
                mapOf(
                    P_COLOR to HeatRamp.colorHex(scale, c.value(stat)),
                    P_CONFIDENCE to confidence(c.samples),
                ),
            )
        }
        return b.build()
    }
}
