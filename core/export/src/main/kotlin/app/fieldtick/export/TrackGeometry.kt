package app.fieldtick.export

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.coverage.TrackJumps

/** Splitting tracks into segments and colouring them by dose-rate band. */
object TrackGeometry {
    /** Default gap after which a track is split into a new segment (GPS loss, pause). */
    const val DEFAULT_MAX_GAP_MS: Long = 5 * 60_000L

    /**
     * Splits [points] (assumed time-ordered) into segments wherever consecutive points are more
     * than [maxGapMs] apart (`<= 0` disables the time split) or a jump ([TrackJumps]: a large displacement at an implausible
     * speed) apart. Points with non-finite coordinates are
     * dropped. Empty segments are never returned.
     */
    fun segments(points: List<ExportTrackPoint>, maxGapMs: Long = DEFAULT_MAX_GAP_MS): List<List<ExportTrackPoint>> {
        val out = ArrayList<List<ExportTrackPoint>>()
        var cur = ArrayList<ExportTrackPoint>()
        var prev: ExportTrackPoint? = null
        for (p in points) {
            if (!p.lat.isFinite() || !p.lon.isFinite()) continue
            // A teleport (first fix far from the last, resumed elsewhere) is never joined by a straight line.
            val jump = prev != null && TrackJumps.isJump(prev.lat, prev.lon, p.lat, p.lon, p.wallMs - prev.wallMs)
            if (prev != null && cur.isNotEmpty() && (jump || (maxGapMs > 0 && p.wallMs - prev.wallMs > maxGapMs))) {
                out += cur
                cur = ArrayList()
            }
            cur += p
            prev = p
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    /**
     * Splits one segment into runs of the same band. Adjacent runs **share** their boundary point,
     * so a drawn line has no gaps: the edge between points `i-1` and `i` takes the band of point `i`.
     * Runs with fewer than two points are omitted.
     */
    fun bandRuns(segment: List<ExportTrackPoint>, bands: DoseBands): List<Pair<DoseBand, List<ExportTrackPoint>>> {
        if (segment.size < 2) return emptyList()
        val out = ArrayList<Pair<DoseBand, List<ExportTrackPoint>>>()
        var band = bands.bandFor(segment[1].doseRateMicroSvH)
        var run = arrayListOf(segment[0], segment[1])
        for (i in 2 until segment.size) {
            val b = bands.bandFor(segment[i].doseRateMicroSvH)
            if (b == band) {
                run += segment[i]
            } else {
                out += band to run
                run = arrayListOf(segment[i - 1], segment[i])
                band = b
            }
        }
        out += band to run
        return out
    }
}

/**
 * A dose-rate band: applies from [minMicroSvH] (inclusive) up to the next band's minimum.
 * [rgb] is `0xRRGGBB`.
 */
data class DoseBand(val minMicroSvH: Double, val rgb: Int, val label: String) {
    /** `#RRGGBB`. */
    val hex: String get() = "#" + String.format(java.util.Locale.ROOT, "%06X", rgb and 0xFFFFFF)

    /** KML `aabbggrr` colour (opaque). */
    val kmlColor: String
        get() {
            val r = (rgb shr 16) and 0xFF
            val g = (rgb shr 8) and 0xFF
            val b = rgb and 0xFF
            return String.format(java.util.Locale.ROOT, "ff%02x%02x%02x", b, g, r)
        }
}

/**
 * An ordered set of [DoseBand]s. The first band should start at 0.
 *
 * Colour decision (design pass, owner decision pending): the export bands are deliberately NOT the `LevelPalette` levels. They
 * are a five-step green, yellow, orange, red, purple scale for foreign viewers (Google Earth, GIS) on arbitrary and satellite
 * base maps, where the app's darker "notice" amber and its purple top step (which means "connection lost" in the app, not
 * "above danger") would read differently. Proposal if the owner wants one vocabulary: top band becomes `LevelPalette` DANGER
 * (LIGHT) and the purple step is dropped, the rest map to NONE/NOTICE/WARNING; that changes every exported KML/GPX style, so it
 * is not done here.
 */
class DoseBands(bands: List<DoseBand>) {
    val bands: List<DoseBand> = bands.sortedBy { it.minMicroSvH }

    init {
        require(this.bands.isNotEmpty()) { "At least one band required" }
    }

    /** The band containing [doseRateMicroSvH]; NaN and negatives map to the lowest band. */
    fun bandFor(doseRateMicroSvH: Double): DoseBand {
        if (!(doseRateMicroSvH >= bands[0].minMicroSvH)) return bands[0]
        return bands.last { doseRateMicroSvH >= it.minMicroSvH }
    }

    fun indexOf(band: DoseBand): Int = bands.indexOf(band)

    companion object {
        /** Green / yellow / orange / red / purple, split at 0.3 and at the alarm ladder (1, 10, 100 µSv/h). */
        fun fromAlarmConfig(cfg: AlarmConfig = AlarmConfig()): DoseBands {
            val notice = cfg.doseRateNotice
            val warn = cfg.doseRateWarning
            val danger = cfg.doseRateDanger
            val elevated = minOf(0.3, notice * 0.3)
            fun f(v: Double) = ExportFormat.significant(v, 3, 3)
            return DoseBands(
                listOf(
                    DoseBand(0.0, 0x2E7D32, "< ${f(elevated)} µSv/h"),
                    DoseBand(elevated, 0xF9A825, "${f(elevated)}–${f(notice)} µSv/h"),
                    DoseBand(notice, 0xEF6C00, "${f(notice)}–${f(warn)} µSv/h"),
                    DoseBand(warn, 0xC62828, "${f(warn)}–${f(danger)} µSv/h"),
                    DoseBand(danger, 0x6A1B9A, "≥ ${f(danger)} µSv/h"),
                ),
            )
        }

        val DEFAULT: DoseBands = fromAlarmConfig()
    }
}
