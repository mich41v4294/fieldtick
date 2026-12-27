package app.fieldtick.ui.checksource

import app.fieldtick.data.db.CheckRunRecord
import app.fieldtick.data.db.CheckSourceRecord
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.signal.CheckPoint
import app.fieldtick.signal.CheckReference
import app.fieldtick.signal.CheckSourceConfig
import app.fieldtick.signal.CheckSourceHistory
import app.fieldtick.signal.DriftSettings
import app.fieldtick.signal.RunEvaluation
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt

/** A background counted this recently is offered for reuse. */
const val REUSABLE_BACKGROUND_MAX_AGE_MS = 2 * 3_600_000L

/** The check-source preferences as the statistics want them; out-of-range stored values are clamped. */
data class CheckSourceSettings(
    val config: CheckSourceConfig,
    val drift: DriftSettings,
    val reminder: Boolean,
    val reminderDays: Int,
) {
    companion object {
        fun from(p: UiPrefs) = CheckSourceSettings(
            config = CheckSourceConfig(
                targetRelativeUncertainty = (p.checkSourceTargetPercent / 100.0).coerceIn(0.005, 0.25),
                sourceMaxMs = p.checkSourceMaxMinutes.coerceIn(1, 60) * 60_000L,
            ),
            drift = DriftSettings(
                referenceRuns = p.checkSourceReferenceRuns.coerceIn(2, 10),
                sigmaLimit = p.checkSourceDriftSigma.toDouble().coerceIn(1.0, 10.0),
                percentLimit = p.checkSourceDriftPercent.toDouble().coerceIn(0.0, 90.0),
            ),
            reminder = p.checkSourceReminder,
            reminderDays = p.checkSourceReminderDays.coerceIn(1, 365),
        )
    }
}

/** One detector in a source's history; [key] is the driver's storage key (a serial for most drivers: shown only as a short tail). */
data class DetectorChoice(
    val driver: String,
    val key: String,
    val model: String,
    val simulated: Boolean,
    /** Last characters of [key] when two detectors of the same model have runs (so they can be told apart), else null. */
    val tail: String?,
) {
    val id: String get() = idOf(driver, key, simulated)

    companion object {
        fun idOf(driver: String, key: String, simulated: Boolean) = "$driver|$key|$simulated"
    }
}

data class HistoryRow(val run: CheckRunRecord, val evaluation: RunEvaluation)

/** The history of one source on one detector, judged against its reference. */
data class HistoryUi(
    val detectors: List<DetectorChoice>,
    val selected: DetectorChoice?,
    /** Oldest first. */
    val rows: List<HistoryRow>,
    val reference: CheckReference?,
    val referenceRuns: Int,
) {
    val latest: HistoryRow? get() = rows.lastOrNull()
}

object CheckSourceModel {
    fun point(r: CheckRunRecord) = CheckPoint(r.id, r.wallMs, r.netCps, r.netCpsSigma)

    fun detectors(runs: List<CheckRunRecord>): List<DetectorChoice> {
        val distinct = runs.sortedByDescending { it.wallMs }
            .distinctBy { DetectorChoice.idOf(it.deviceDriver, it.deviceKey, it.simulated) }
        val modelCount = distinct.groupingBy { it.deviceModel }.eachCount()
        return distinct.map {
            DetectorChoice(
                it.deviceDriver, it.deviceKey, it.deviceModel, it.simulated,
                tail = if ((modelCount[it.deviceModel] ?: 0) > 1) it.deviceKey.takeLast(4).takeIf { t -> t.isNotBlank() } else null,
            )
        }
    }

    /** [preferred] (the connected detector) wins when it has runs; otherwise the detector with the newest run. */
    fun build(source: CheckSourceRecord, runs: List<CheckRunRecord>, selectedId: String?, preferredId: String?, drift: DriftSettings): HistoryUi {
        val detectors = detectors(runs)
        val selected = detectors.firstOrNull { it.id == selectedId } ?: detectors.firstOrNull { it.id == preferredId } ?: detectors.firstOrNull()
        val mine = runs.filter { selected != null && DetectorChoice.idOf(it.deviceDriver, it.deviceKey, it.simulated) == selected.id }.sortedBy { it.wallMs }
        val evals = CheckSourceHistory.evaluate(mine.map(::point), source.halfLifeDays, drift)
        val byId = evals.associateBy { it.point.id }
        val rows = mine.mapNotNull { r -> byId[r.id]?.let { HistoryRow(r, it) } }
        return HistoryUi(detectors, selected, rows, CheckSourceHistory.reference(mine.map(::point), source.halfLifeDays, drift), drift.referenceRuns)
    }

    /** Percent deviation rounded the way the wording shows it ("14 % below"). */
    fun roundedPercent(e: RunEvaluation): Int = abs(e.deviationPercent ?: 0.0).roundToInt()
}

/** CSV of the log (RFC 4180, UTC ISO times, `.` decimals so spreadsheets parse it the same everywhere). */
object CheckSourceCsv {
    const val HEADER = "time_utc,source,detector_model,detector_id,simulated,source_cps,source_cps_sigma,background_cps,background_cps_sigma," +
        "background_reused,net_cps,net_cps_sigma,net_dose_uSv_h,net_dose_sigma_uSv_h,source_seconds,background_seconds,stop_reason," +
        "target_relative_uncertainty_percent,temperature_c,battery_percent,expected_net_cps,deviation_percent,sigma_distance,status"

    /**
     * [runs] of every source in [sources]. The detector column is a short pseudonym (`D` + 6 hex digits of a hash of the
     * driver and storage key): a CSV is meant to be shared, a serial number is not.
     */
    fun build(sources: List<CheckSourceRecord>, runs: List<CheckRunRecord>, drift: DriftSettings): String {
        val out = StringBuilder(HEADER).append("\r\n")
        for (source in sources) {
            val mine = runs.filter { it.sourceId == source.id }
            val byDetector = mine.groupBy { DetectorChoice.idOf(it.deviceDriver, it.deviceKey, it.simulated) }
            val evals = HashMap<Long, RunEvaluation>()
            for ((_, group) in byDetector) {
                CheckSourceHistory.evaluate(group.map(CheckSourceModel::point), source.halfLifeDays, drift).forEach { evals[it.point.id] = it }
            }
            for (r in mine.sortedBy { it.wallMs }) {
                val e = evals[r.id]
                out.append(
                    listOf(
                        iso(r.wallMs), text(source.name), text(r.deviceModel), detectorId(r.deviceDriver, r.deviceKey), r.simulated.toString(),
                        num(r.sourceCps), num(r.sourceCpsSigma), num(r.backgroundCps), num(r.backgroundCpsSigma),
                        r.backgroundReused.toString(), num(r.netCps), num(r.netCpsSigma), num(r.netDoseMicroSvH), num(r.netDoseSigma),
                        (r.sourceDurationMs / 1000).toString(), (r.backgroundDurationMs / 1000).toString(), r.stopReason,
                        num(r.targetRelativeUncertainty * 100), num(r.temperatureC), r.batteryPct?.toString().orEmpty(),
                        num(e?.expectedCps), num(e?.deviationPercent), num(e?.z), e?.state?.name.orEmpty(),
                    ).joinToString(","),
                ).append("\r\n")
            }
        }
        return out.toString()
    }

    fun detectorId(driver: String, key: String): String {
        val h = MessageDigest.getInstance("SHA-256").digest("$driver|$key".toByteArray())
        return "D" + h.take(3).joinToString("") { "%02x".format(it) }
    }

    private fun iso(ms: Long): String = java.time.Instant.ofEpochMilli(ms).toString()

    private fun num(v: Double?): String = if (v == null || !v.isFinite()) "" else java.math.BigDecimal(v).round(java.math.MathContext(6)).stripTrailingZeros().toPlainString()

    /** Quoted when needed; a leading `=`, `+`, `-` or `@` is neutralised so a spreadsheet never runs a source name as a formula. */
    private fun text(s: String): String {
        val safe = if (s.isNotEmpty() && s[0] in "=+-@\t\r") "'$s" else s
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }
}
