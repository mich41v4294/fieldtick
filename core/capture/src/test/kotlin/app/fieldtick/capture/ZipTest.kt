package app.fieldtick.capture

import app.fieldtick.codec.hexToBytesOrNull
import app.fieldtick.codec.toHex
import app.fieldtick.detector.FrameDirection
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertThrows
import org.junit.Test

class ZipTest {
    private fun prepared(d: CaptureData = sampleData(), include: Set<ShareGroup> = ShareGroup.entries.toSet()) =
        CaptureExporter.prepare(d, include, TestHasher)

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z -> entries.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
        return bos.toByteArray()
    }

    @Test fun `v2 round trip keeps every group`() {
        val d = sampleData().copy(
            usb = UsbCapture(0x0483, 0x5740, 2, 0, 0, 0x0200, 0x0100, "Acme", "Geiger", null, listOf(UsbInterfaceCapture(0, 0, 0x0A, endpoints = listOf(UsbEndpointInfo(0x81, 2, 64)))), "0102", "none"),
            lan = LanCapture("h", 80, "_http._tcp", "svc", mapOf("a" to "b"), listOf(LanProbe("http_get", "http://h/", 200, mapOf("Server" to "x"), "{}", 2))),
            extras = listOf(CaptureExtra("readings.jsonl", ShareGroup.READINGS, "{\"cps\":1}\n")),
            truncated = setOf("frames"), errors = listOf("note"),
        )
        val bytes = CaptureZipWriter.toBytes(prepared(d))
        val a = CaptureZipReader.read(bytes.inputStream())
        assertThat(a.version).isEqualTo(2)
        val r = a.data
        assertThat(r.transport).isEqualTo(CaptureTransport.BLE)
        assertThat(r.advertisements.single().name).isEqualTo("Example EX-100")
        assertThat(r.advertisements.single().manufacturerData).containsKey(0x0059)
        assertThat(r.gatt!!.services).hasSize(3)
        assertThat(r.gatt!!.services[0].characteristics[1].descriptors.single().uuid).isEqualTo(uuid16(0x2902))
        assertThat(r.gatt!!.mtu).isEqualTo(247)
        assertThat(r.usb!!.interfaces.single().endpoints.single().isIn).isTrue()
        assertThat(r.usb!!.vendorId).isEqualTo(0x0483)
        assertThat(r.lan!!.probes.single().status).isEqualTo(200)
        assertThat(r.frames.single().direction).isEqualTo(FrameDirection.IN)
        assertThat(r.frames.single().channel).isEqualTo(NUS_TX)
        assertThat(r.frames.single().tMs).isEqualTo(0)
        assertThat(r.markers.single()).isEqualTo(CaptureMarker(0, "button_pressed", "short press"))
        assertThat(r.notes).isEqualTo("looks fine")
        assertThat(r.extras.single().group).isEqualTo(ShareGroup.READINGS)
        assertThat(r.truncated).containsExactly("frames")
        assertThat(r.errors).containsExactly("note")
        assertThat(a.manifest["readOnly"].toString()).isEqualTo("true")
    }

    @Test fun `writer output has the documented file names and is deterministic`() {
        val p = prepared()
        assertThat(p.files.map { it.name }).containsExactly(
            "manifest.json", "README.txt", "advertisement.json", "gatt.json", "device-info.json", "frames.jsonl", "markers.jsonl", "notes.md",
        ).inOrder()
        assertThat(CaptureZipWriter.toBytes(p)).isEqualTo(CaptureZipWriter.toBytes(prepared()))
    }

    @Test fun `exported files contain no raw identifiers`() {
        val d = sampleData().copy(frames = listOf(CaptureFrame(1, FrameDirection.IN, NUS_TX, ("02005e112233".hexToBytesOrNull()!! + "SN123456".toByteArray()).toHex())))
        val text = prepared(d).files.joinToString("\n") { it.text }
        assertThat(text).doesNotContain("02:00:5E:11:22:33")
        assertThat(text).doesNotContain("02005e112233")
        assertThat(text).doesNotContain("SN123456")
        assertThat(text).doesNotContain("534e313233343536")
        assertThat(text).contains("\"redacted\"")
    }

    @Test fun `unticking a group removes its files and content`() {
        val p = prepared(include = setOf(ShareGroup.ADVERTISEMENT, ShareGroup.SERVICES, ShareGroup.DEVICE_INFO))
        assertThat(p.files.map { it.name }).containsNoneOf("frames.jsonl", "markers.jsonl", "notes.md")
        val a = CaptureZipReader.read(CaptureZipWriter.toBytes(p).inputStream())
        assertThat(a.data.frames).isEmpty(); assertThat(a.data.notes).isEmpty()
        assertThat(a.manifest["groups"].toString()).doesNotContain("raw_frames")
    }

    @Test fun `markers keep their time but lose their note when notes are off`() {
        val p = prepared(include = setOf(ShareGroup.MARKERS))
        val m = CaptureZipReader.read(CaptureZipWriter.toBytes(p).inputStream()).data.markers.single()
        assertThat(m.kind).isEqualTo("button_pressed"); assertThat(m.note).isEmpty()
    }

    @Test fun `v1 guide report stays readable`() {
        val manifest = """{"schema":"fieldtick.detector-guide-report","version":1,"createdAtWallMs":123,"driver":"radiacode","transport":"BLE"}"""
        val bytes = zip("manifest.json" to manifest, "notes.txt" to "pressed the button", "readings.jsonl" to "{\"cps\":3}", "logs.txt" to "ok")
        val a = CaptureZipReader.read(bytes.inputStream())
        assertThat(a.version).isEqualTo(1)
        assertThat(a.data.notes).isEqualTo("pressed the button")
        assertThat(a.data.transport).isEqualTo(CaptureTransport.BLE)
        assertThat(a.data.knownDriverId).isEqualTo("radiacode")
        assertThat(a.data.extras.map { it.name }).containsExactly("readings.jsonl", "logs.txt")
        assertThat(a.data.extras.first { it.name == "logs.txt" }.group).isEqualTo(ShareGroup.LOGS)
    }

    @Test fun `reader rejects unknown and future formats`() {
        assertThrows(CaptureFormatException::class.java) { CaptureZipReader.read(zip("x.txt" to "hi").inputStream()) }
        assertThrows(CaptureFormatException::class.java) { CaptureZipReader.read(zip("manifest.json" to "{\"schema\":\"other\"}").inputStream()) }
        val e = assertThrows(CaptureFormatException::class.java) { CaptureZipReader.read(zip("manifest.json" to "{\"schema\":\"$CAPTURE_SCHEMA\",\"version\":9}").inputStream()) }
        assertThat(e).hasMessageThat().contains("newer")
        assertThrows(CaptureFormatException::class.java) { CaptureZipReader.read(zip("manifest.json" to "not json").inputStream()) }
    }

    @Test fun `reader skips unsafe names and oversize entries instead of trusting them`() {
        val m = "{\"schema\":\"$CAPTURE_SCHEMA\",\"version\":2,\"transport\":\"ble\"}"
        val a = CaptureZipReader.read(zip("manifest.json" to m, "../evil" to "x", "/abs" to "x").inputStream())
        assertThat(a.skipped).containsExactly("../evil", "/abs")
        assertThat(a.files.keys).containsExactly("manifest.json")
    }

    @Test fun `corrupt jsonl lines are ignored`() {
        val m = "{\"schema\":\"$CAPTURE_SCHEMA\",\"version\":2,\"transport\":\"ble\"}"
        val a = CaptureZipReader.read(zip("manifest.json" to m, "frames.jsonl" to "{\"t\":1,\"dir\":\"in\",\"ch\":\"c\",\"hex\":\"01\"}\nBROKEN\n").inputStream())
        assertThat(a.data.frames).hasSize(1)
    }

    @Test fun `zip contents match the prepared files exactly (what you review is what you share)`() {
        val p = prepared()
        val names = ArrayList<String>()
        ZipInputStream(CaptureZipWriter.toBytes(p).inputStream()).use { z ->
            while (true) { val e = z.nextEntry ?: break; names += e.name; assertThat(z.readBytes()).isEqualTo(p.files.first { it.name == e.name }.bytes) }
        }
        assertThat(names).isEqualTo(p.files.map { it.name })
    }

    @Test fun `preview lists groups, sizes, removed items and highlights redactions`() {
        val d = sampleData().copy(frames = listOf(CaptureFrame(1, FrameDirection.IN, NUS_TX, ("aa" + "02005e112233" + "bb"))))
        val v = CapturePreviewBuilder.build(d, ShareGroup.entries.toSet() - ShareGroup.RAW_FRAMES, TestHasher)
        val frames = v.groups.first { it.group == ShareGroup.RAW_FRAMES }
        assertThat(frames.included).isFalse()
        assertThat(frames.itemCount).isEqualTo(1)
        assertThat(v.file("frames.jsonl")).isNull()
        assertThat(v.groups.first { it.group == ShareGroup.NOTES }.included).isTrue()
        assertThat(v.removed.count("address")).isAtLeast(1)
        val full = CapturePreviewBuilder.build(d, ShareGroup.entries.toSet(), TestHasher)
        val line = full.file("frames.jsonl")!!.lines.single()
        assertThat(line.highlights).isNotEmpty()
        val h = line.highlights.single()
        assertThat(line.text.substring(h.first, h.last + 1)).isEqualTo("0".repeat(12))
        assertThat(full.totalBytes).isEqualTo(full.files.sumOf { it.sizeBytes })
        assertThat(full.notIncluded).contains(NotIncluded.PHONE_LOCATION)
        // The serial code shows highlighted in device-info.
        assertThat(full.file("device-info.json")!!.lines.any { it.highlights.isNotEmpty() }).isTrue()
    }
}
