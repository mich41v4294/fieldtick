package app.fieldtick.fuzz

import app.fieldtick.export.BgeigieLogReader
import app.fieldtick.export.GpxAreas
import app.fieldtick.export.GpxReader
import app.fieldtick.export.N42Reader
import app.fieldtick.export.RcTrackReader
import app.fieldtick.export.RcspgFormat
import app.fieldtick.export.SpectrumXmlReader
import app.fieldtick.export.TripArchive
import app.fieldtick.export.TripException
import app.fieldtick.export.TripJpeg
import app.fieldtick.export.layerindex.LayerIndex
import com.code_intelligence.jazzer.junit.FuzzTest
import java.io.IOException
import java.io.StringReader
import java.nio.file.Files

/** Importers for third-party and shared files: GPX, N42, spectrum XML, RadiaCode tracks, bGeigie logs, trip files. */
class ExportFuzzTest {
    private val bad = arrayOf(IOException::class.java, IllegalArgumentException::class.java)

    @FuzzTest(maxDuration = "60s")
    fun gpxRead(data: ByteArray) {
        Fz.run(*bad) { GpxReader.read(Fz.stream(data)) }
    }

    @FuzzTest(maxDuration = "30s")
    fun gpxScanAndMap(data: ByteArray) {
        Fz.run(*bad) { GpxReader.scan(Fz.stream(data)) }
        Fz.run(*bad) { GpxReader.readForMap(Fz.stream(data), maxPoints = 10_000) }
        Fz.run(*bad) { GpxAreas.analyze(Fz.stream(data)) }
    }

    @FuzzTest(maxDuration = "60s")
    fun n42(data: ByteArray) {
        Fz.run(*bad) { N42Reader.readAll(Fz.stream(data)) }
        Fz.run(*bad) { N42Reader.readMeasurements(Fz.stream(data)) }
    }

    @FuzzTest(maxDuration = "60s")
    fun spectrumXml(data: ByteArray) {
        Fz.run(*bad) { SpectrumXmlReader.readAll(Fz.stream(data)) }
    }

    @FuzzTest(maxDuration = "60s")
    fun rcTrack(data: ByteArray) {
        val text = String(data, Charsets.UTF_8)
        Fz.run(*bad) { RcTrackReader.read(text) }
        Fz.run(*bad) { RcTrackReader.read(StringReader(text)) }
    }

    @FuzzTest(maxDuration = "60s")
    fun rcspg(data: ByteArray) {
        Fz.run(*bad) { RcspgFormat.read(Fz.stream(data)) }
    }

    @FuzzTest(maxDuration = "60s")
    fun bgeigie(data: ByteArray) {
        Fz.run(*bad) { BgeigieLogReader.read(StringReader(String(data, Charsets.UTF_8))) }
    }

    @FuzzTest(maxDuration = "60s")
    fun tripArchive(data: ByteArray) {
        val f = Files.createTempFile("fz", ".fieldtick").toFile()
        try {
            f.writeBytes(data)
            Fz.run(TripException::class.java) {
                TripArchive.open(f).use { a ->
                    a.sessionEntries.forEach { Fz.run(TripException::class.java) { a.readTrack(it) } }
                    a.spectrumEntries.forEach { Fz.run(TripException::class.java) { a.readSpectrum(it) } }
                    Fz.run(TripException::class.java) { a.readFinds() }
                    Fz.run(TripException::class.java) { a.readAreas() }
                    a.photoEntries.take(2).forEach { Fz.run(TripException::class.java) { a.readPhoto(it) } }
                    a.voiceEntries.take(2).forEach { Fz.run(TripException::class.java) { a.readVoice(it) } }
                }
            }
        } finally {
            f.delete()
        }
    }

    @FuzzTest(maxDuration = "30s")
    fun tripManifest(data: ByteArray) {
        Fz.run(TripException::class.java) { TripArchive.parseManifest(String(data, Charsets.UTF_8)) }
    }

    @FuzzTest(maxDuration = "30s")
    fun jpegMetadata(data: ByteArray) {
        Fz.run { TripJpeg.isJpeg(data); TripJpeg.stripMetadata(data); TripJpeg.inspect(data); TripJpeg.hasMetadata(data) }
    }

    /** A damaged big-layer index must be rejected on open or answer queries safely, never crash the map. */
    @FuzzTest(maxDuration = "60s")
    fun layerIndex(data: ByteArray) {
        val f = Files.createTempFile("fz", ".idx").toFile()
        try {
            f.writeBytes(data)
            val idx = LayerIndex.open(f) ?: return
            idx.use {
                Fz.run {
                    it.query(-180.0, -90.0, 180.0, 90.0, 2.0)
                    it.query(10.0, 40.0, 20.0, 50.0, 14.0)
                    it.clusterCells(5)
                    it.lines(-180.0, -90.0, 180.0, 90.0, 3.0)
                    for (i in 0 until minOf(it.pointCount, 50)) it.label(i)
                    var n = 0
                    it.forEachPoint { _, _, _ -> if (++n > 100_000) return@forEachPoint }
                }
            }
        } finally {
            f.delete()
        }
    }
}
