package app.fieldtick.car

import app.fieldtick.car.SyntheticDrive.T0
import app.fieldtick.export.BgeigieLogReader
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.StringReader

class DriveExportTest {
    private val samples = SyntheticDrive.drive(120 to 14.0) { i -> if (i in 60..64) 200.0 else SyntheticDrive.noisyBg(i) }
    private val analysis = DriveAnalyzer.analyze(samples)
    private val pin = RevisitPin(T0 + 30_000, 50.001, 14.002, 5f, 50.4, 0.2, 20.0, tooFast = true)

    @Test fun safecastLogRoundTripsThroughTheBgeigieReaderWithTheNanoConversion() {
        val log = DriveExport.safecastLog(samples, deviceId = "4242")
        val r = BgeigieLogReader.read(StringReader(log))
        assertThat(r.badChecksumRows).isEqualTo(0)
        assertThat(r.malformedRows).isEqualTo(0)
        assertThat(r.points).hasSize(samples.size)
        assertThat(r.deviceId).isEqualTo("4242")
        assertThat(r.device).isEqualTo(BgeigieLogReader.Device.NANO)
        // In the quiet part the dose read back (cpm / 334) is the FieldTick dose, 0.10 uSv/h.
        val quiet = r.points[40]
        assertThat(quiet.doseRateMicroSvH).isWithin(0.01).of(0.10)
        assertThat(quiet.lat).isWithin(1e-5).of(SyntheticDrive.LAT)
        assertThat(quiet.lon).isWithin(1e-5).of(samples[40].lon!!)
        assertThat(quiet.cpm).isWithin(1.0).of(quiet.doseRateMicroSvH * 334.0)
        // The spike lifts the rolling-minute CPM.
        assertThat(r.points[70].cpm).isGreaterThan(r.points[40].cpm)
        assertThat(log).contains("CPM derived from dose rate at 334 CPM per uSv/h")
    }

    @Test fun safecastLogWritesVoidGpsForSamplesWithoutAPosition() {
        val s = samples.take(20).mapIndexed { i, x -> if (i == 10) x.copy(lat = null, lon = null) else x }
        val r = BgeigieLogReader.read(StringReader(DriveExport.safecastLog(s)))
        assertThat(r.points).hasSize(20)
        assertThat(r.noFixRows).isEqualTo(1)
        assertThat(r.points[10].lat).isNull()
    }

    @Test fun nmeaCoordinatesCarryAndKeepTheirDigits() {
        assertThat(DriveExport.nmea(50.5, 2)).isEqualTo("5030.0000")
        assertThat(DriveExport.nmea(14.25, 3)).isEqualTo("01415.0000")
        assertThat(DriveExport.nmea(-122.4194, 3)).isEqualTo("12225.1640")
        assertThat(DriveExport.nmea(49.99999999, 2)).isEqualTo("5000.0000")
    }

    @Test fun gpxHasTheTrackAndWaypointsForHotspotsAndPins() {
        val gpx = DriveExport.gpx("Drive", samples, analysis.hotspots, listOf(pin))
        assertThat(gpx).contains("<trkpt")
        assertThat(gpx.split("<wpt").size - 1).isEqualTo(analysis.hotspots.size + 1)
        assertThat(gpx).contains("To revisit")
        assertThat(gpx).contains("Hotspot 1")
        assertThat(gpx).contains("passed too fast to localise")
    }

    @Test fun kmlHasPlacemarksForHotspotsAndPins() {
        val kml = DriveExport.kml("Drive", samples, analysis.hotspots, listOf(pin))
        assertThat(kml).contains("<Placemark")
        assertThat(kml).contains("To revisit")
    }

    @Test fun waypointLabelsAreLocalisable() {
        val labels = DriveExportLabels(hotspot = "Anomálie", revisit = "Vrátit se", hotspotNote = "Anomálie u silnice", tooFastNote = "příliš rychle")
        val w = DriveExport.waypoints(analysis.hotspots, listOf(pin), labels)
        assertThat(w.first().name).startsWith("Anomálie")
        assertThat(w.last().name).isEqualTo("Vrátit se")
        assertThat(w.last().note).contains("příliš rychle")
    }

    @Test fun samplesCsvHasOneRowPerSample() {
        val csv = DriveExport.samplesCsv(samples)
        val lines = csv.trim().split("\r\n")
        assertThat(lines).hasSize(samples.size + 1)
        assertThat(lines.first()).startsWith("time_utc,unix_ms,latitude,longitude")
    }

    @Test fun binsCsvHasOneRowPerBinWithTheTooFastFlag() {
        val csv = DriveExport.binsCsv(analysis.bins)
        val lines = csv.trim().split("\r\n")
        assertThat(lines).hasSize(analysis.bins.size + 1)
        assertThat(lines.first()).isEqualTo(DriveExport.BIN_COLUMNS.joinToString(","))
        assertThat(lines[1].split(",")).hasSize(DriveExport.BIN_COLUMNS.size)
        assertThat(lines.drop(1).map { it.split(",").last() }.toSet()).containsExactly("1") // 50.4 km/h is above 50
    }

    @Test fun samplesWithoutPositionAreLeftOutOfTheTrack() {
        val t = DriveExport.track("x", samples.take(10).mapIndexed { i, s -> if (i < 3) s.copy(lat = null, lon = null) else s })
        assertThat(t.points).hasSize(7)
    }
}
