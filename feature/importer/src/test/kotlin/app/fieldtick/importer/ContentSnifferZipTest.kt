package app.fieldtick.importer

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Sniffing must stay bounded by bytes actually read, never by sizes a zip declares. */
class ContentSnifferZipTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zeros(zos: ZipOutputStream, bytes: Long) {
        val chunk = ByteArray(1 shl 20)
        var left = bytes
        while (left > 0) {
            val n = minOf(left, chunk.size.toLong()).toInt()
            zos.write(chunk, 0, n)
            left -= n
        }
    }

    /** DEFLATED entries written to a stream carry a data descriptor: the local header size is -1. */
    private fun zip(name: String, build: (ZipOutputStream) -> Unit): File {
        val f = File(tmp.newFolder(), name)
        ZipOutputStream(f.outputStream().buffered()).use(build)
        return f
    }

    private fun withoutCentralDirectory(f: File): File {
        val bytes = f.readBytes()
        var cut = -1
        for (i in 0 until bytes.size - 4) {
            if (bytes[i] == 0x50.toByte() && bytes[i + 1] == 0x4B.toByte() &&
                bytes[i + 2] == 0x01.toByte() && bytes[i + 3] == 0x02.toByte()
            ) { cut = i; break }
        }
        check(cut > 0)
        return File(f.parentFile, "damaged.zip").also { it.writeBytes(bytes.copyOf(cut)) }
    }

    @Test fun highRatioArchiveIsSniffedFromTheCentralDirectoryWithoutInflatingIt() {
        val f = zip("bomb.zip") { zos ->
            zos.putNextEntry(ZipEntry("manifest.json")); zos.write("""{"format":"x"}""".toByteArray()); zos.closeEntry()
            zos.putNextEntry(ZipEntry("database/fieldtick.db")); zeros(zos, 600L * 1024 * 1024); zos.closeEntry()
        }
        assertThat(f.length()).isLessThan(5L * 1024 * 1024)
        val start = System.nanoTime()
        val sniff = ContentSniffer.inspect(f)
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(2_000)
        assertThat(sniff.isZip).isTrue()
        assertThat(sniff.zipHasManifest).isTrue()
        assertThat(sniff.zipHasDatabase).isTrue()
        assertThat(sniff.zipManifestJson).contains("format")
    }

    @Test fun streamingFallbackCountsRealBytesAndAbortsBeyondTheCap() {
        val damaged = withoutCentralDirectory(zip("bomb.zip") { zos ->
            zos.putNextEntry(ZipEntry("a.bin")); zeros(zos, 64L * 1024 * 1024); zos.closeEntry()
        })
        val e = assertThrows(ImportException::class.java) {
            ContentSniffer.inspectZipStreaming(damaged, null, inflateCapBytes = 8L * 1024 * 1024)
        }
        assertThat(e.code).isEqualTo(ImportErrorCode.ZIP_BOMB)
    }

    @Test fun streamedEntriesWithUnknownSizeAreStillIdentifiedWithinTheCap() {
        val streamed = zip("s.zip") { zos ->
            zos.putNextEntry(ZipEntry("manifest.json")); zos.write("""{"k":1}""".toByteArray()); zos.closeEntry()
            zos.putNextEntry(ZipEntry("database/fieldtick.db")); zos.write(ByteArray(1000)); zos.closeEntry()
        }
        val damaged = withoutCentralDirectory(streamed)
        val facts = ContentSniffer.inspectZipStreaming(damaged, null, inflateCapBytes = 1L * 1024 * 1024)
        assertThat(facts.hasManifest).isTrue()
        assertThat(facts.hasDb).isTrue()
        assertThat(facts.manifestJson).isEqualTo("""{"k":1}""")
        // And the public entry point survives the damaged directory via the same fallback.
        assertThat(ContentSniffer.inspect(damaged).zipHasManifest).isTrue()
    }

    @Test fun oversizedManifestIsRejectedByBytesReadNotDeclaredSize() {
        val f = zip("m.zip") { zos ->
            zos.putNextEntry(ZipEntry("manifest.json")); zeros(zos, 10L * 1024 * 1024); zos.closeEntry()
        }
        val e = assertThrows(ImportException::class.java) { ContentSniffer.inspect(f) }
        assertThat(e.code).isEqualTo(ImportErrorCode.ZIP_BOMB)
        val e2 = assertThrows(ImportException::class.java) { ContentSniffer.inspect(withoutCentralDirectory(f)) }
        assertThat(e2.code).isEqualTo(ImportErrorCode.ZIP_BOMB)
    }

    @Test fun tooManyEntriesIsRejected() {
        val f = zip("many.zip") { zos ->
            for (i in 0..ImportSizeCaps.MAX_ZIP_ENTRIES) { zos.putNextEntry(ZipEntry("e$i")); zos.closeEntry() }
        }
        val e = assertThrows(ImportException::class.java) { ContentSniffer.inspect(f) }
        assertThat(e.code).isEqualTo(ImportErrorCode.ZIP_BOMB)
    }
}
