package app.fieldtick.capture

import app.fieldtick.codec.toHex
import app.fieldtick.detector.FrameDirection
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RedactorTest {
    private val addr = "02:00:5E:11:22:33"
    private val addrBytes = byteArrayOf(0x02, 0x00, 0x5E, 0x11, 0x22, 0x33)
    private fun data(
        frames: List<ByteArray> = emptyList(),
        name: String? = "Example EX-100",
        serial: String = "SN123456",
        extra: CaptureData.() -> CaptureData = { this },
    ) = CaptureData(
        CaptureTransport.BLE, 1,
        advertisements = listOf(CaptureAdvertisement(0, name, addr, -60, manufacturerData = mapOf(0x0059 to addrBytes.toHex() + "aa"))),
        deviceInfo = listOf(DeviceInfoEntry("gatt:2a25", "Serial number", serial, serial.toByteArray().toHex())),
        frames = frames.mapIndexed { i, b -> CaptureFrame(i * 10L, FrameDirection.IN, "c", b.toHex()) },
    ).extra()
    private fun redact(d: CaptureData, o: RedactionOptions = RedactionOptions()) = CaptureRedactor(TestHasher, o).redact(d)

    @Test fun `serial inside an ASCII payload is zeroed and reported`() {
        val frame = "ID:".toByteArray() + "SN123456".toByteArray() + byteArrayOf(0x0D)
        val r = redact(data(frames = listOf(frame)))
        val f = r.data.frames.single()
        assertThat(f.hex).isEqualTo("ID:".toByteArray().toHex() + "00".repeat(8) + "0d")
        assertThat(f.redactions).containsExactly(RedactedSpan(3, 8, "serial"))
        assertThat(r.report.count("serial")).isAtLeast(1)
    }

    @Test fun `serial as hex digits inside binary frame`() {
        val frame = byteArrayOf(0x55, 0x10) + "SN123456".toByteArray() + byteArrayOf(0x01)
        val f = redact(data(frames = listOf(frame))).data.frames.single()
        assertThat(f.hex.substring(4, 20)).isEqualTo("0".repeat(16))
        assertThat(f.hex).doesNotContain("534e313233343536")
    }

    @Test fun `serial as UTF-16LE`() {
        val frame = byteArrayOf(1) + "SN123456".toByteArray(Charsets.UTF_16LE)
        val f = redact(data(frames = listOf(frame))).data.frames.single()
        assertThat(f.redactions).containsExactly(RedactedSpan(1, 16, "serial"))
    }

    @Test fun `numeric serial as 32 bit little and big endian`() {
        val n = 4_000_123_456L
        val be = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
        val d = data(frames = listOf(byteArrayOf(9) + be + byteArrayOf(9), byteArrayOf(8) + be.reversedArray()), serial = "4000123456")
        val r = redact(d).data.frames
        assertThat(r[0].redactions).containsExactly(RedactedSpan(1, 4, "serial"))
        assertThat(r[1].redactions).containsExactly(RedactedSpan(1, 4, "serial"))
    }

    @Test fun `address bytes in either order`() {
        val fwd = byteArrayOf(0x7F) + addrBytes + byteArrayOf(0x7E)
        val rev = byteArrayOf(0x7F) + addrBytes.reversedArray() + byteArrayOf(0x7E)
        val r = redact(data(frames = listOf(fwd, rev))).data.frames
        assertThat(r[0].hex).isEqualTo("7f" + "00".repeat(6) + "7e")
        assertThat(r[1].hex).isEqualTo("7f" + "00".repeat(6) + "7e")
        assertThat(r[0].redactions.single().kind).isEqualTo("address")
    }

    @Test fun `address text inside payloads`() {
        val ascii = "AA:BB:CC:DD:EE:FF".toByteArray()
        val f = redact(data(frames = listOf(byteArrayOf(1) + ascii + byteArrayOf(0x20) + "10.1.2.3".toByteArray()))).data.frames.single()
        assertThat(f.redactions.map { it.kind }).containsExactly("address", "ip").inOrder()
    }

    @Test fun `clean frame is untouched and has no redactions`() {
        val frame = byteArrayOf(0x55, 0xAA.toByte(), 3, 1, 2, 3, 7)
        val f = redact(data(frames = listOf(frame))).data.frames.single()
        assertThat(f.hex).isEqualTo(frame.toHex()); assertThat(f.redactions).isEmpty()
    }

    @Test fun `advertisement address becomes a code and the manufacturer payload loses the address bytes`() {
        val a = redact(data()).data.advertisements.single()
        assertThat(a.address).isEqualTo("MAC" + TestHasher.hash(addr))
        assertThat(a.manufacturerData[0x0059]).isEqualTo("00".repeat(6) + "aa")
        assertThat(a.name).isEqualTo("Example EX-100")
    }

    @Test fun `device information serial is replaced by its code in text and hex`() {
        val e = redact(data()).data.deviceInfo.single()
        assertThat(e.text).isEqualTo(TestHasher.hash("SN123456"))
        assertThat(e.hex).isEqualTo(TestHasher.hash("SN123456").toByteArray().toHex())
    }

    @Test fun `gatt serial characteristic value is replaced`() {
        val gatt = GattCapture(23, listOf(GattServiceInfo(DIS, true, listOf(GattCharacteristicInfo(uuid16(0x2A25), setOf("read"), valueHex = "SN123456".toByteArray().toHex())))))
        val r = redact(data { copy(gatt = gatt) }).data.gatt!!
        val v = r.services.single().characteristics.single().valueHex!!
        assertThat(v).isEqualTo(TestHasher.hash("SN123456").toByteArray().toHex())
    }

    @Test fun `bluetooth address formats in text`() {
        val r = CaptureRedactor(TestHasher)
        for (form in listOf("AA:BB:CC:DD:EE:FF", "aa-bb-cc-dd-ee-ff", "aabb.ccdd.eeff", "AABBCCDDEEFF")) {
            val out = r.redactText("peer $form connected")
            assertThat(out).doesNotContain(form)
            assertThat(out).contains("MAC#")
        }
        // 12 decimal digits is a number, not an address.
        assertThat(r.redactText("count 123456789012")).isEqualTo("count 123456789012")
    }

    @Test fun `ips email coordinates and serial patterns in text`() {
        val r = CaptureRedactor(TestHasher)
        assertThat(r.redactText("host 192.168.1.50 up")).doesNotContain("192.168.1.50")
        assertThat(r.redactText("fe80:0:0:0:1:2:3:4")).doesNotContain("fe80")
        assertThat(r.redactText("999.1.2.3 is not an ip")).contains("999.1.2.3")
        assertThat(r.redactText("mail me@example.org")).doesNotContain("example.org")
        assertThat(r.redactText("at 50.12345, 14.54321")).contains("<coordinates>")
        assertThat(r.redactText("lat=50.123 lon=14.5")).doesNotContain("50.123")
        assertThat(r.redactText("Serial: ABC-12345")).doesNotContain("ABC-12345")
        assertThat(r.redactText("RC-110-004567")).doesNotContain("004567")
    }

    @Test fun `possessive owner name is removed from the advertised name`() {
        val r = redact(data(name = "Anna's Geiger"))
        assertThat(r.data.advertisements.single().name).isEqualTo("<name>'s Geiger")
        assertThat(r.report.count("name")).isEqualTo(1)
    }

    @Test fun `opting out of names replaces them with a code`() {
        val r = redact(data(name = "Example EX-100"), RedactionOptions(keepDeviceName = false))
        assertThat(r.data.advertisements.single().name).startsWith("name#")
    }

    @Test fun `known sensitive values from the app are removed everywhere`() {
        val d = data(extra = { copy(notes = "my detector Pavel-01 at home", markers = listOf(CaptureMarker(1, "k", "named Pavel-01"))) })
        val r = redact(d, RedactionOptions(extraSensitive = setOf("Pavel-01")))
        assertThat(r.data.notes).doesNotContain("Pavel-01")
        assertThat(r.data.markers.single().note).doesNotContain("Pavel-01")
    }

    @Test fun `lan host and probe bodies`() {
        val lan = LanCapture("192.168.1.5", 80, "_http._tcp", "geiger", mapOf("ip" to "192.168.1.5"), listOf(LanProbe("http_get", "http://192.168.1.5/", 200, bodySample = "{\"ip\":\"192.168.1.5\",\"mac\":\"AA:BB:CC:DD:EE:FF\"}", error = null)))
        val r = redact(data { copy(lan = lan) }).data.lan!!
        val all = listOf(r.host, r.txt.values.joinToString(), r.probes[0].target, r.probes[0].bodySample.orEmpty()).joinToString()
        assertThat(all).doesNotContain("192.168.1.5")
        assertThat(all).doesNotContain("AA:BB:CC")
    }

    @Test fun `usb serial and descriptor strings`() {
        val raw = "SN123456".toByteArray(Charsets.UTF_16LE)
        val usb = UsbCapture(0x0483, 0x5740, serial = "SN123456", rawDescriptorsHex = (byteArrayOf(1, 2) + raw).toHex())
        val r = redact(data { copy(usb = usb) }).data.usb!!
        assertThat(r.serial).isEqualTo("serial" + TestHasher.hash("SN123456"))
        assertThat(r.rawDescriptorsHex).isEqualTo("0102" + "00".repeat(16))
    }

    @Test fun `redaction is idempotent on its own output`() {
        val once = redact(data(frames = listOf("SN123456".toByteArray()))).data
        val twice = redact(once).data
        assertThat(twice.frames).isEqualTo(once.frames)
    }
}
