package app.fieldtick.ui.calibration

import app.fieldtick.detector.calibration.CalibrationOrigin
import app.fieldtick.detector.calibration.CalibrationPeakRecord
import app.fieldtick.detector.calibration.CalibrationRecord
import app.fieldtick.signal.calibration.ReferenceSource
import app.fieldtick.signal.calibration.SessionSnapshot
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A calibration run in progress, saved so it survives FieldTick being closed by the system during a long measurement
 * (`calibration-wizard.json` next to `energy-calibration.json`). Only for the detector [deviceKey] with [channels]
 * channels; dropped when the user leaves the wizard from its first page or starts over.
 */
@Serializable
internal data class CalibrationDraft(
    val version: Int = VERSION,
    val savedWallMs: Long,
    val deviceKey: String,
    val deviceLabel: String? = null,
    val channels: Int,
    /** The calibration in effect when the run began (stored convention, a3 included when non-zero). */
    val oldCoefficients: List<Double>,
    val maxDegree: Int,
    val cubicDetector: Boolean,
    val page: String,
    val selected: List<String>,
    val queue: List<String>,
    val queueIndex: Int,
    val degree: String,
    val captures: List<Capture> = emptyList(),
    val placed: Map<Double, Double> = emptyMap(),
    val toggled: Map<Double, Boolean> = emptyMap(),
    val running: Running? = null,
    val pendingWrite: Pending? = null,
) {
    @Serializable
    data class Capture(val source: String, val counts: List<Double>, val durationS: Double)

    @Serializable
    data class Running(
        val source: String,
        val lastCounts: List<Long>,
        val lastDurationS: Double,
        val net: List<Double>,
        val netDurationS: Double,
        val restarted: Boolean,
    )

    /** A write or restore whose outcome was not confirmed (the link dropped): checked when the detector is back. */
    @Serializable
    data class Pending(
        val restore: Boolean,
        val target: List<Double>,
        val before: List<Double>,
        val createdBackup: Boolean,
        /** What goes into the history when the detector turns out to hold [target]. */
        val record: Record,
    )

    /** The parts of a [app.fieldtick.detector.calibration.CalibrationRecord] a pending write needs (its id and number come later). */
    @Serializable
    data class Record(
        val origin: String,
        val coefficients: List<Double>,
        val coefficientSigma: List<Double> = emptyList(),
        val channels: Int,
        val peaks: List<Peak> = emptyList(),
        val rmsResidualKeV: Double = 0.0,
        val rSquared: Double = 1.0,
        val warnings: List<String> = emptyList(),
        val sources: List<String> = emptyList(),
        val deviceCoefficients: List<Double>? = null,
    ) {
        fun toRecord() = CalibrationRecord(
            id = "", version = 0, createdWallMs = 0, origin = CalibrationOrigin.valueOf(origin), coefficients = coefficients,
            coefficientSigma = coefficientSigma, channels = channels,
            peaks = peaks.map { CalibrationPeakRecord(it.channel, it.channelSigma, it.energyKeV, it.label) },
            rmsResidualKeV = rmsResidualKeV, rSquared = rSquared, warnings = warnings, sources = sources, deviceCoefficients = deviceCoefficients,
        )

        companion object {
            fun of(r: CalibrationRecord) = Record(
                r.origin.name, r.coefficients, r.coefficientSigma, r.channels, r.peaks.map { Peak(it.channel, it.channelSigma, it.energyKeV, it.label) },
                r.rmsResidualKeV, r.rSquared, r.warnings, r.sources, r.deviceCoefficients,
            )
        }
    }

    @Serializable
    data class Peak(val channel: Double, val channelSigma: Double, val energyKeV: Double, val label: String = "")

    fun snapshot(): SessionSnapshot? = runCatching {
        SessionSnapshot(
            captures.map { SessionSnapshot.CaptureSnapshot(ReferenceSource.valueOf(it.source), it.counts.toDoubleArray(), it.durationS) },
            placed, toggled,
            running?.let {
                SessionSnapshot.RunningSnapshot(
                    ReferenceSource.valueOf(it.source), it.lastCounts.toLongArray(), it.lastDurationS, it.net.toDoubleArray(), it.netDurationS, it.restarted,
                )
            },
        )
    }.getOrNull()

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val VERSION = 1

        /** A run saved longer ago than this is not offered again (the source has long been put away). */
        const val MAX_AGE_MS = 24L * 3600_000L

        private val json = Json { ignoreUnknownKeys = true; allowSpecialFloatingPointValues = true }

        fun decode(text: String?): CalibrationDraft? {
            if (text.isNullOrBlank()) return null
            return runCatching { json.decodeFromString(serializer(), text) }.getOrNull()?.takeIf { it.version == VERSION }
        }

        fun captures(s: SessionSnapshot) = s.captures.map { Capture(it.source.name, it.counts.toList(), it.durationS) }

        fun running(s: SessionSnapshot) = s.running?.let {
            Running(it.source.name, it.lastCounts.toList(), it.lastDurationS, it.net.toList(), it.netDurationS, it.restarted)
        }
    }
}
