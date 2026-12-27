package app.fieldtick.ui.detectoradd

import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.session.Target
import app.fieldtick.ui.diagnostics.DebugRedactor
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.zip.ZipFile

class DetectorGuideReportTest {
    private lateinit var directory: File
    private val serial = "unit-ABC123"
    private val mac = "C4:4F:33:12:AB:9E"

    @Before fun setUp() {
        directory = Files.createTempDirectory("fieldtick-guide-test").toFile()
    }

    @After fun tearDown() {
        directory.deleteRecursively()
    }

    @Test fun `zip contains manifest notes readings events settings and redacted diagnostics`() {
        val output = File(directory, "report.zip")
        DetectorGuideReportWriter.write(output, report(), DebugRedactor("test-salt"))
        val entries = readEntries(output)

        assertThat(entries.keys).containsAtLeast(
            "manifest.json",
            "README.txt",
            "notes.txt",
            "notes.json",
            "readings.jsonl",
            "events.jsonl",
            "observations.jsonl",
            "settings.json",
            "app-settings.json",
            "diagnostics.txt",
            "logs.txt",
        )
        entries.keys.forEach { name ->
            assertThat(name.startsWith("/")).isFalse()
            assertThat(name.contains("..")).isFalse()
            assertThat(name.contains('\\')).isFalse()
        }
        val text = entries.mapValues { String(it.value, Charsets.UTF_8) }
        val allText = text.values.joinToString("\n")
        listOf(serial, "000042", mac, "50.3729", "12.9186", "alex.tester@example.com", "Alex").forEach { secret ->
            assertThat(allText).doesNotContain(secret)
        }
        assertThat(text.getValue("README.txt")).contains("FieldTick detector addition report")
        assertThat(text.getValue("notes.txt")).contains("Dose rate increased")
        assertThat(text.getValue("readings.jsonl")).contains("doseRateMicroSvH")
        assertThat(text.getValue("events.jsonl")).contains("DeviceNotice")

        val manifest = Json.parseToJsonElement(text.getValue("manifest.json")).jsonObject
        assertThat(manifest.getValue("schema").toString()).isEqualTo("\"fieldtick.detector-guide-report\"")
        assertThat(manifest.getValue("readingCount").toString()).isEqualTo("1")
        assertThat(manifest.getValue("actionCount").toString()).isEqualTo("1")
        assertThat(text.getValue("settings.json")).doesNotContain(serial)
        assertThat(text.getValue("app-settings.json")).doesNotContain("Alex")
    }

    @Test fun `entry and payload limits are enforced`() {
        val output = File(directory, "limited.zip")
        val large = report().copy(
            actions = listOf(
                DetectorGuideAction(
                    id = "large",
                    kind = DetectorGuideActionKind.CUSTOM,
                    title = "Large note",
                    instruction = "x".repeat(1_000),
                    createdAtWallMs = 1,
                    note = "y".repeat(5_000),
                ),
            ),
            logs = List(20) { "log line ${"z".repeat(200)}" },
        )
        DetectorGuideReportWriter.write(
            output,
            large,
            DebugRedactor("test-salt"),
            DetectorGuideReportLimits(maxEntryBytes = 128, maxTotalBytes = 4_096),
        )
        val entries = readEntries(output)
        entries.forEach { (name, bytes) ->
            assertThat(bytes.size).isAtMost(128)
            if (name !in setOf("manifest.json", "README.txt")) {
                assertThat(bytes.size).isAtMost(128)
            }
        }
        val payloadBytes = entries.filterKeys { it !in setOf("manifest.json", "README.txt") }.values.sumOf { it.size }
        assertThat(payloadBytes).isAtMost(4_096)
    }

    private fun report(): DetectorGuideReport {
        val identity = DetectorIdentity(
            driverId = "radiacode",
            vendor = "RadiaCode",
            model = "RC-110",
            serial = serial,
            firmware = emptyList(),
            storageKey = "radiacode:$serial",
        )
        val settings = DeviceSettingsSnapshot(
            identity = identity,
            takenAtWallMs = 20,
            values = mapOf("sound.on" to "true", "reg.serial" to serial),
        ).toJson(includeSerial = false)
        return DetectorGuideReport(
            startedAtWallMs = 1,
            createdAtWallMs = 30,
            driverId = "radiacode",
            driverName = "RadiaCode",
            transport = "BLE",
            target = Target.Ble(mac, "Detector $serial"),
            identity = identity,
            capabilities = Capabilities(setOf(Capability.SETTINGS_BACKUP), 1_000),
            readings = listOf(DetectorGuideReading(10, 1.0, 0.2)),
            events = listOf(DetectorGuideEvent(11, "DeviceNotice", "changed")),
            observations = listOf(
                DetectorGuideObservation(12, DetectorGuideObservationKind.NOTE, "lat=50.3729127 lon=12.9186403"),
            ),
            actions = listOf(
                DetectorGuideAction(
                    id = "action-1",
                    kind = DetectorGuideActionKind.ROCK,
                    title = "Rock",
                    instruction = "Bring closer",
                    createdAtWallMs = 13,
                    before = DetectorGuideSnapshot(10, DetectorGuideReading(10, 1.0, 0.2)),
                    after = DetectorGuideSnapshot(20, DetectorGuideReading(20, 2.0, 0.4)),
                    note = "Dose rate increased; email=alex.tester@example.com; observer=Alex",
                ),
            ),
            logs = listOf("connected $serial $mac"),
            settingsJson = settings,
            appSettingsJson = "{\"format\":1,\"entries\":{\"alarm.doseRateNotice\":{\"t\":\"d\",\"v\":\"1.0\"},\"sharing.observerName\":{\"t\":\"s\",\"v\":\"Alex\"}}}",
            diagnostics = "app=app.fieldtick serial=$serial mac=$mac",
        )
    }

    private fun readEntries(file: File): Map<String, ByteArray> = ZipFile(file).use { zip ->
        Collections.list(zip.entries()).associate { entry ->
            entry.name to zip.getInputStream(entry).use { it.readBytes() }
        }
    }
}
