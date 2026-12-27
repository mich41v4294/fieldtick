package app.fieldtick.importer

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/**
 * Seeded randomized robustness tests for the file sniffer that sees every shared or picked file first: random bytes, byte
 * flips, truncation, length-field inflation, deeply nested XML/JSON, invalid UTF-8 and zip bombs/slips. Allowed outcomes are a
 * [FileSniff] or the typed [ImportException] (plus [IOException] for a damaged zip, which the import controller reports as a
 * generic failure); everything else, and any run over a few seconds, fails.
 */
class ContentSnifferRobustnessTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun inspect(bytes: ByteArray) {
        val f = File(tmp.root, "in.bin").apply { writeBytes(bytes) }
        val start = System.nanoTime()
        try {
            ContentSniffer.inspect(f)
        } catch (_: ImportException) {
        } catch (_: IOException) {
        }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertThat(ms).isLessThan(5_000)
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z -> for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return bos.toByteArray()
    }

    private fun mutate(rnd: Random, src: ByteArray): ByteArray {
        var b = src.copyOf()
        repeat(rnd.nextInt(1, 8)) {
            when (rnd.nextInt(6)) {
                0 -> if (b.isNotEmpty()) b[rnd.nextInt(b.size)] = (b[rnd.nextInt(b.size)].toInt() xor (1 shl rnd.nextInt(8))).toByte()
                1 -> b = b.copyOf(rnd.nextInt(b.size + 1))
                2 -> if (b.size > 4) { val i = rnd.nextInt(b.size - 4); for (k in 0 until 4) b[i + k] = 0xFF.toByte() }
                3 -> if (b.isNotEmpty()) { val i = rnd.nextInt(b.size); b = b.copyOfRange(0, i) + ByteArray(rnd.nextInt(64)) { rnd.nextInt().toByte() } + b.copyOfRange(i, b.size) }
                4 -> if (b.isNotEmpty()) b[rnd.nextInt(b.size)] = 0
                else -> b += b.copyOf(minOf(b.size, rnd.nextInt(1, 128)))
            }
        }
        return b
    }

    @Test fun randomBytes() {
        val rnd = Random(1)
        repeat(300) { inspect(ByteArray(rnd.nextInt(0, 4096)) { rnd.nextInt().toByte() }) }
    }

    @Test fun mutatedZips() {
        val rnd = Random(2)
        val valid = zipOf(
            "manifest.json" to """{"format":1,"dbVersion":1}""".toByteArray(),
            "database/fieldtick.db" to ByteArray(500) { it.toByte() },
            "photos/a.jpg" to ByteArray(300),
        )
        inspect(valid)
        repeat(1_000) { inspect(mutate(rnd, valid)) }
    }

    @Test fun hostileZipEntryNames() {
        for (name in listOf("../x", "/abs", "a/../../b", "c:\\x", "a\u0000b", "", "\\\\srv\\share", "a/./../../..", "a".repeat(70_000))) {
            inspect(runCatching { zipOf(name to byteArrayOf(1)) }.getOrDefault(ByteArray(0)))
        }
    }

    @Test fun mutatedTextFormats() {
        val rnd = Random(3)
        val seeds = listOf(
            """<?xml version="1.0"?><gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1"><wpt lat="1" lon="2"/></gpx>""",
            """<!DOCTYPE x [<!ENTITY a "b">]><x>&a;</x>""",
            """{"schema":"fieldtick.detector-config","markers":[],"format":"x"}""",
            "Track: 1\tx\n1\t2\t3\n",
            "#bGeigie\n\$BNRDD,1,2020-01-01T00:00:00Z,1,2,3,4,5,6,7*00\n",
        ).map { it.toByteArray() }
        repeat(1_500) { inspect(mutate(rnd, seeds[it % seeds.size])) }
    }

    @Test fun nestedAndHugeTextDoesNotHang() {
        inspect(("<a>".repeat(200_000)).toByteArray())
        inspect(("{\"schema\":".repeat(200_000)).toByteArray())
        inspect(("[".repeat(500_000)).toByteArray())
        inspect(("<!--" + "x".repeat(3_000_000)).toByteArray())
        inspect(("{\"a\":\"" + "x".repeat(3_000_000)).toByteArray())
    }

    @Test fun invalidUtf8AndUtf16() {
        val rnd = Random(4)
        repeat(200) {
            val bom = listOf(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), byteArrayOf(0xFF.toByte(), 0xFE.toByte()), byteArrayOf(0xFE.toByte(), 0xFF.toByte()), ByteArray(0))[rnd.nextInt(4)]
            val body = ByteArray(rnd.nextInt(0, 2000)) { if (rnd.nextInt(3) == 0) 0 else (0x80 + rnd.nextInt(0x80)).toByte() }
            inspect(bom + "<x>".toByteArray() + body)
            inspect(bom + "{\"schema\"".toByteArray() + body)
        }
    }
}
