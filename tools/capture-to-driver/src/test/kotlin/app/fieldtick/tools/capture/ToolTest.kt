package app.fieldtick.tools.capture

import app.fieldtick.capture.*
import app.fieldtick.codec.toHex
import app.fieldtick.detector.FrameDirection
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ToolTest {
    @get:Rule val tmp = TemporaryFolder()

    private val hasher = IdHasher { "#" + it.hashCode().toString(16).padStart(8, '0').takeLast(8) }
    private val NUS = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
    private val TX = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"
    private val RX = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
    private val VENDOR = "0000fff0-0000-1000-8000-00805f9b34fb"

    /** AA 55 | len | payload(len) | sum8 over everything before the checksum. */
    private fun frame(payload: ByteArray): ByteArray {
        val body = byteArrayOf(0xAA.toByte(), 0x55, payload.size.toByte()) + payload
        return body + byteArrayOf((body.sumOf { it.toInt() and 0xFF } and 0xFF).toByte())
    }

    private fun syntheticFrames() = (1..12).map { i -> frame(ByteArray(2 + i % 5) { (i * 7 + it * 3).toByte() }) }

    private fun archive(frames: List<ByteArray> = syntheticFrames(), usb: UsbCapture? = null, gatt: Boolean = true): CaptureArchive {
        val data = CaptureData(
            CaptureTransport.BLE, 1_700_000_000_000, "1.0",
            advertisements = listOf(CaptureAdvertisement(0, "Example EX-100 1A2B3C", "02:00:5E:11:22:33", -60, listOf(VENDOR, NUS), mapOf(0x0059 to "0102"))),
            gatt = if (gatt) GattCapture(247, listOf(GattServiceInfo(NUS, true, listOf(
                GattCharacteristicInfo(RX, setOf("write_no_response"), 0x04),
                GattCharacteristicInfo(TX, setOf("notify"), 0x10),
            )))) else null,
            usb = usb,
            frames = frames.mapIndexed { i, f -> CaptureFrame(i * 100L, FrameDirection.IN, TX, f.toHex()) },
            markers = listOf(CaptureMarker(500, "button_pressed")),
        )
        val bytes = CaptureZipWriter.toBytes(CaptureExporter.prepare(data, hasher = hasher))
        return CaptureZipReader.read(bytes.inputStream())
    }

    // ---- analyzer -----------------------------------------------------------------------------

    @Test fun `analyzer finds sync, length field and sum checksum`() {
        val a = FrameAnalyzer.analyze(TX, syntheticFrames())
        assertThat(a.sync.toList()).containsExactly(0xAA.toByte(), 0x55.toByte()).inOrder()
        assertThat(a.fixedLength).isNull()
        val l = a.length!!
        assertThat(l.offset).isEqualTo(2); assertThat(l.size).isEqualTo(1); assertThat(l.adjust).isEqualTo(1) // + trailing checksum
        assertThat(a.checksums.map { it.kind }).contains("sum8")
        assertThat(a.checksums.first { it.kind == "sum8" }.from).isEqualTo(0)
    }

    @Test fun `analyzer finds crc16 modbus little endian`() {
        val frames = (1..8).map { i ->
            val body = byteArrayOf(0x01, 0x03, (i * 5).toByte(), i.toByte(), (i * 11).toByte())
            val crc = app.fieldtick.codec.Checksums.crc16Modbus(body)
            body + byteArrayOf(crc.toByte(), (crc ushr 8).toByte())
        }
        val a = FrameAnalyzer.analyze("c", frames)
        assertThat(a.fixedLength).isEqualTo(7)
        assertThat(a.checksums.any { it.kind == "crc16-modbus" && it.littleEndian }).isTrue()
    }

    @Test fun `analyzer recognises line based text and fixed frames`() {
        val text = (1..6).map { "CPS:${it * 3}.5\r\n".toByteArray() }
        val t = FrameAnalyzer.analyze("t", text)
        assertThat(t.delimiter!!.toList()).containsExactly(0x0D.toByte(), 0x0A.toByte()).inOrder()
        assertThat(t.textLike).isTrue(); assertThat(t.length).isNull(); assertThat(t.checksums).isEmpty()
        val fixed = (1..6).map { byteArrayOf(0x7E, it.toByte(), (it * 2).toByte(), 0x00) }
        assertThat(FrameAnalyzer.analyze("f", fixed).fixedLength).isEqualTo(4)
    }

    @Test fun `random noise yields no confident guess and too little data is reported honestly`() {
        val rnd = java.util.Random(1)
        val noise = (1..20).map { ByteArray(10 + rnd.nextInt(6)).also { b -> rnd.nextBytes(b) } }
        val a = FrameAnalyzer.analyze("n", noise)
        assertThat(a.checksums).isEmpty(); assertThat(a.length).isNull()
        val few = FrameAnalyzer.analyze("x", noise.take(2))
        assertThat(few.notes.single()).contains("capture more data")
    }

    // ---- generator ----------------------------------------------------------------------------

    @Test fun `names`() {
        assertThat(DriverNames.of("ExampleEx100")).isEqualTo(DriverNames("ExampleEx100", "detector-example-ex100", "app.fieldtick.detector.exampleex100"))
        assertThat(DriverNames.of("atom fast-2").pascal).isEqualTo("AtomFast2")
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { DriverNames.of("---") }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { DriverNames.of("9lives") }
    }

    @Test fun `golden skeleton for a synthetic BLE capture`() {
        val m = DriverGenerator.generate(archive(), "ExampleEx100")
        assertThat(m.files.keys).containsAtLeast(
            "build.gradle.kts", "GENERATED.md",
            "src/main/kotlin/app/fieldtick/detector/exampleex100/ExampleEx100Protocol.kt",
            "src/main/kotlin/app/fieldtick/detector/exampleex100/ExampleEx100Driver.kt",
            "src/main/kotlin/app/fieldtick/detector/exampleex100/exampleex100-driver-metadata.json",
            "src/test/kotlin/app/fieldtick/detector/exampleex100/ExampleEx100ReplayTest.kt",
            "src/test/kotlin/app/fieldtick/detector/exampleex100/ExampleEx100ConformanceTest.kt",
            "src/test/resources/capture/frames.jsonl", "src/test/resources/capture/gatt.json",
        )
        val proto = m.files.getValue("src/main/kotlin/app/fieldtick/detector/exampleex100/ExampleEx100Protocol.kt")
        assertThat(proto).contains("val SYNC: ByteArray = byteArrayOf(0xAA.toByte(), 0x55.toByte())")
        assertThat(proto).contains("LengthFieldFramer(sync = SYNC, lengthOffset = 2, lengthSize = 1, endian = Endian.LITTLE, lengthAdjust = 1)")
        assertThat(proto).contains("checksum candidate: sum8")
        val driver = m.files.getValue("src/main/kotlin/app/fieldtick/detector/exampleex100/ExampleEx100Driver.kt")
        assertThat(driver).contains("class ExampleEx100Driver : DetectorDriver")
        assertThat(driver).contains("serviceUuids = setOf(GattProfile.uuid16(0xFFF0))")
        assertThat(driver).contains("genericServiceUuids = setOf(UUID.fromString(\"6e400001-b5a3-f393-e0a9-e50e24dcca9e\"))")
        assertThat(driver).contains("namePrefixes = listOf(\"Example EX-100\")")
        assertThat(driver).contains("CharacteristicSpec(UUID.fromString(\"6e400002-b5a3-f393-e0a9-e50e24dcca9e\"), setOf(CharacteristicRole.WRITE), writeType = WriteType.WITHOUT_RESPONSE")
        assertThat(driver).contains("subscribe = SubscribeMode.NOTIFY")
        assertThat(driver).contains("preferredMtu = 247")
        assertThat(driver).contains("override val experimental = true")
        assertThat(driver).contains("0x0059")
        assertThat(m.files.getValue("src/main/kotlin/app/fieldtick/detector/exampleex100/exampleex100-driver-metadata.json")).contains("\"status\": \"experimental\"")
        assertThat(m.files.getValue("GENERATED.md")).contains("include(\":core:detector-example-ex100\")")
    }

    @Test fun `generated sources are structurally sound`() {
        for (m in listOf(DriverGenerator.generate(archive(), "Ex"), DriverGenerator.generate(archive(frames = (1..6).map { "CPS:$it\r\n".toByteArray() }), "TextEx"),
            DriverGenerator.generate(archive(frames = (1..6).map { byteArrayOf(0x7E, it.toByte(), 0, 0) }, gatt = false, usb = UsbCapture(0x1A86, 0x7523, interfaces = listOf(UsbInterfaceCapture(0, 0, 0xFF)))), "UsbEx"))) {
            m.files.filterKeys { it.endsWith(".kt") }.forEach { (name, src) ->
                assertThat(src).doesNotContain("\${")
                assertThat(src.count { it == '{' }).isEqualTo(src.count { it == '}' })
                assertThat(src.count { it == '(' }).isEqualTo(src.count { it == ')' })
                assertThat(src.lines().first()).startsWith("package app.fieldtick.detector.")
                assertThat(src.replace("\\\"", "").count { it == '"' } % 2).isEqualTo(0)
            }
        }
    }

    @Test fun `text and fixed protocols pick the matching framer, usb capture gets a usb link and the ambiguity note`() {
        val text = DriverGenerator.generate(archive(frames = (1..6).map { "CPS:$it\r\n".toByteArray() }), "TextEx")
        assertThat(text.files.getValue("src/main/kotlin/app/fieldtick/detector/textex/TextExProtocol.kt")).contains("DelimiterFramer(delimiter = 0x0A.toByte(), stripCr = true)")
        val fixed = DriverGenerator.generate(archive(frames = (1..6).map { byteArrayOf(0x7E, it.toByte(), 0, 0) }, gatt = false,
            usb = UsbCapture(0x1A86, 0x7523, interfaces = listOf(UsbInterfaceCapture(0, 0, 0xFF)))), "UsbEx")
        assertThat(fixed.files.getValue("src/main/kotlin/app/fieldtick/detector/usbex/UsbExProtocol.kt")).contains("FixedLengthFramer(4, SYNC)")
        val d = fixed.files.getValue("src/main/kotlin/app/fieldtick/detector/usbex/UsbExDriver.kt")
        assertThat(d).contains("LinkProfile.UsbSerial(")
        assertThat(d).contains("UsbId(0x1A86, 0x7523")
        assertThat(d).contains("generic USB-serial bridge")
    }

    @Test fun `redacted frames are left out of the statistics`() {
        val data = archive().data
        val withRedacted = data.copy(frames = data.frames + CaptureFrame(9_999, FrameDirection.IN, TX, "aa550101ff", redactions = listOf(RedactedSpan(3, 1, "serial"))))
        assertThat(DriverGenerator.analyze(withRedacted).single().frameCount).isEqualTo(12)
    }

    @Test fun `writes files and refuses a v1 report gracefully`() {
        val m = DriverGenerator.generate(archive(), "ExampleEx100")
        val dir = tmp.newFolder("out")
        m.writeTo(dir)
        assertThat(dir.resolve("build.gradle.kts").readText()).contains("api(project(\":core:detector\"))")
        assertThat(dir.resolve("src/test/resources/capture/frames.jsonl").readText().lines().first()).contains("\"dir\":\"in\"")
        // A guide report (v1) has no frames: generation still works and says what is missing.
        val v1 = CaptureArchive(1, kotlinx.serialization.json.JsonObject(emptyMap()), emptyMap(), CaptureData(CaptureTransport.BLE, 0))
        val g = DriverGenerator.generate(v1, "Old")
        assertThat(g.files.getValue("GENERATED.md")).contains("no inbound frames")
        assertThat(g.files.getValue("src/main/kotlin/app/fieldtick/detector/old/OldProtocol.kt")).contains("no inbound frames were captured")
    }
}
