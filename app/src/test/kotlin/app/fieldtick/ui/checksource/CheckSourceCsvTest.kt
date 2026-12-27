package app.fieldtick.ui.checksource

import app.fieldtick.data.db.CheckSourceRecord
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.signal.DriftSettings
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CheckSourceCsvTest {
    private val drift = DriftSettings()
    private val t0 = 1_700_000_000_000L // 2023-11-14T22:13:20Z
    private val day = 86_400_000L

    private fun source(name: String, id: Long = 1, halfLife: Double? = null) = CheckSourceRecord(id = id, name = name, halfLifeDays = halfLife, createdAtWallMs = 0)

    @Test fun headerRowsDriftColumnsAndPseudonymousDetector() {
        val runs = (1L..4L).map { CheckSourceRepositoryRecords.run(1, wallMs = t0 + it * day, net = if (it == 4L) 70.0 else 90.0).copy(id = it) }
        val lines = CheckSourceCsv.build(listOf(source("Salt")), runs, drift).trimEnd().split("\r\n")
        assertThat(lines.first()).isEqualTo(CheckSourceCsv.HEADER)
        assertThat(lines).hasSize(5)
        val header = CheckSourceCsv.HEADER.split(",")
        val cols = lines[4].split(",")
        assertThat(cols).hasSize(header.size)
        fun col(name: String) = cols[header.indexOf(name)]
        assertThat(col("time_utc")).isEqualTo("2023-11-18T22:13:20Z")
        assertThat(col("net_cps")).isEqualTo("70")
        assertThat(col("status")).isEqualTo("BELOW")
        assertThat(col("deviation_percent").toDouble()).isWithin(0.01).of(-22.22)
        assertThat(col("expected_net_cps")).isEqualTo("90")
        assertThat(col("detector_id")).matches("D[0-9a-f]{6}")
        assertThat(lines.joinToString("\n")).doesNotContain("RC-110-000042")
        assertThat(col("temperature_c")).isEmpty()
        assertThat(lines[1].split(",")[header.indexOf("status")]).isEqualTo("REFERENCE_RUN")
    }

    @Test fun differentDetectorsGetDifferentIdsAndSeparateReferences() {
        val a = (1L..3L).map { CheckSourceRepositoryRecords.run(1, wallMs = t0 + it * day).copy(id = it) }
        val b = (1L..3L).map { CheckSourceRepositoryRecords.run(1, wallMs = t0 + it * day + 1, net = 40.0, deviceKey = "SYN-0002").copy(id = 10 + it) }
        val csv = CheckSourceCsv.build(listOf(source("Salt")), a + b, drift)
        val header = CheckSourceCsv.HEADER.split(",")
        val rows = csv.trimEnd().split("\r\n").drop(1).map { it.split(",") }
        assertThat(rows.map { it[header.indexOf("detector_id")] }.toSet()).hasSize(2)
        assertThat(rows.map { it[header.indexOf("status")] }.toSet()).containsExactly("REFERENCE_RUN") // 3 runs each: nobody judged against the other detector
    }

    @Test fun namesAreQuotedAndCannotInjectFormulas() {
        val run = CheckSourceRepositoryRecords.run(1, wallMs = t0)
        val csv = CheckSourceCsv.build(listOf(source("Rod, \"thoriated\""), source("=HYPERLINK(\"x\")", id = 2)), listOf(run.copy(id = 1), run.copy(id = 2, sourceId = 2)), drift)
        assertThat(csv).contains("\"Rod, \"\"thoriated\"\"\"")
        assertThat(csv).contains("'=HYPERLINK(\"\"x\"\")")
        assertThat(csv).doesNotContain(",=HYPERLINK")
    }

    @Test fun settingsAreClampedToSaneRanges() {
        val s = CheckSourceSettings.from(UiPrefs(checkSourceTargetPercent = 0f, checkSourceMaxMinutes = 0, checkSourceReferenceRuns = 1, checkSourceDriftSigma = 99f, checkSourceDriftPercent = 500, checkSourceReminderDays = 0))
        assertThat(s.config.targetRelativeUncertainty).isWithin(1e-9).of(0.005)
        assertThat(s.config.sourceMaxMs).isEqualTo(60_000)
        assertThat(s.drift.referenceRuns).isEqualTo(2)
        assertThat(s.drift.sigmaLimit).isEqualTo(10.0)
        assertThat(s.drift.percentLimit).isEqualTo(90.0)
        assertThat(s.reminderDays).isEqualTo(1)
        val d = CheckSourceSettings.from(UiPrefs())
        assertThat(d.config.targetRelativeUncertainty).isWithin(1e-9).of(0.03)
        assertThat(d.drift).isEqualTo(DriftSettings())
        assertThat(d.reminder).isFalse()
    }

    @Test fun sigmaDecidesTheDecimals() {
        val l = java.util.Locale.US
        assertThat(fmtWithSigma(90.0, 2.236, l)).isEqualTo("90.0")
        assertThat(fmtWithSigma(2.236, 2.236, l)).isEqualTo("2.2")
        assertThat(fmtWithSigma(50.0, 0.168, l)).isEqualTo("50.00")
        assertThat(fmtWithSigma(0.168, 0.168, l)).isEqualTo("0.17")
        assertThat(fmtPercentDeviation(14.4, l)).isEqualTo("14")
        assertThat(fmtPercentDeviation(3.26, l)).isEqualTo("3.3")
    }
}
