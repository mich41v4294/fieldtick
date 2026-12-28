package app.fieldtick.fuzz

import app.fieldtick.export.ExportSpectrum
import app.fieldtick.export.GpxWriter
import app.fieldtick.export.N42Writer
import app.fieldtick.export.RcspgFile
import app.fieldtick.export.RcspgFormat
import app.fieldtick.export.RcspgSample
import app.fieldtick.export.SpectrumXmlWriter
import app.fieldtick.export.TripContent
import app.fieldtick.export.TripFind
import app.fieldtick.export.TripSpectrum
import app.fieldtick.export.TripTrack
import app.fieldtick.export.TripWriter
import app.fieldtick.adb.AdbProtocol
import app.fieldtick.export.layerindex.LayerIndexBuilder
import app.fieldtick.geosearch.GazetteerBuilder
import app.fieldtick.geosearch.PlaceKind
import app.fieldtick.group.Bodies
import app.fieldtick.group.FrameCodec
import app.fieldtick.group.FrameType
import app.fieldtick.group.GroupHint
import app.fieldtick.group.MemberId
import app.fieldtick.group.ScopeSummary
import app.fieldtick.group.StreamSummary
import app.fieldtick.group.SweepPlan
import app.fieldtick.group.SweepPlanWire
import app.fieldtick.group.RangeSet
import app.fieldtick.model.crash.CrashKind
import app.fieldtick.wearbridge.CrashRequest
import app.fieldtick.wearbridge.WatchCrashEntry
import app.fieldtick.wearbridge.WatchCrashReport
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Regenerates the checked-in seed corpus from the real writers (run on demand, never in CI):
 * `gw.sh :core:fuzz:test --tests '*SeedGen*' -Pfuzz.writeSeeds=true`. Seeds stay tiny on purpose.
 * Crash reproducers found by the fuzzer are added to the same directories by hand.
 */
@EnabledIfSystemProperty(named = "fuzz.writeSeeds", matches = "true")
class SeedGen {
    private val root = File(System.getProperty("fuzz.seedRoot") ?: error("fuzz.seedRoot not set"))

    private fun seed(cls: String, target: String, name: String, bytes: ByteArray) {
        val dir = File(root, "app/fieldtick/fuzz/${cls}Inputs/$target").apply { mkdirs() }
        File(dir, name).writeBytes(bytes)
    }

    private fun fixture(name: String): ByteArray? =
        SeedGen::class.java.getResourceAsStream("/fixtures/$name")?.use { it.readBytes() }

    private val spectrum = ExportSpectrum(
        counts = LongArray(32) { (it % 5).toLong() }, a0 = 0.0, a1 = 3.0, a2 = 0.0, realTimeS = 10.0, liveTimeS = 9.0,
        startWallMs = 1_700_000_000_000L, endWallMs = 1_700_000_010_000L, serial = "RC-110-000001", model = "RadiaCode-110", name = "x",
    )

    @Test fun export() {
        val c = "ExportFuzzTest"
        val n42 = N42Writer.toString(spectrum).toByteArray()
        seed(c, "n42", "n42.xml", n42)
        seed(c, "spectrumXml", "spectrum.xml", SpectrumXmlWriter.toString(spectrum).toByteArray())
        val gpx = GpxWriter.toString(null, emptyList()).toByteArray()
        seed(c, "gpxRead", "empty.gpx", gpx)
        seed(c, "gpxScanAndMap", "empty.gpx", gpx)
        seed(c, "gpxRead", "wpt-rte-trk.gpx", GPX_SAMPLE.toByteArray())
        seed(c, "gpxScanAndMap", "wpt-rte-trk.gpx", GPX_SAMPLE.toByteArray())
        for (f in listOf("synthetic_android.rctrk", "synthetic_ios_no_sv.rctrk")) fixture(f)?.let { seed(c, "rcTrack", f, it) }
        fixture("synthetic_bgeigie_nano.LOG")?.let { seed(c, "bgeigie", "nano.log", it) }
        val spg = RcspgFile(
            "synthetic", "made up", "RC-110-000001", 1_700_000_000_000L, 40, 16, RcspgFile.FLAG_CONTINUOUS, 0, 0.0, 3.0, 0.0, LongArray(16),
            listOf(
                RcspgSample(1_700_000_020_000L, 20, LongArray(16) { (it % 4).toLong() }),
                RcspgSample(1_700_000_040_000L, 20, LongArray(16).also { it[2] = 5 }),
            ),
        )
        seed(c, "rcspg", "synthetic.rcspg", RcspgFormat.toString(spg).toByteArray())

        val trip = TripContent(
            tripUuid = "dddddddd-dddd-4ddd-8ddd-dddddddddddd", title = "t", author = "a", appVersion = "1", createdAtMs = 1_700_000_000_000L, roundedToM = 0,
            tracks = listOf(track()), finds = listOf(find()), spectra = listOf(tripSpectrum()),
        )
        val bos = ByteArrayOutputStream().also { TripWriter.write(trip, it) }
        seed(c, "tripArchive", "trip.fieldtick", bos.toByteArray())
        seed(c, "tripManifest", "manifest.json", """{"format":"fieldtick-trip","formatVersion":1,"tripUuid":"dddddddd-dddd-4ddd-8ddd-dddddddddddd","title":"t"}""".toByteArray())
    }

    /** Group event payloads (`events` target: type byte, bit 6 = v2, then the payload) and one envelope header. */
    @Test fun groupEvents() {
        val m = MemberId("0123456789abcdef0123456789abcdef")
        fun ev(e: app.fieldtick.group.GroupEvent, version: Int = app.fieldtick.group.EnvelopeCodec.VERSION): ByteArray {
            val (t, p) = app.fieldtick.group.EventCodec.encode(e, version)
            return byteArrayOf((t or if (version < app.fieldtick.group.EnvelopeCodec.VERSION) 0x40 else 0).toByte()) + p
        }
        val find = app.fieldtick.group.GroupEvent.FindMade(m, 1, 1, "f", 5, 10, 20, 3, "n", "", 7, 2, null, 1, emptyList(), publishable = true)
        seed("GroupFuzzTest", "events", "find-v3-publishable.bin", ev(find))
        seed("GroupFuzzTest", "events", "find-edit-v3-publishable.bin", ev(app.fieldtick.group.GroupEvent.FindEdited(m, 2, 2, "f", null, null, null, publishable = true)))
        seed("GroupFuzzTest", "events", "find-v2.bin", ev(find, version = 2))
    }

    @Test fun others() {
        // group
        val plan = SweepPlan("p1", listOf(50.0 to 12.0, 50.001 to 12.0, 50.001 to 12.001, 50.0 to 12.001), 25, 90, 4, "n=Test\neta=10")
        seed("GroupFuzzTest", "sweepPlan", "plan.bin", SweepPlanWire.encode(plan))
        seed("GroupFuzzTest", "sweepPlan", "plan-packed.bin", SweepPlanWire.pack(plan))
        val member = MemberId("0123456789abcdef0123456789abcdef")
        val body = Bodies.summary(listOf(ScopeSummary("00112233445566778899aabbccddeeff", 1, listOf(StreamSummary(member, RangeSet.fromFlat(longArrayOf(1, 5)), 0)))))
        seed("GroupFuzzTest", "frames", "summary-frame.bin", FrameCodec.encode(FrameType.SUMMARY, GroupHint(ByteArray(GroupHint.SIZE)), body))
        seed("GroupFuzzTest", "frames", "summary-body.bin", body)
        // protocols
        seed("ProtocolFuzzTest", "adbMessage", "cnxn.bin", AdbProtocol.cnxn())
        seed("ProtocolFuzzTest", "adbMessage", "open.bin", AdbProtocol.open(1, "shell:ls"))
        seed("ProtocolFuzzTest", "brotherStatus", "status.bin", ByteArray(32).also { it[0] = 0x80.toByte(); it[1] = 0x20 })
        val report = WatchCrashReport(7L, "1.0", "Wear 5", "Watch", listOf(WatchCrashEntry("crash-1", 1_700_000_000_000L, CrashKind.entries.first(), "java.lang.Boom\n\tat a.b(C.java:1)")))
        seed("ProtocolFuzzTest", "wearBridge", "crash-report.bin", report.encode())
        seed("ProtocolFuzzTest", "wearBridge", "crash-request.bin", CrashRequest(9L).encode())
        for (f in listOf("pl_nmt_10x10_f32.tif", "es_mdt05_10x10_int16.tif", "fr_rgealti_4x4.bil")) {
            fixture(f)?.let { seed("ProtocolFuzzTest", "demDecoders", f, it + ByteArray(8)) }
        }
        val png = java.io.ByteArrayOutputStream().also { o ->
            val img = java.awt.image.BufferedImage(4, 4, java.awt.image.BufferedImage.TYPE_INT_RGB)
            for (y in 0 until 4) for (x in 0 until 4) img.setRGB(x, y, 0x80_10_00 + x * 256 + y)
            javax.imageio.ImageIO.write(img, "png", o)
        }.toByteArray()
        seed("ProtocolFuzzTest", "demDecoders", "terrarium.png", png + ByteArray(8))
        // geosearch
        val g = GazetteerBuilder()
        g.add("Praha", listOf("Prague"), 50.08, 14.42, PlaceKind.CITY, "CZ", 1_300_000)
        g.add("Brno", emptyList(), 49.19, 16.61, PlaceKind.CITY, "CZ", 380_000)
        seed("GeoFuzzTest", "gazetteer", "tiny.gaz", g.build())
        seed("GeoFuzzTest", "geoNamesLine", "line.txt", "3067696\tPraha\tPraha\tPrague\t50.08\t14.42\tP\tPPLC\tCZ\t\t52\t\t\t\t1165581\t\t200\tEurope/Prague\t2020-01-01".toByteArray())
        for (t in listOf("50.0755N, 14.4378E", "geo:50.08,14.42?z=12", "https://www.google.com/maps/@50.08,14.42,15z", "9F2P3F7F+G6", "N 50° 4.53' E 014° 26.27'")) {
            seed("GeoFuzzTest", "coordinatesAndLinks", t.take(12).replace(Regex("[^A-Za-z0-9]"), "_"), t.toByteArray() + ByteArray(16))
        }
        // layer index
        val dir = java.nio.file.Files.createTempDirectory("fzidx").toFile()
        val idx = File(dir, "x.idx")
        LayerIndexBuilder.build(GPX_SAMPLE.byteInputStream(), GPX_SAMPLE.length.toLong(), idx)
        seed("ExportFuzzTest", "layerIndex", "tiny.idx", idx.readBytes())
        dir.deleteRecursively()
    }

    /** Round 2 seeds: QR planes, community JSON, LAN frames/tags, pairing packets, integration payloads. */
    @Test fun network() {
        val c = "NetworkFuzzTest"
        // QR: a real FieldTick label code rendered to a luminance plane (scale 4, quiet zone 4), plain and inverted.
        val link = app.fieldtick.qr.FindLink.forUuid("0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f10")!!
        val m = app.fieldtick.qr.QrEncoder.encode(link.toUri())
        val scale = 4; val q = 4
        val side = (m.size + 2 * q) * scale
        fun plane(invert: Boolean) = ByteArray(side * side) { i ->
            val mx = (i % side) / scale - q; val my = (i / side) / scale - q
            val dark = m[mx, my]
            if (dark != invert) 0 else 255.toByte()
        }
        seed(c, "qrDecode", "find-link.bin", byteArrayOf((side - 1).toByte(), (side - 1).toByte(), 0) + plane(false))
        seed(c, "qrDecode", "find-link-inverted.bin", byteArrayOf((side - 1).toByte(), (side - 1).toByte(), 1) + plane(true))
        seed(c, "qrPayloadText", "link.txt", link.toUri().toByteArray())
        seed(c, "qrPayloadText", "label.txt", link.labelId.lowercase().toByteArray())
        // Community JSON
        seed(c, "safecastJson", "measurements.json", """[{"id":1,"latitude":50.1,"longitude":12.2,"value":0.12,"unit":"cpm","device_id":5,"captured_at":"2024-01-01T10:00:00Z","height":3},{"id":2,"latitude":"x"}]""".toByteArray())
        seed(c, "safecastJson", "import.json", """{"id":9,"name":"n","cities":"c","measurements_count":12,"created_at":"2024-01-01T10:00:00Z","rejected":false}""".toByteArray())
        seed(c, "zhavaJson", "points.json", """{"points":[{"id":3,"lat":50.37,"lng":12.85,"value":0.2,"unit":"uSv/h","title":"t","created":"2024-05-01 12:00:00","device":{"name":"RC-110"},"photo":"/a.jpg"}]}""".toByteArray())
        seed(c, "zhavaJson", "stations.json", """[{"id":1,"lat":50,"lng":14,"name":"s","value":{"value":0.1,"unit":"uSv/h","time":1700000000},"user":{"nick":"n"}}]""".toByteArray())
        seed(c, "zhavaJson", "areas.json", """{"items":[{"id":1,"name":"a","color":"#ff0000","polygons":[[[50.0,12.0],[50.1,12.0],[50.1,12.1]]]}]}""".toByteArray())
        // LAN: two frames with a keepalive between, hello, beacon; Nearby tag; peer id
        val hint = app.fieldtick.group.GroupHint(ByteArray(app.fieldtick.group.GroupHint.SIZE) { it.toByte() })
        val mh = byteArrayOf(1, 2, 3, 4)
        seed(c, "lanFrames", "two-frames.bin", app.fieldtick.group.transport.lan.LanFraming.encode(ByteArray(5) { 7 }) + app.fieldtick.group.transport.lan.LanFraming.KEEPALIVE + app.fieldtick.group.transport.lan.LanFraming.encode(ByteArray(40) { it.toByte() }))
        seed(c, "lanFrames", "hello.bin", app.fieldtick.group.transport.lan.LanFraming.encode(app.fieldtick.group.transport.lan.LanHello(hint, mh).encode()))
        seed(c, "lanAndNearbyTags", "hello.bin", app.fieldtick.group.transport.lan.LanHello(hint, mh).encode())
        seed(c, "lanAndNearbyTags", "beacon.bin", app.fieldtick.group.transport.lan.LanBeacon(hint, mh, 4242).encode())
        seed(c, "lanAndNearbyTags", "endpoint.bin", app.fieldtick.group.transport.nearby.EndpointInfo(ByteArray(8) { it.toByte() }, mh).encode())
        seed(c, "lanAndNearbyTags", "peer-id.txt", "[fe80::1]:4242".toByteArray())
        // ADB pairing packet: header v1, type 1, length, payload (peer info: type 0 + NUL-terminated key)
        val peer = byteArrayOf(0) + "AAAAB3NzaC1yc2E user@host".toByteArray() + 0
        val bos = java.io.ByteArrayOutputStream()
        app.fieldtick.adb.AdbPairing.writePacket(java.io.DataOutputStream(bos), 1, peer)
        seed(c, "adbPairingPacket", "peer-info.bin", bos.toByteArray())
        // integration payload: arbitrary FuzzedDataProvider bytes; a few plain ones for coverage
        seed(c, "integrationPayload", "zeros.bin", ByteArray(64))
        seed(c, "integrationPayload", "mixed.bin", ByteArray(256) { (it * 37 + 11).toByte() })
    }

    private val sessionId = "11111111-1111-4111-8111-111111111111"
    private fun track(n: Int = 3) = TripTrack(
        uuid = sessionId, name = "n", note = "", startMs = 1_700_000_000_000L, endMs = 1_700_000_003_000L, deviceModel = "RadiaCode-110", deviceDriver = "radiacode",
        wallMs = LongArray(n) { 1_700_000_000_000L + it * 1000L }, cps = DoubleArray(n) { 10.0 }, cpsErrPct = DoubleArray(n) { 5.0 },
        doseRateMicroSvH = DoubleArray(n) { 0.1 }, doseRateErrPct = DoubleArray(n) { 5.0 }, lat = DoubleArray(n) { 50.0 + it * 1e-4 },
        lon = DoubleArray(n) { 12.0 }, accuracyM = DoubleArray(n) { 4.0 }, altitudeM = DoubleArray(n) { 600.0 },
    )

    private fun find() = TripFind(
        uuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", sessionUuid = sessionId, name = "rock", note = "", wallMs = 1_700_000_001_000L,
        lat = 50.0, lon = 12.0, accuracyM = 5.0, doseRateMicroSvH = 2.5, cps = 80.0, ratio = 20.0, deviceModel = "RadiaCode-110",
    )

    private fun tripSpectrum() = TripSpectrum(
        uuid = "cccccccc-cccc-4ccc-8ccc-cccccccccccc", findUuid = null, sessionUuid = sessionId, name = "s", startMs = 1_700_000_000_000L,
        endMs = 1_700_000_060_000L, realTimeS = 60.0, liveTimeS = 59.0, a0 = 0.0, a1 = 3.0, a2 = 0.0, deviceModel = "RadiaCode-110", counts = LongArray(16) { it.toLong() },
    )

    private companion object {
        const val GPX_SAMPLE = """<?xml version="1.0"?><gpx version="1.1" creator="x" xmlns="http://www.topografix.com/GPX/1/1"><wpt lat="50.1" lon="12.2"><name>a</name><type>Area</type></wpt><rte><name>r</name><rtept lat="1" lon="2"/><rtept lat="1.1" lon="2.1"/></rte><trk><name>t</name><trkseg><trkpt lat="50" lon="12"><ele>5</ele><time>2024-01-01T00:00:00Z</time></trkpt><trkpt lat="50.1" lon="12.1"/></trkseg></trk></gpx>"""
    }
}
