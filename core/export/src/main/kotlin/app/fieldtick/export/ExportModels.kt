package app.fieldtick.export

import app.fieldtick.model.GeoFix
import app.fieldtick.model.Sample

/**
 * Module-local, export-oriented input models. They are deliberately flat and independent of the
 * database schema so that `:core:data` can map whatever it stores into them, and so that importers
 * can produce them from third-party files.
 *
 * Units are fixed: dose rate in µSv/h, count rate in counts per second, distances in metres,
 * times as epoch milliseconds UTC (`wallMs`).
 */

/** One geotagged reading in a track. */
data class ExportTrackPoint(
    val wallMs: Long,
    val lat: Double,
    val lon: Double,
    /** Horizontal accuracy (radius, 68 %), metres; `null` if unknown. */
    val accuracyM: Double? = null,
    val altitudeM: Double? = null,
    val doseRateMicroSvH: Double,
    val cps: Double,
    val comment: String? = null,
    /** Detector temperature, °C, if the source file carried one (newer RadiaCode exports). */
    val temperatureC: Double? = null,
) {
    companion object {
        /** Pairs a detector [sample] with the GPS [fix] that was current when it was received. */
        fun of(sample: Sample, fix: GeoFix, comment: String? = null): ExportTrackPoint = ExportTrackPoint(
            wallMs = sample.wallMs,
            lat = fix.lat,
            lon = fix.lon,
            accuracyM = fix.accuracyM.toDouble(),
            altitudeM = fix.altitudeM,
            doseRateMicroSvH = sample.doseRateMicroSvH,
            cps = sample.cps,
            comment = comment,
        )
    }
}

/** A recorded route. */
data class ExportTrack(
    val name: String,
    /** Device serial, e.g. `RC-110-000042`. `null`/blank is written as `Unknown Device` in `.rctrk`. */
    val deviceSerial: String? = null,
    /** Device model, e.g. `RadiaCode-110` or `RC-110`. */
    val deviceModel: String? = null,
    val points: List<ExportTrackPoint>,
    val comment: String = "",
)

/**
 * One gamma spectrum (and optionally its background).
 *
 * Energy calibration: `E(keV) = a0 + a1·x + a2·x² + a3·x³` at channel position `x` in the ANSI N42.42 convention
 * ("the first channel starts at 0.0"): channel `i` spans `[i, i+1)`, its lower edge is `E(i)` and its centre `E(i + ½)`.
 * Detector coefficients are carried as reported (SpecUtils/InterSpec and radiacode-tools read RadiaCode coefficients
 * this way too), so every format writes them unchanged.
 */
class ExportSpectrum(
    val counts: LongArray,
    val a0: Double,
    val a1: Double,
    val a2: Double,
    /** Real (clock) accumulation time, seconds. */
    val realTimeS: Double,
    /** Live time, seconds, if known. */
    val liveTimeS: Double? = null,
    val startWallMs: Long,
    val endWallMs: Long,
    /** Device serial, e.g. `RC-110-000042`. */
    val serial: String? = null,
    /** Device model, e.g. `RadiaCode-110` or `RC-110`. */
    val model: String? = null,
    val firmware: String? = null,
    val name: String = "",
    val note: String = "",
    /** Optional background spectrum shown/subtracted by viewers. */
    val background: ExportSpectrum? = null,
    /** Cubic term (KC761); 0 for quadratic calibrations. */
    val a3: Double = 0.0,
    /** Where the calibration came from (device or in-app, version, stale); null = not recorded. */
    val calibration: app.fieldtick.model.CalibrationProvenance? = null,
    /** Instrument maker for N42; null = inferred from [model] (RadiaCode names), else written as unknown. */
    val manufacturer: String? = null,
    /** N42 `RadDetectorKindCode` (e.g. `CsI`, `NaI`, `GeigerMueller`); null = inferred, else `Other`. */
    val detectorKind: String? = null,
    /** Free-text crystal / tube description; null = inferred, else left out. */
    val detectorDescription: String? = null,
) {
    /** Energy in keV at the (fractional) channel position [ch]: the lower edge of channel `i` at `ch = i`. */
    fun energyKeV(ch: Double): Double = a0 + ch * (a1 + ch * (a2 + ch * a3))

    /** Energy in keV at the centre of channel [i] (`E(i + ½)`). */
    fun channelCentreKeV(i: Int): Double = energyKeV(i + 0.5)

    /** a0, a1, a2, plus a3 when it is non-zero. */
    val coefficients: List<Double> get() = if (a3 != 0.0) listOf(a0, a1, a2, a3) else listOf(a0, a1, a2)

    /** Sum of all counts. */
    val totalCounts: Long get() = counts.sum()

    /**
     * The "energy = channel number" marker (stored coefficients `[0, 1]`, the audio-input detector before its two-peak
     * calibration): the x axis is channels, not keV, and no export may present it as an energy scale.
     */
    val isUncalibrated: Boolean get() = a3 == 0.0 && a2 == 0.0 && a1 == 1.0 && a0 == 0.0

    fun copy(
        counts: LongArray = this.counts,
        a0: Double = this.a0,
        a1: Double = this.a1,
        a2: Double = this.a2,
        realTimeS: Double = this.realTimeS,
        liveTimeS: Double? = this.liveTimeS,
        startWallMs: Long = this.startWallMs,
        endWallMs: Long = this.endWallMs,
        serial: String? = this.serial,
        model: String? = this.model,
        firmware: String? = this.firmware,
        name: String = this.name,
        note: String = this.note,
        background: ExportSpectrum? = this.background,
        a3: Double = this.a3,
        calibration: app.fieldtick.model.CalibrationProvenance? = this.calibration,
    ): ExportSpectrum = ExportSpectrum(
        counts, a0, a1, a2, realTimeS, liveTimeS, startWallMs, endWallMs,
        serial, model, firmware, name, note, background, a3, calibration,
    )

    override fun equals(other: Any?): Boolean = other is ExportSpectrum &&
        counts.contentEquals(other.counts) && a0 == other.a0 && a1 == other.a1 && a2 == other.a2 &&
        realTimeS == other.realTimeS && liveTimeS == other.liveTimeS &&
        startWallMs == other.startWallMs && endWallMs == other.endWallMs &&
        serial == other.serial && model == other.model && firmware == other.firmware &&
        name == other.name && note == other.note && background == other.background &&
        a3 == other.a3 && calibration == other.calibration

    override fun hashCode(): Int {
        var h = counts.contentHashCode()
        h = 31 * h + a0.hashCode(); h = 31 * h + a1.hashCode(); h = 31 * h + a2.hashCode()
        h = 31 * h + realTimeS.hashCode(); h = 31 * h + (liveTimeS?.hashCode() ?: 0)
        h = 31 * h + startWallMs.hashCode(); h = 31 * h + endWallMs.hashCode()
        h = 31 * h + (serial?.hashCode() ?: 0); h = 31 * h + (model?.hashCode() ?: 0)
        h = 31 * h + (firmware?.hashCode() ?: 0); h = 31 * h + name.hashCode(); h = 31 * h + note.hashCode()
        h = 31 * h + (background?.hashCode() ?: 0)
        return h
    }

    override fun toString(): String =
        "ExportSpectrum(name=$name, serial=$serial, model=$model, channels=${counts.size}, total=$totalCounts, " +
            "realTimeS=$realTimeS, liveTimeS=$liveTimeS, start=$startWallMs, end=$endWallMs, " +
            "cal=$coefficients, background=${background != null})"
}

/** A find / waypoint: a spot or rock the user marked. */
data class ExportFind(
    val name: String,
    val wallMs: Long,
    val lat: Double,
    val lon: Double,
    val doseRateMicroSvH: Double,
    val cps: Double? = null,
    /** Dose rate as a multiple of the local background, if a background was captured. */
    val ratio: Double? = null,
    val note: String = "",
    /** Photo file name (not a path) the app stores alongside, if any. */
    val photoFileName: String? = null,
    val accuracyM: Double? = null,
    val altitudeM: Double? = null,
    /** Device that measured the find (serial or model), for sharing/comparison between friends. */
    val device: String? = null,
)

/**
 * One raw session sample for CSV export. Position fields are `null` when no fix was available.
 */
data class ExportSample(
    val wallMs: Long,
    val doseRateMicroSvH: Double,
    val cps: Double,
    val doseRateErrPct: Double? = null,
    val cpsErrPct: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Double? = null,
    val altitudeM: Double? = null,
    /** Dose rate as a multiple of the background current at that time. */
    val ratio: Double? = null,
    val comment: String? = null,
) {
    companion object {
        /** Maps a detector [sample] and the GPS [fix] current at that time (if any). */
        fun of(sample: Sample, fix: GeoFix?, ratio: Double? = null, comment: String? = null): ExportSample =
            ExportSample(
                wallMs = sample.wallMs,
                doseRateMicroSvH = sample.doseRateMicroSvH,
                cps = sample.cps,
                doseRateErrPct = sample.doseRateErrPct,
                cpsErrPct = sample.cpsErrPct,
                lat = fix?.lat,
                lon = fix?.lon,
                accuracyM = fix?.accuracyM?.toDouble(),
                altitudeM = fix?.altitudeM,
                ratio = ratio,
                comment = comment,
            )
    }
}

/** Helpers for RadiaCode device naming. */
object RadiaCodeNames {
    private val SERIAL = Regex("""^RC-(\d{3}[A-Z]?)-\d+$""", RegexOption.IGNORE_CASE)
    private val SHORT_MODEL = Regex("""^RC-?(\d{3}[A-Z]?)$""", RegexOption.IGNORE_CASE)
    private val LONG_MODEL = Regex("""^RadiaCode[- ]?(\d{3}[A-Z]?)$""", RegexOption.IGNORE_CASE)

    /**
     * The model name RadiaCode tools use (`RadiaCode-110`), derived from a model string
     * (`RC-110`, `RadiaCode-110`, `radiacode 103G`) or, failing that, from the serial
     * (`RC-110-000042`). Returns `null` if neither is recognisable.
     */
    fun modelName(model: String?, serial: String?): String? {
        val m = model?.trim().orEmpty()
        LONG_MODEL.matchEntire(m)?.let { return "RadiaCode-" + it.groupValues[1].uppercase() }
        SHORT_MODEL.matchEntire(m)?.let { return "RadiaCode-" + it.groupValues[1].uppercase() }
        SERIAL.matchEntire(m)?.let { return "RadiaCode-" + it.groupValues[1].uppercase() }
        SERIAL.matchEntire(serial?.trim().orEmpty())?.let { return "RadiaCode-" + it.groupValues[1].uppercase() }
        return m.ifEmpty { null }
    }

    /** True if [s] looks like a RadiaCode serial number (`RC-110-000042`). */
    fun isSerial(s: String?): Boolean = s != null && SERIAL.matches(s.trim())

    /**
     * What a device string may show in public text: a serial becomes its model (`RC-110-000042` →
     * `RadiaCode-110`), a model is normalised (`RC-110` → `RadiaCode-110`), anything else is returned
     * trimmed. Null/blank → null.
     */
    fun publicDevice(device: String?): String? {
        val d = device?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (isSerial(d)) modelName(null, d) else modelName(d, null)
    }
}
