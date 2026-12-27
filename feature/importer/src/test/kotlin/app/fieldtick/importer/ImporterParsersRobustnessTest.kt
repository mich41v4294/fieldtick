package app.fieldtick.importer

import app.fieldtick.export.ExportSpectrum
import app.fieldtick.export.N42Writer
import app.fieldtick.export.SpectrumXmlWriter
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

/**
 * Seeded randomized robustness of the importer's own parsing layer above the sniffer: the spectrum file parser shared by
 * the Import Hub and the Saved-spectra screen (RadiaCode XML and N42) and the detector-config envelope. The readers below
 * them are fuzzed in :core:fuzz. Allowed outcomes: a result or the typed failure ([ImportException], or
 * [IllegalArgumentException] for the envelope, which the handler reports); anything else, or a run over 5 s, fails.
 */
class ImporterParsersRobustnessTest {
    private val spectrum = ExportSpectrum(
        counts = LongArray(64) { (it % 7).toLong() }, a0 = 0.0, a1 = 3.0, a2 = 0.0, realTimeS = 10.0, liveTimeS = 9.0,
        startWallMs = 1_700_000_000_000L, endWallMs = 1_700_000_010_000L, serial = "RC-110-000001", model = "RadiaCode-110", name = "x",
    )

    private fun mutate(rnd: Random, src: ByteArray): ByteArray {
        var b = src.copyOf()
        repeat(rnd.nextInt(1, 8)) {
            when (rnd.nextInt(6)) {
                0 -> if (b.isNotEmpty()) b[rnd.nextInt(b.size)] = (b[rnd.nextInt(b.size)].toInt() xor (1 shl rnd.nextInt(8))).toByte()
                1 -> b = b.copyOf(rnd.nextInt(b.size + 1))
                2 -> if (b.isNotEmpty()) { val i = rnd.nextInt(b.size); b = b.copyOfRange(0, i) + ByteArray(rnd.nextInt(64)) { rnd.nextInt().toByte() } + b.copyOfRange(i, b.size) }
                3 -> if (b.isNotEmpty()) b[rnd.nextInt(b.size)] = "<>&\"'/=".random(rnd).code.toByte()
                4 -> if (b.isNotEmpty()) b[rnd.nextInt(b.size)] = ('0'.code + rnd.nextInt(10)).toByte()
                else -> b += b.copyOf(minOf(b.size, rnd.nextInt(1, 128)))
            }
        }
        return b
    }

    private fun parse(bytes: ByteArray) {
        val start = System.nanoTime()
        try {
            SpectrumImport.parse(bytes.inputStream())
        } catch (_: ImportException) {
        }
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(5_000)
    }

    @Test fun spectrumFilesSurviveMutation() {
        val rnd = Random(11)
        val seeds = listOf(
            SpectrumXmlWriter.toString(spectrum).toByteArray(),
            N42Writer.toString(spectrum).toByteArray(),
            N42Writer.toString(spectrum.copy(background = spectrum.copy(name = "bg"))).toByteArray(),
        )
        for (s in seeds) { parse(s); repeat(700) { parse(mutate(rnd, s)) } }
        repeat(200) { parse(ByteArray(rnd.nextInt(0, 2048)) { rnd.nextInt().toByte() }) }
    }

    @Test fun spectrumFilesHostileShapes() {
        parse("<RadInstrumentData>".repeat(20_000).toByteArray())
        parse(("<a>".repeat(30_000)).toByteArray())
        parse("<?xml version='1.0'?><ResultDataFile><FormatVersion>120920</FormatVersion>".toByteArray())
        parse(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x3C, 0x00, 0x61, 0x00))
        parse(ByteArray(0))
    }

    private fun decode(text: String) {
        try {
            DetectorConfigEnvelope.decode(text)
        } catch (e: IllegalArgumentException) {
            assertThat(e).isNotInstanceOf(NumberFormatException::class.java)
        }
    }

    @Test fun detectorConfigEnvelopeSurvivesMutation() {
        val rnd = Random(12)
        val good = DetectorConfigEnvelope(driverId = "radiacode", displayName = "RC", config = kotlinx.serialization.json.buildJsonObject { }, createdAt = 5L).toJson()
        decode(good)
        repeat(1_500) { decode(String(mutate(rnd, good.toByteArray()), Charsets.UTF_8)) }
        decode("[".repeat(100_000))
        decode("{\"schema\":\"fieldtick.detector-config\",\"version\":99999999999999999999,\"driverId\":\"x\",\"config\":{}}")
        decode("{\"schema\":\"fieldtick.detector-config\",\"version\":1,\"driverId\":\"x\",\"createdAt\":1e400,\"config\":{}}")
        decode("")
    }
}
