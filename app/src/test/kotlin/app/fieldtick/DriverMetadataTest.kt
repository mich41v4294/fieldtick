package app.fieldtick

import app.fieldtick.detector.DetectorSensorKind
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.InstalledDrivers
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.transportKind
import app.fieldtick.model.TransportKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Every driver the app registers declares its metadata (sensor, link family, poll period); nothing else keeps a list of ids. */
class DriverMetadataTest {
    private val drivers = DriverRegistry(AppGraph.DRIVERS()).drivers

    private val expectedSensor = mapOf(
        "radiacode" to DetectorSensorKind.SCINTILLATOR, "simulator" to DetectorSensorKind.SCINTILLATOR,
        "raysid" to DetectorSensorKind.SCINTILLATOR, "opengamma" to DetectorSensorKind.SCINTILLATOR,
        "shproto" to DetectorSensorKind.SCINTILLATOR, "kc761" to DetectorSensorKind.SCINTILLATOR,
        "scinticore" to DetectorSensorKind.SCINTILLATOR, "scinticore-sim" to DetectorSensorKind.SCINTILLATOR,
        "bgeigie" to DetectorSensorKind.GEIGER, "multigeiger" to DetectorSensorKind.GEIGER,
        "radpro" to DetectorSensorKind.GEIGER, "gqgmc" to DetectorSensorKind.GEIGER,
        "line-geiger" to DetectorSensorKind.GEIGER, "uradmonitor" to DetectorSensorKind.GEIGER,
        // varies per unit: Atom by model, json-http / audio-input by what is attached
        "atom" to DetectorSensorKind.UNKNOWN,
        "json-http" to DetectorSensorKind.UNKNOWN, "audio-input" to DetectorSensorKind.UNKNOWN,
    )

    @Test fun everyRegisteredDriverIsCoveredByTheExpectedSensorTable() {
        assertThat(drivers.map { it.id }.toSet()).isEqualTo(expectedSensor.keys)
        for (d in drivers) assertThat(d.sensorKind).isEqualTo(expectedSensor.getValue(d.id))
    }

    @Test fun everyDriverHasATransportFamilyMatchingOneOfItsLinks() {
        for (d in drivers) {
            val kind = d.defaultTransportKind
            assertThat(kind).isNotNull()
            if (!d.isSimulator) assertThat(d.links.map { it.transportKind }).contains(kind)
        }
    }

    @Test fun pollPeriodsAreDeclaredOnlyByHttpPollDrivers() {
        for (d in drivers) {
            val period = d.minPollPeriodMs ?: continue
            assertThat(d.links.any { it is LinkProfile.HttpPoll }).isTrue()
            assertThat(period).isAtLeast(1_000L)
        }
        assertThat(drivers.first { it.id == "uradmonitor" }.minPollPeriodMs).isEqualTo(20_000L)
    }

    @Test fun theStoredHistoryTableEqualsTheDriversMetadata() {
        val table = InstalledDrivers.STORED_HISTORY_TRANSPORTS
        assertThat(table.keys).isEqualTo(drivers.map { it.id }.toSet())
        for (d in drivers) assertThat(table.getValue(d.id)).isEqualTo(d.defaultTransportKind)
        assertThat(table.getValue("radiacode")).isEqualTo(TransportKind.BLE)
    }
}
