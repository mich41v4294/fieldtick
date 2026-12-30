package app.fieldtick.tools.capture

import app.fieldtick.capture.CaptureArchive
import app.fieldtick.capture.CaptureData
import app.fieldtick.capture.GattServiceInfo
import app.fieldtick.codec.hexToBytesOrNull
import app.fieldtick.detector.FrameDirection
import app.fieldtick.detector.UsbId
import app.fieldtick.model.Clock
import java.io.File

/** Names derived from the user's `-Pname`. */
data class DriverNames(val pascal: String, val module: String, val pkg: String) {
    val dir: String get() = pkg.replace('.', '/')

    companion object {
        fun of(raw: String): DriverNames {
            val words = raw.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
            require(words.isNotEmpty()) { "name must contain letters or digits" }
            val pascal = words.joinToString("") { it.replaceFirstChar { c -> c.uppercase() } }
            require(pascal.first().isLetter()) { "name must start with a letter" }
            val flat = pascal.lowercase()
            val kebab = pascal.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "-").lowercase()
            return DriverNames(pascal, "detector-$kebab", "app.fieldtick.detector.$flat")
        }
    }
}

/** The generated files, relative to the module directory. */
class GeneratedModule(val names: DriverNames, val files: Map<String, String>, val analyses: List<FrameAnalysis>) {
    fun writeTo(dir: File) {
        files.forEach { (rel, text) ->
            val f = File(dir, rel)
            f.parentFile.mkdirs()
            f.writeText(text)
        }
    }
}

/**
 * Generates a driver module skeleton from a capture archive: build file, matchers and link profiles derived from
 * the advertisement / GATT / USB facts, a protocol stub with frame-boundary guesses, fixtures, a replay test, a
 * conformance-suite stub and a notes file. The result compiles but is NOT a driver: `create()` is a TODO.
 */
object DriverGenerator {
    private const val NUS = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
    private const val SIG_SUFFIX = "-0000-1000-8000-00805f9b34fb"

    fun generate(archive: CaptureArchive, rawName: String): GeneratedModule {
        val names = DriverNames.of(rawName)
        val data = archive.data
        val analyses = analyze(data)
        val files = linkedMapOf<String, String>()
        files["build.gradle.kts"] = buildFile()
        files["src/main/kotlin/${names.dir}/${names.pascal}Protocol.kt"] = protocol(names, analyses)
        files["src/main/kotlin/${names.dir}/${names.pascal}Driver.kt"] = driver(names, data)
        files["src/main/kotlin/${names.dir}/${names.pascal.lowercase()}-driver-metadata.json"] = metadata(names, data)
        files["src/test/kotlin/${names.dir}/${names.pascal}ReplayTest.kt"] = replayTest(names)
        files["src/test/kotlin/${names.dir}/${names.pascal}ConformanceTest.kt"] = conformanceStub(names)
        for ((name, bytes) in archive.files) if (name in FIXTURES) files["src/test/resources/capture/$name"] = bytes.toString(Charsets.UTF_8)
        files["GENERATED.md"] = notes(names, data, analyses)
        return GeneratedModule(names, files, analyses)
    }

    private val FIXTURES = setOf("manifest.json", "advertisement.json", "gatt.json", "usb.json", "device-info.json", "frames.jsonl", "markers.jsonl")

    /** Inbound frames per channel, frames with redacted bytes left out (their checksums can no longer match). */
    fun analyze(data: CaptureData): List<FrameAnalysis> =
        data.frames.filter { it.direction == FrameDirection.IN && it.redactions.isEmpty() }
            .groupBy { it.channel }
            .mapNotNull { (ch, frames) ->
                val bytes = frames.mapNotNull { it.hex.hexToBytesOrNull() }
                if (bytes.isEmpty()) null else FrameAnalyzer.analyze(ch, bytes)
            }
            .sortedByDescending { it.frameCount }

    private fun buildFile() = """
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core:detector"))

    testImplementation(project(":core:detector-testkit"))
}
""".trimStart()

    // ---- protocol ---------------------------------------------------------------------------------

    private fun hexLiteral(b: ByteArray) = b.joinToString(", ") { "0x%02X.toByte()".format(it) }

    private fun protocol(n: DriverNames, analyses: List<FrameAnalysis>): String = buildString {
        val main = analyses.firstOrNull()
        appendLine("package ${n.pkg}")
        appendLine()
        appendLine("import app.fieldtick.detector.framing.DelimiterFramer")
        appendLine("import app.fieldtick.detector.framing.Endian")
        appendLine("import app.fieldtick.detector.framing.LengthFieldFramer")
        appendLine("import app.fieldtick.detector.framing.StreamFramer")
        appendLine()
        appendLine("/**")
        appendLine(" * GENERATED SKELETON from a FieldTick capture. Everything below is a GUESS from statistics over the captured")
        appendLine(" * frames; check each line against the vendor documentation or more captures before relying on it.")
        analyses.take(3).forEach { a ->
            appendLine(" *")
            appendLine(" * Channel ${a.channel}: ${a.frameCount} frames, ${a.minLength}..${a.maxLength} bytes")
            a.notes.forEach { appendLine(" *  - $it") }
            a.length?.let { appendLine(" *  - ${it.description} (${(it.hitRatio * 100).toInt()}% of frames)") }
            a.checksums.take(3).forEach { appendLine(" *  - checksum candidate: ${it.description} (${(it.hitRatio * 100).toInt()}% of frames)") }
        }
        appendLine(" */")
        appendLine("object ${n.pascal}Protocol {")
        appendLine("    /** Leading bytes shared by the captured frames; empty when none were found. */")
        appendLine("    val SYNC: ByteArray = byteArrayOf(${hexLiteral(main?.sync ?: ByteArray(0))})")
        appendLine()
        appendLine("    /** Frame boundary guess. */")
        appendLine("    fun framer(): StreamFramer = " + when {
            main == null -> "TODO(\"no inbound frames were captured: record the detector's data first\")"
            main.delimiter != null && main.delimiter.size == 1 -> "DelimiterFramer(delimiter = 0x%02X.toByte())".format(main.delimiter[0])
            main.delimiter != null -> "DelimiterFramer(delimiter = 0x0A.toByte(), stripCr = true)"
            main.length != null -> "LengthFieldFramer(sync = SYNC, lengthOffset = ${main.length.offset}, lengthSize = ${main.length.size}, endian = Endian.${if (main.length.littleEndian) "LITTLE" else "BIG"}, lengthAdjust = ${main.length.adjust})"
            main.fixedLength != null -> "FixedLengthFramer(${main.fixedLength}, SYNC)"
            else -> "TODO(\"boundaries unknown: see the notes above\")"
        })
        appendLine()
        appendLine("    /** TODO: decode one complete frame into a reading / event. */")
        appendLine("    fun parse(frame: ByteArray): Any? = null")
        appendLine("}")
        if (main?.fixedLength != null && main.delimiter == null) {
            appendLine()
            appendLine("/** Fixed-size frames, optionally aligned on [sync]. */")
            appendLine("class FixedLengthFramer(private val size: Int, private val sync: ByteArray = ByteArray(0)) : StreamFramer {")
            appendLine("    private var buf = ByteArray(0)")
            appendLine("    override fun reset() { buf = ByteArray(0) }")
            appendLine("    override fun feed(bytes: ByteArray): List<app.fieldtick.detector.framing.FramerOutput> {")
            appendLine("        buf += bytes")
            appendLine("        val out = ArrayList<app.fieldtick.detector.framing.FramerOutput>()")
            appendLine("        while (true) {")
            appendLine("            if (sync.isNotEmpty()) {")
            appendLine("                val at = (0..buf.size - sync.size).firstOrNull { i -> sync.indices.all { buf[i + it] == sync[it] } }")
            appendLine("                if (at == null) { buf = buf.copyOfRange(maxOf(0, buf.size - sync.size + 1), buf.size); return out }")
            appendLine("                buf = buf.copyOfRange(at, buf.size)")
            appendLine("            }")
            appendLine("            if (buf.size < size) return out")
            appendLine("            out += app.fieldtick.detector.framing.FramerOutput.Frame(buf.copyOf(size))")
            appendLine("            buf = buf.copyOfRange(size, buf.size)")
            appendLine("        }")
            appendLine("    }")
            appendLine("}")
        }
    }

    // ---- driver -------------------------------------------------------------------------------------

    private fun String.isSig() = lowercase().endsWith(SIG_SUFFIX) && lowercase().startsWith("0000")

    /** Standard Bluetooth services (0x1800..0xFDFF); 0xFExx/0xFFxx and 128-bit UUIDs are vendor specific. */
    private fun String.isStandard() = isSig() && substring(4, 8).toInt(16) < 0xFE00

    private fun uuidExpr(u: String) = if (u.isSig()) "GattProfile.uuid16(0x${u.substring(4, 8).uppercase()})" else "UUID.fromString(\"${u.lowercase()}\")"

    /** Longest name prefix before a trailing id: `AtomFast 1234AB` becomes `AtomFast`. */
    fun namePrefix(name: String): String {
        val m = Regex("^(.*?)[-_ ]?[0-9A-Fa-f]{4,}$").find(name.trim())
        val p = m?.groupValues?.get(1)?.trim()?.trimEnd('-', '_')?.takeIf { it.length >= 3 }
        return p ?: name.trim()
    }

    /** The service to use for the GATT profile: first with both a notifying and a writable characteristic, vendor UUIDs first. */
    fun pickService(services: List<GattServiceInfo>): GattServiceInfo? {
        fun GattServiceInfo.score(): Int {
            val notify = characteristics.any { "notify" in it.properties || "indicate" in it.properties }
            val write = characteristics.any { "write" in it.properties || "write_no_response" in it.properties }
            return (if (notify) 2 else 0) + (if (write) 2 else 0) + (if (!uuid.isStandard()) 1 else 0)
        }
        return services.filter { it.score() >= 2 && !it.uuid.lowercase().startsWith("00001801") && !it.uuid.lowercase().startsWith("00001800") }.maxByOrNull { it.score() }
    }

    private fun driver(n: DriverNames, d: CaptureData): String = buildString {
        val ads = d.advertisements
        val service = d.gatt?.let { pickService(it.services) }
        val advServices = ads.flatMap { it.serviceUuids }.map { it.lowercase() }.distinct()
        val vendorServices = (advServices + listOfNotNull(service?.uuid?.lowercase())).filter { !it.isStandard() && it != NUS }.distinct()
        val genericServices = advServices.filter { it.isStandard() || it == NUS }.distinct()
        val prefix = ads.firstNotNullOfOrNull { it.name?.takeIf { s -> s.isNotBlank() } }?.let(::namePrefix)
        val companies = ads.flatMap { it.manufacturerData.keys }.distinct()
        val usb = d.usb

        appendLine("package ${n.pkg}")
        appendLine()
        appendLine("import app.fieldtick.detector.AdvertisementMatcher")
        appendLine("import app.fieldtick.detector.CharacteristicRole")
        appendLine("import app.fieldtick.detector.CharacteristicSpec")
        appendLine("import app.fieldtick.detector.DetectorConnection")
        appendLine("import app.fieldtick.detector.DetectorDriver")
        appendLine("import app.fieldtick.detector.DetectorSensorKind")
        appendLine("import app.fieldtick.detector.DetectorTransport")
        appendLine("import app.fieldtick.detector.DriverEnvironment")
        appendLine("import app.fieldtick.detector.GattProfile")
        appendLine("import app.fieldtick.detector.LinkProfile")
        appendLine("import app.fieldtick.detector.SubscribeMode")
        appendLine("import app.fieldtick.detector.UsbId")
        appendLine("import app.fieldtick.detector.UsbMatcher")
        appendLine("import app.fieldtick.detector.WriteType")
        appendLine("import java.util.UUID")
        appendLine()
        appendLine("/** GENERATED SKELETON: matchers and link profiles come from the capture, the connection is yours to write. */")
        appendLine("class ${n.pascal}Driver : DetectorDriver {")
        appendLine("    override val id = ID")
        appendLine("    override val displayName = \"${n.pascal}\" // TODO: marketing name")
        appendLine("    override val vendor = \"TODO vendor\"")
        appendLine("    override val experimental = true")
        appendLine("    override val sensorKind = DetectorSensorKind.UNKNOWN // TODO: GEIGER, SCINTILLATOR or SEMICONDUCTOR")
        appendLine()
        appendLine("    override val links: List<LinkProfile> = listOf(")
        val links = ArrayList<String>()
        if (service != null) links += gattLink(n, service, d.gatt?.mtu)
        if (usb != null) links += usbLink(n, d)
        if (links.isEmpty()) links += "        // TODO: no BLE or USB facts in the capture; add the link profile for this detector (see ADDING_A_DETECTOR.md section 5)."
        append(links.joinToString(",\n"))
        appendLine()
        appendLine("    )")
        appendLine()
        if (ads.isNotEmpty() || service != null) {
            appendLine("    override val matcher = AdvertisementMatcher(")
            if (vendorServices.isNotEmpty()) appendLine("        serviceUuids = setOf(${vendorServices.joinToString(", ") { uuidExpr(it) }}),")
            if (genericServices.isNotEmpty()) appendLine("        genericServiceUuids = setOf(${genericServices.joinToString(", ") { uuidExpr(it) }}), // shared with unrelated devices: strengthens a name match only")
            if (prefix != null) appendLine("        namePrefixes = listOf(\"${prefix.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")}\"),")
            if (companies.isNotEmpty()) appendLine("        // Manufacturer company ids seen: ${companies.joinToString { "0x%04X".format(it) }}. Add a manufacturerData predicate if the payload is distinctive.")
            if (vendorServices.isEmpty() && prefix == null) appendLine("        // TODO: nothing distinctive was advertised; match on the GATT service once connected, or on manufacturer data.")
            appendLine("    )")
            appendLine()
        }
        if (usb != null) {
            appendLine("    override val usbMatcher = UsbMatcher(ids = listOf(UsbId(0x%04X, 0x%04X, interfaceClass = %s)))".format(usb.vendorId, usb.productId, usb.interfaces.firstOrNull()?.interfaceClass?.let { "0x%02X".format(it) } ?: "UsbId.CLASS_VENDOR"))
            if (UsbId.isAmbiguous(usb.vendorId, usb.productId)) appendLine("    // NOTE: %04X:%04X is a generic USB-serial bridge: the framework never auto-claims it; the user must pick the driver (see ADDING_A_DETECTOR.md section 5).".format(usb.vendorId, usb.productId))
            appendLine()
        }
        appendLine("    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =")
        appendLine("        TODO(\"write the ${n.pascal}Connection (BaseDetectorConnection): handshake, readings, events. See docs/drivers/ADDING_A_DETECTOR.md section 2.\")")
        appendLine()
        appendLine("    companion object {")
        appendLine("        const val ID = \"${n.pascal.lowercase()}\"")
        appendLine("    }")
        appendLine("}")
    }

    private fun gattLink(n: DriverNames, s: GattServiceInfo, mtu: Int?): String = buildString {
        appendLine("        LinkProfile.BleGatt(")
        appendLine("            GattProfile(")
        appendLine("                name = \"${n.pascal} (BLE)\",")
        appendLine("                serviceUuid = ${uuidExpr(s.uuid)},")
        appendLine("                characteristics = listOf(")
        val specs = ArrayList<String>()
        s.characteristics.forEach { c ->
            val write = "write" in c.properties || "write_no_response" in c.properties
            val inbound = "notify" in c.properties || "indicate" in c.properties
            val read = "read" in c.properties
            val roles = listOfNotNull(if (write) "CharacteristicRole.WRITE" else null, if (inbound) "CharacteristicRole.INBOUND" else null, if (read && !write && !inbound) "CharacteristicRole.READ" else null)
            if (roles.isEmpty()) return@forEach
            val extra = buildString {
                if (write) append(", writeType = WriteType.${if ("write_no_response" in c.properties) "WITHOUT_RESPONSE" else "WITH_RESPONSE"}")
                if (inbound) append(", subscribe = SubscribeMode.${if ("notify" in c.properties) "NOTIFY" else "INDICATE"}")
                if (!(write || inbound)) append(", required = false")
            }
            specs += "                    CharacteristicSpec(${uuidExpr(c.uuid)}, setOf(${roles.joinToString()})$extra, label = \"${c.uuid.take(8)}\")"
        }
        if (s.characteristics.none { "write" in it.properties || "write_no_response" in it.properties }) {
            appendLine("                    // TODO: this service has no writable characteristic; GattProfile.validate() requires one. Push-only devices")
            appendLine("                    // need a placeholder WRITE characteristic until the profile allows none (see ADDING_A_DETECTOR.md).")
        }
        append(specs.joinToString(",\n"))
        appendLine(",")
        appendLine("                ),")
        appendLine("                preferredMtu = ${(mtu ?: 23).coerceIn(23, 517)},")
        appendLine("            ),")
        append("        )")
    }

    private fun usbLink(n: DriverNames, d: CaptureData): String {
        val usb = d.usb!!
        val baud = d.frames.firstNotNullOfOrNull { f -> Regex("^serial@(\\d+)$").find(f.channel)?.groupValues?.get(1)?.toIntOrNull() }
        val bulk = usb.interfaces.flatMap { i -> i.endpoints.map { i to it } }.firstOrNull { it.second.transferType == 2 && it.second.isIn }
        val serialLike = usb.interfaces.any { it.interfaceClass == 0x0A || it.interfaceClass == 0x02 } || UsbId.isAmbiguous(usb.vendorId, usb.productId)
        return if (serialLike || bulk == null) {
            "        LinkProfile.UsbSerial(\"${n.pascal} (USB serial)\", ids = listOf(UsbId(0x%04X, 0x%04X)), baud = %d) // TODO: confirm the baud rate".format(usb.vendorId, usb.productId, baud ?: 115_200)
        } else {
            val out = usb.interfaces.flatMap { it.endpoints }.firstOrNull { !it.isIn && it.transferType == 2 }
            "        LinkProfile.UsbBulk(\"${n.pascal} (USB bulk)\", ids = listOf(UsbId(0x%04X, 0x%04X, interfaceClass = %d)), iface = %d, epOut = %s, epIn = 0x%02X, maxPacket = %d)".format(
                usb.vendorId, usb.productId, bulk.first.interfaceClass, bulk.first.number, out?.let { "0x%02X".format(it.address) } ?: "0x01 /* TODO: no OUT endpoint seen */", bulk.second.address, bulk.second.maxPacket,
            )
        }
    }

    // ---- metadata, tests, notes ------------------------------------------------------------------

    private fun metadata(n: DriverNames, d: CaptureData): String {
        val transports = buildList {
            if (d.gatt != null || d.advertisements.isNotEmpty()) add("\"Bluetooth LE\"")
            if (d.usb != null) add("\"USB\"")
            if (d.lan != null) add("\"LAN\"")
            if (isEmpty()) add("\"TODO\"")
        }
        return """
{
  "displayName": "${n.pascal}",
  "transports": [${transports.joinToString(", ")}],
  "status": "experimental",
  "readOnly": true,
  "models": ["${n.pascal}"],
  "modelsSource": "docs/drivers/ADDING_A_DETECTOR.md",
  "capabilities": ["TODO"],
  "limitations": "Generated skeleton from a capture: not verified on hardware.",
  "attribution": "TODO",
  "documentation": "docs/drivers/ADDING_A_DETECTOR.md"
}
""".trimStart()
    }

    private fun replayTest(n: DriverNames) = """
package ${n.pkg}

import app.fieldtick.detector.framing.FramerOutput
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Replays the captured inbound frames through the protocol's framer. Tighten the assertions as the protocol becomes clear. */
class ${n.pascal}ReplayTest {
    private val frames: List<Pair<String, ByteArray>> = (javaClass.getResourceAsStream("/capture/frames.jsonl")?.bufferedReader()?.readLines().orEmpty())
        .filter { Regex("\"dir\"\\s*:\\s*\"in\"").containsMatchIn(it) && !it.contains("\"redacted\"") }
        .map { line ->
            val ch = Regex("\"ch\"\\s*:\\s*\"([^\"]*)\"").find(line)!!.groupValues[1]
            val hex = Regex("\"hex\"\\s*:\\s*\"([0-9a-f]*)\"").find(line)!!.groupValues[1]
            ch to ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }

    @Test fun `the capture contains inbound frames`() {
        assertThat(frames).isNotEmpty()
    }

    @Test fun `the framer recovers frames from the captured stream`() {
        val framer = ${n.pascal}Protocol.framer()
        val channel = frames.groupBy { it.first }.maxByOrNull { it.value.size }!!.value
        val out = channel.flatMap { framer.feed(it.second) }
        assertThat(out.filterIsInstance<FramerOutput.Frame>()).isNotEmpty()
    }
}
""".trimStart()

    private fun conformanceStub(n: DriverNames) = """
package ${n.pkg}

import org.junit.Ignore
import org.junit.Test

/**
 * TODO: the shared conformance kit. Write a simulated peripheral (see MultiGeigerDriverTest: SimulatedDetector wrapping
 * a LoopbackGattTransport, or LoopbackStreamTransport for USB/SPP/LAN), then replace this stub with
 *
 *     class ${n.pascal}ConformanceTest : DetectorConformanceSuite() {
 *         override val driver: DetectorDriver = ${n.pascal}Driver()
 *         override fun newDetector(clock: Clock, scope: CoroutineScope) = TODO("your SimulatedDetector")
 *     }
 */
class ${n.pascal}ConformanceStubTest {
    @Ignore("write the connection and a simulator first")
    @Test fun `conformance suite`() = Unit
}
""".trimStart()

    private fun notes(n: DriverNames, d: CaptureData, analyses: List<FrameAnalysis>): String = buildString {
        appendLine("# ${n.pascal}: generated from a capture")
        appendLine()
        appendLine("Module `${n.module}` (package `${n.pkg}`). Generated by `:tools:capture-to-driver`; everything is a starting point.")
        appendLine()
        appendLine("## What the capture contained")
        appendLine("- transport: ${d.transport.id}, outcome ${d.outcome.name.lowercase()}, ${d.frames.size} frames, ${d.markers.size} markers")
        if (d.truncated.isNotEmpty()) appendLine("- truncated: ${d.truncated.joinToString()}")
        if (d.errors.isNotEmpty()) appendLine("- capture problems: ${d.errors.joinToString("; ")}")
        analyses.forEach { a ->
            appendLine("- channel `${a.channel}`: ${a.frameCount} usable frames, ${a.minLength}..${a.maxLength} bytes")
            a.notes.forEach { appendLine("  - $it") }
            a.length?.let { appendLine("  - ${it.description}") }
            a.checksums.forEach { appendLine("  - checksum candidate: ${it.description}") }
        }
        if (analyses.isEmpty()) appendLine("- no inbound frames without redacted bytes: ask for a capture with the detector running")
        appendLine()
        appendLine("## Next steps")
        appendLine("1. Add `include(\":core:${n.module}\")` to settings.gradle.kts and `implementation(project(\":core:${n.module}\"))` to app/build.gradle.kts.")
        appendLine("2. Write the connection (`${n.pascal}Driver.create`): handshake, readings, events. See docs/drivers/ADDING_A_DETECTOR.md.")
        appendLine("3. Make the replay test assert real decoded values, then write the simulator and the conformance test.")
        appendLine("4. Run `./gradlew generateDocs checkDocs` (the metadata file lists the driver as experimental).")
        appendLine("5. Frames in the capture had serial numbers and addresses zeroed (`redacted` ranges): checksums over those frames cannot match, they were left out of the statistics.")
    }
}
