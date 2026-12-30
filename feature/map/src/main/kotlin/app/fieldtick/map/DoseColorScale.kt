package app.fieldtick.map

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette
import app.fieldtick.model.chart.Axis
import app.fieldtick.model.doseLevel
import app.fieldtick.model.ratioLevel

/** Map colour bands, ordered from least to most significant. */
enum class MapBand {
    /** Normal background. */
    CALM,

    /** Clearly above typical background but below the first alarm. */
    ELEVATED,

    /** "Interesting": ≥ notice dose rate or ≥ ×interesting background. */
    NOTICE,

    /** "Hot": ≥ warning dose rate or ≥ ×hot background. */
    WARNING,

    /** Safety: ≥ danger dose rate. */
    DANGER,
}

/**
 * Maps dose rate to a colour band using the same breakpoints as the alarm engine
 * ([AlarmConfig] defaults: 1 / 10 / 100 µSv/h, ×3 / ×10 background).
 *
 * Absolute bands: < [elevatedMicroSvH] calm, then elevated, then the alarm ladder.
 * If a background is known (and [AlarmConfig.relativeEnabled]), the ratio bands are evaluated too
 * and the more significant of the two wins, so a ×4 pile on a 0.08 µSv/h background still shows as
 * NOTICE although it is well below 1 µSv/h. Pure Kotlin; colours are ARGB ints.
 */
data class DoseColorScale(
    val alarm: AlarmConfig = AlarmConfig(),
    /** Captured background in µSv/h, or null if not captured yet. */
    val backgroundMicroSvH: Double? = null,
    /** Absolute "above typical background" threshold (CZ/SK outdoor background ≈ 0.08–0.2 µSv/h). */
    val elevatedMicroSvH: Double = 0.3,
    /** Ratio counted as "elevated" when a background is known. */
    val elevatedRatio: Double = 1.5,
) {
    private val bg: Double? = backgroundMicroSvH?.takeIf { it.isFinite() && it > 0.0 }

    fun ratio(doseMicroSvH: Double): Double? = bg?.let { doseMicroSvH / it }

    fun band(doseMicroSvH: Double): MapBand {
        if (!doseMicroSvH.isFinite() || doseMicroSvH < 0) return MapBand.CALM
        // The alarm rungs come from the shared ladder (disabled rungs skipped); only the "elevated" steps are map-specific.
        val abs = when (alarm.doseLevel(doseMicroSvH)) {
            AlarmLevel.DANGER -> MapBand.DANGER
            AlarmLevel.WARNING -> MapBand.WARNING
            AlarmLevel.NOTICE -> MapBand.NOTICE
            else -> if (doseMicroSvH >= elevatedMicroSvH) MapBand.ELEVATED else MapBand.CALM
        }
        val r = if (alarm.relativeEnabled) ratio(doseMicroSvH) else null
        val rel = when (alarm.ratioLevel(r)) {
            AlarmLevel.WARNING -> MapBand.WARNING
            AlarmLevel.NOTICE -> MapBand.NOTICE
            else -> if (r != null && r >= elevatedRatio) MapBand.ELEVATED else MapBand.CALM
        }
        return maxOf(abs, rel)
    }

    /** Band, raised to at least what the app's alarm engine said at that moment. */
    fun band(doseMicroSvH: Double, level: AlarmLevel): MapBand = maxOf(band(doseMicroSvH), level.toBand())

    fun colorArgb(band: MapBand): Int = BAND_ARGB[band.ordinal]

    /**
     * Continuous colour for the heat grids: the viridis [HeatRamp] at [heatPosition] (log scale between the
     * band anchors) so gradients *inside* a band (0.4 vs 0.9 µSv/h on a dump) stay visible. [BAND_ARGB]/[colorArgb]
     * remain the discrete level colours (track, legend dots).
     */
    fun heatColorArgb(doseMicroSvH: Double): Int =
        HeatRamp.colorAt(heatPosition(doseMicroSvH) / MapBand.DANGER.ordinal)

    /**
     * Continuous position on the band ladder, 0 (calm) .. 4 (danger): the log-scale interpolation between
     * the band anchors that [heatColorArgb] colours. Shared with the all-surveys heat map's ramp so both
     * use the same thresholds (alarm ladder, background ratios).
     */
    fun heatPosition(doseMicroSvH: Double): Double {
        val v = if (doseMicroSvH.isFinite() && doseMicroSvH > 0) doseMicroSvH else 1e-3
        val r = if (alarm.relativeEnabled) ratio(v) else null
        // Anchor values for CALM..DANGER on each scale.
        val absAnchors = doubleArrayOf(elevatedMicroSvH / 2.5, elevatedMicroSvH, alarm.doseRateNotice, alarm.doseRateWarning, alarm.doseRateDanger)
        val absPos = position(v, absAnchors)
        return if (r != null) {
            val relAnchors = doubleArrayOf(1.0, elevatedRatio, alarm.relativeInteresting, alarm.relativeHot, alarm.relativeHot * 10)
            // Ratio scale tops out at WARNING (the danger band is absolute-only).
            maxOf(absPos, position(r, relAnchors).coerceAtMost(MapBand.WARNING.ordinal.toDouble()))
        } else absPos
    }

    /** Absolute dose rate (µSv/h) at which [band] starts on [heatPosition]'s scale; legend tick values. */
    fun absoluteAnchorMicroSvH(band: MapBand): Double = when (band) {
        MapBand.CALM -> elevatedMicroSvH / 2.5
        MapBand.ELEVATED -> elevatedMicroSvH
        MapBand.NOTICE -> alarm.doseRateNotice
        MapBand.WARNING -> alarm.doseRateWarning
        MapBand.DANGER -> alarm.doseRateDanger
    }

    companion object {
        /**
         * The shared [LevelPalette] colours (light variant: the heat layers are read on light base maps) plus an olive "elevated"
         * step; kept as ints so this file stays JVM-testable.
         */
        val BAND_ARGB = intArrayOf(
            LevelPalette.color(AlarmLevel.NONE, LevelPalette.Variant.LIGHT),
            0xFF8A9A1E.toInt(), // ELEVATED
            LevelPalette.color(AlarmLevel.NOTICE, LevelPalette.Variant.LIGHT),
            LevelPalette.color(AlarmLevel.WARNING, LevelPalette.Variant.LIGHT),
            LevelPalette.color(AlarmLevel.DANGER, LevelPalette.Variant.LIGHT),
        )

        /** Fractional band position of [v] against ascending [anchors] (log interpolation). */
        internal fun position(v: Double, anchors: DoubleArray): Double {
            if (v <= anchors.first()) return 0.0
            for (i in 0 until anchors.size - 1) {
                val lo = anchors[i]
                val hi = anchors[i + 1]
                if (v < hi) {
                    if (hi <= lo) return (i + 1).toDouble()
                    return i + Axis.logFraction(v, lo, hi)
                }
            }
            return (anchors.size - 1).toDouble()
        }

        fun lerpArgb(a: Int, b: Int, t: Double): Int {
            fun ch(c: Int, s: Int) = (c ushr s) and 0xFF
            fun mix(s: Int) = (ch(a, s) + (ch(b, s) - ch(a, s)) * t).toInt().coerceIn(0, 255)
            return (mix(24) shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
        }

        /** "#RRGGBB" for MapLibre expressions. */
        fun hex(argb: Int): String {
            val digits = "0123456789abcdef"
            val sb = StringBuilder(7).append('#')
            for (shift in intArrayOf(20, 16, 12, 8, 4, 0)) sb.append(digits[(argb ushr shift) and 0xF])
            return sb.toString()
        }
    }
}

fun AlarmLevel.toBand(): MapBand = when (this) {
    AlarmLevel.NONE, AlarmLevel.CONNECTION_LOST -> MapBand.CALM
    AlarmLevel.NOTICE -> MapBand.NOTICE
    AlarmLevel.WARNING -> MapBand.WARNING
    AlarmLevel.DANGER -> MapBand.DANGER
}
