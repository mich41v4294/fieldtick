package app.fieldtick.importer

import app.fieldtick.detector.CustomDetectorConfig
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.data.db.CustomMapLayerRecord
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.settings.AppSettingsJson
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.SettingKeys
import app.fieldtick.export.ExportSpectrum
import app.fieldtick.export.N42Writer
import app.fieldtick.export.SpectrumXmlWriter
import app.fieldtick.importer.handlers.GpxImportHandler
import app.fieldtick.model.AppSettings
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class ImportHubTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var stagingDir: File
    private lateinit var ingestion: SafeIngestion
    private lateinit var backend: FakeImportBackend
    private lateinit var configRegistry: DetectorConfigRegistry
    private lateinit var registry: ImportRegistry

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        stagingDir = tmp.newFolder("staging")
        ingestion = SafeIngestion(stagingDir, ContextImportStrings(context))
        backend = FakeImportBackend(tmp.newFolder("photos"), tmp.newFolder("snapshots"))
        configRegistry = DetectorConfigRegistry()
        registry = createDefaultImportRegistry(backend, ContextImportStrings(context), configRegistry)
        TestFileProvider.files.clear()
        Robolectric.buildContentProvider(TestFileProvider::class.java).create(AUTHORITY)
    }

    // ---- Intent URI extraction ------------------------------------------------------------------

    @Test
    fun intentExtractor_handlesSendSendMultipleAndView_withDedupe() {
        val u1 = Uri.parse("content://$AUTHORITY/a.rctrk")
        val u2 = Uri.parse("content://$AUTHORITY/b.xml")

        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, u1)
            clipData = ClipData.newRawUri("a", u1)
        }
        assertThat(IntentUriExtractor.extract(send).map { it.uri }).containsExactly(u1)

        val multi = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(u1, u2))
        }
        assertThat(IntentUriExtractor.extract(multi).map { it.uri }).containsExactly(u1, u2).inOrder()

        val view = Intent(Intent.ACTION_VIEW).apply { setDataAndType(u2, "application/xml") }
        assertThat(IntentUriExtractor.extract(view).map { it.uri }).containsExactly(u2)
    }

    // ---- ContentProvider ingestion + wrong MIME -------------------------------------------------

    @Test
    fun contentProvider_wrongMimeStillSniffsRealFormat() = runTest {
        val zipFile = writeValidBackupZip()
        val uri = registerFile("definitely_not_a_zip.txt", zipFile, mime = "text/plain")

        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectUris(context.contentResolver, listOf(IncomingImportUri(uri, "text/plain")))

        val item = controller.state.value.items.single()
        assertThat(item.status).isEqualTo(ImportItemStatus.Ready)
        assertThat(item.preview).isInstanceOf(ImportPreview.Backup::class.java)
    }

    // ---- Security checks ------------------------------------------------------------------------

    @Test
    fun zipSlip_isRejected() = runTest {
        val evilZip = File(tmp.root, "slip.zip")
        ZipOutputStream(FileOutputStream(evilZip)).use { z ->
            z.putNextEntry(ZipEntry("../../etc/passwd"))
            z.write("nope".toByteArray())
            z.closeEntry()
        }
        val uri = registerFile("backup.zip", evilZip, "application/zip")
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectUris(context.contentResolver, listOf(IncomingImportUri(uri, "application/zip")))

        val failed = controller.state.value.items.single().status as ImportItemStatus.Failed
        assertThat(failed.errorCode).isEqualTo(ImportErrorCode.UNSAFE_ZIP_PATH)
        assertThat(failed.securityViolation).isTrue()
    }

    @Test
    fun zipBomb_tooManyEntriesRejected() = runTest {
        val bomb = File(tmp.root, "bomb.zip")
        ZipOutputStream(FileOutputStream(bomb)).use { z ->
            repeat(ImportSizeCaps.MAX_ZIP_ENTRIES + 5) { i ->
                z.putNextEntry(ZipEntry("f$i.txt"))
                z.closeEntry()
            }
        }
        val uri = registerFile("bomb.zip", bomb, "application/zip")
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectUris(context.contentResolver, listOf(IncomingImportUri(uri, "application/zip")))

        val failed = controller.state.value.items.single().status as ImportItemStatus.Failed
        assertThat(failed.errorCode).isEqualTo(ImportErrorCode.ZIP_BOMB)
        assertThat(failed.securityViolation).isTrue()
    }

    @Test
    fun xmlEntityBomb_isRejectedBeforeParsing() = runTest {
        val xml = File(tmp.root, "xxe.xml").apply {
            writeText("""<?xml version="1.0"?><!DOCTYPE x [<!ENTITY lol "lol">]><ResultDataFile>&lol;</ResultDataFile>""")
        }
        val uri = registerFile("spectrum.xml", xml, "application/xml")
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectUris(context.contentResolver, listOf(IncomingImportUri(uri, "application/xml")))

        val failed = controller.state.value.items.single().status as ImportItemStatus.Failed
        assertThat(failed.errorCode).isEqualTo(ImportErrorCode.XML_ENTITY_FORBIDDEN)
        assertThat(failed.securityViolation).isTrue()
    }

    @Test
    fun hugeJsonConfig_exceedsCapAndIsRejected() = runTest {
        val huge = File(tmp.root, "huge.json").apply {
            writeText("""{"schema":"fieldtick.app-settings","version":1,"pad":"${"A".repeat((ImportSizeCaps.JSON_CONFIG_BYTES + 1024).toInt())}"}""")
        }
        val uri = registerFile("huge.json", huge, "application/json")
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectUris(context.contentResolver, listOf(IncomingImportUri(uri, "application/json")))

        val failed = controller.state.value.items.single().status as ImportItemStatus.Failed
        assertThat(failed.errorCode).isEqualTo(ImportErrorCode.TOO_LARGE)
    }

    @Test
    fun jsonTrackDetection_scansBeyondHeaderAndAboveOneMiB() {
        val beyondHeader = File(tmp.root, "markers-late.json").apply {
            writeText("""{"schema":"fieldtick.test","title":"${"x".repeat(ImportSizeCaps.SNIFF_HEAD_BYTES + 128)}","markers":[]}""")
        }
        assertThat(ContentSniffer.inspect(beyondHeader).jsonHasMarkers).isTrue()

        val large = File(tmp.root, "large-track.json").apply {
            writeText("""{"title":"${"x".repeat(ImportSizeCaps.JSON_CONFIG_BYTES.toInt() + 4096)}","markers":[]}""")
        }
        assertThat(large.length()).isGreaterThan(ImportSizeCaps.JSON_CONFIG_BYTES)
        assertThat(ContentSniffer.inspect(large).jsonHasMarkers).isTrue()
    }

    @Test
    fun ingestionHardCap_rejectsOversizedStream() {
        val bigStream = ByteArray(4096).inputStream()
        var thrown: ImportException? = null
        try {
            ingestion.copyFromStream(bigStream, "big.bin", maxBytes = 1024)
        } catch (e: ImportException) {
            thrown = e
        }
        assertThat(thrown?.code).isEqualTo(ImportErrorCode.TOO_LARGE)
    }

    @Test
    fun gpx_previewPersistsAndDeduplicatesMapLayer() = runTest {
        val gpx = File(tmp.root, "custom.gpx").apply {
            writeText("""<gpx version="1.1" creator="test" xmlns="http://www.topografix.com/GPX/1/1" xmlns:osmand="https://osmand.net"><metadata><name>Custom places</name></metadata><wpt lat="49.0" lon="14.0"><name>Place</name><extensions><osmand:color>#FF0000</osmand:color></extensions></wpt></gpx>""")
        }
        val first = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        first.inspectFiles(listOf(stage(gpx, "custom.gpx", "application/gpx+xml")))
        val preview = first.state.value.items.single().preview as ImportPreview.Gpx
        assertThat(preview.layer.name).isEqualTo("Custom places")
        assertThat(preview.pointCount).isEqualTo(1)
        // The preview layer is geometry-free; the counts above are the source of truth for the card.
        assertThat(preview.layer.waypoints).isEmpty()
        assertThat(preview.layer.tracks).isEmpty()
        first.importAllReady()
        assertThat(backend.importedMapLayers).hasSize(1)
        assertThat((first.state.value.items.single().status as ImportItemStatus.Done).result.openTarget).isEqualTo(OpenTarget.Map)

        val second = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        second.inspectFiles(listOf(stage(gpx, "copy.gpx", "application/octet-stream")))
        val duplicate = second.state.value.items.single()
        assertThat((duplicate.preview as ImportPreview.Gpx).duplicateLayerId).isNotNull()
        assertThat(duplicate.canImport).isFalse()
        second.updateOptions(duplicate.id) { it.copy(allowDuplicateMapLayer = true) }
        second.importAllReady()
        assertThat(backend.importedMapLayers).hasSize(2)
    }

    @Test
    fun gpx_longPrologIsDetectedBeyondSniffHeader() = runTest {
        val gpx = File(tmp.root, "long-prolog.gpx").apply {
            writeText("<!--${"x".repeat(ImportSizeCaps.SNIFF_HEAD_BYTES + 128)}--><gpx version=\"1.1\" creator=\"test\" xmlns=\"http://www.topografix.com/GPX/1/1\"><wpt lat=\"49\" lon=\"14\"/></gpx>")
        }
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(gpx, gpx.name, "application/gpx+xml")))

        val item = controller.state.value.items.single()
        assertThat(item.status).isEqualTo(ImportItemStatus.Ready)
        assertThat(item.preview).isInstanceOf(ImportPreview.Gpx::class.java)
        assertThat((item.preview as ImportPreview.Gpx).pointCount).isEqualTo(1)
    }

    @Test
    fun gpx_osmandCaptionOnlyWhenExtensionsPresent() = runTest {
        val plain = File(tmp.root, "plain.gpx").apply {
            writeText("""<gpx version="1.1" creator="test" xmlns="http://www.topografix.com/GPX/1/1"><wpt lat="49.0" lon="14.0"/></gpx>""")
        }
        val osm = File(tmp.root, "osm.gpx").apply {
            writeText("""<gpx version="1.1" creator="test" xmlns="http://www.topografix.com/GPX/1/1" xmlns:osmand="https://osmand.net"><wpt lat="49.0" lon="14.0"><extensions><osmand:color>#FF0000</osmand:color></extensions></wpt></gpx>""")
        }
        val c = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        c.inspectFiles(listOf(stage(plain, "plain.gpx", "application/gpx+xml"), stage(osm, "osm.gpx", "application/gpx+xml")))
        val previews = c.state.value.items.map { it.preview as ImportPreview.Gpx }
        assertThat(previews.map { it.hasOsmAndExtensions }).containsExactly(false, true).inOrder()
    }

    @Test
    fun gpx_importedPointCountIgnoresDroppedAreas() = runTest {
        val closed = (listOf(0.0 to 0.0, 0.0 to 0.01, 0.01 to 0.01, 0.01 to 0.0, 0.0 to 0.0))
            .joinToString("") { (a, b) -> """<trkpt lat="${49.0 + a}" lon="${14.0 + b}"/>""" }
        val gpx = File(tmp.root, "area.gpx").apply {
            writeText("""<gpx version="1.1" creator="test" xmlns="http://www.topografix.com/GPX/1/1"><wpt lat="49.5" lon="14.5"/><trk><trkseg>$closed</trkseg></trk></gpx>""")
        }
        suspend fun message(areas: Boolean): String {
            val handler = GpxImportHandler(backend, ContextImportStrings(context))
            val staged = stage(gpx, "area.gpx", "application/gpx+xml")
            handler.preview(staged)
            return (handler.import(staged, ImportOptions(importMapAreas = areas, allowDuplicateMapLayer = true)) as ImportResult.Success).message
        }
        assertThat(message(true)).contains("6")
        assertThat(message(false)).contains(": 1,")
    }

    /**
     * Regression for the reported large-GPX crash: a multi-megabyte export must inspect, preview
     * and import through the whole hub, and the parsed preview layer must be released when the
     * import starts (it otherwise stayed in state on top of the re-parse and the BLOB bytes).
     */
    @Test
    fun gpx_largeTrackImportsEndToEndAndReleasesPreview() = runTest {
        val points = 60_000
        val gpx = File(tmp.root, "big-survey.gpx")
        gpx.outputStream().buffered().use { out ->
            out.write(("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<gpx version=\"1.1\" creator=\"test\" " +
                "xmlns=\"http://www.topografix.com/GPX/1/1\"><trk><name>Big survey</name><trkseg>").toByteArray())
            val row = "<trkpt lat=\"50.123456\" lon=\"14.654321\"><ele>250.5</ele><time>2026-06-21T17:31:14Z</time></trkpt>".toByteArray()
            repeat(points) { out.write(row) }
            out.write("</trkseg></trk></gpx>".toByteArray())
        }
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(gpx, "big-survey.gpx", "application/gpx+xml")))

        val item = controller.state.value.items.single()
        assertThat(item.status).isEqualTo(ImportItemStatus.Ready)
        val preview = item.preview as ImportPreview.Gpx
        assertThat(preview.pointCount).isEqualTo(points)
        // Preview state must not retain the point geometry itself.
        assertThat(preview.layer.tracks).isEmpty()

        controller.importAllReady()
        assertThat(controller.state.value.doneCount).isEqualTo(1)
        // The preview (whole parsed layer) is dropped while/after importing, not retained in state.
        assertThat(controller.state.value.items.single().preview).isNull()
        assertThat(backend.importedMapBytes.single().size).isEqualTo(gpx.length().toInt())
    }

    /** A prolog comment far beyond the sniff header must not defeat root detection or the parse. */
    @Test
    fun gpx_hugePrologCommentStillDetectsAndImports() = runTest {
        val gpx = File(tmp.root, "huge-prolog.gpx")
        gpx.outputStream().buffered().use { out ->
            out.write("<!--".toByteArray())
            val chunk = ByteArray(64 * 1024) { 'x'.code.toByte() }
            repeat(20 * 1024 * 1024 / chunk.size) { out.write(chunk) }
            out.write("--><gpx version=\"1.1\" creator=\"test\" xmlns=\"http://www.topografix.com/GPX/1/1\"><wpt lat=\"49\" lon=\"14\"/></gpx>".toByteArray())
        }
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(gpx, gpx.name, "application/gpx+xml")))

        val item = controller.state.value.items.single()
        assertThat(item.status).isEqualTo(ImportItemStatus.Ready)
        assertThat(item.preview).isInstanceOf(ImportPreview.Gpx::class.java)
        controller.importAllReady()
        assertThat(controller.state.value.doneCount).isEqualTo(1)
    }

    /**
     * Regression for the reported crash shape: a GPX larger than the 200 MiB cap arriving through
     * a ContentProvider must be rejected cleanly by the size cap — after surviving a multi-MiB
     * prolog comment during sniffing — without ever being parsed or materialised as a
     * document-sized allocation.
     */
    @Test
    fun gpx_oversizeProviderFileIsRejectedWithoutParsing() = runTest {
        val gpx = File(tmp.root, "oversize.gpx")
        var written = 0L
        gpx.outputStream().buffered(1 shl 20).use { out ->
            // A 4 MiB prolog comment first: sniffing must stream past it, not buffer it.
            val open = "<!--".toByteArray()
            val close = "-->".toByteArray()
            val chunk = ByteArray(64 * 1024) { 'x'.code.toByte() }
            val head = ("<gpx version=\"1.1\" creator=\"test\" " +
                "xmlns=\"http://www.topografix.com/GPX/1/1\"><trk><name>Big</name><trkseg>").toByteArray()
            val row = "<trkpt lat=\"50.123456\" lon=\"14.654321\"><ele>250.5</ele><time>2026-06-21T17:31:14Z</time></trkpt>".toByteArray()
            val tail = "</trkseg></trk></gpx>".toByteArray()
            val target = ImportSizeCaps.GPX_BYTES + 1024 * 1024 // cap + ~1 MiB

            out.write(open); written += open.size
            repeat((4 * 1024 * 1024) / chunk.size) { out.write(chunk); written += chunk.size }
            out.write(close); written += close.size
            out.write(head); written += head.size
            while (written + row.size + tail.size <= target) {
                out.write(row); written += row.size
            }
            out.write(tail); written += tail.size
        }
        assertThat(gpx.length()).isGreaterThan(ImportSizeCaps.GPX_BYTES)

        val uri = registerFile("oversize.gpx", gpx, "application/gpx+xml")
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectUris(context.contentResolver, listOf(IncomingImportUri(uri, "application/gpx+xml")))

        val failed = controller.state.value.items.single().status as ImportItemStatus.Failed
        assertThat(failed.errorCode).isEqualTo(ImportErrorCode.TOO_LARGE)
        assertThat(failed.reason).contains("200 MiB")
    }

    /**
     * The 200 MiB cap (binary: 200 * 1024 * 1024 = 209,715,200 bytes) is inclusive: a ContentProvider
     * GPX of exactly that size must be accepted, one byte more rejected with the localised limit
     * message — both without buffering the document (a 4 MiB comment pads the generated file).
     */
    @Test
    fun gpx_exactlyAtCapIsAcceptedAndOneByteAboveIsRejected_viaContentProvider() = runTest {
        assertThat(ImportSizeCaps.GPX_BYTES).isEqualTo(209_715_200L)

        val atCap = writeGpxOfSize("at-cap.gpx", ImportSizeCaps.GPX_BYTES)
        assertThat(atCap.length()).isEqualTo(ImportSizeCaps.GPX_BYTES)
        val okController = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        okController.inspectUris(
            context.contentResolver,
            listOf(IncomingImportUri(registerFile("at-cap.gpx", atCap, "application/gpx+xml"), "application/gpx+xml")),
        )
        val ok = okController.state.value.items.single()
        assertThat(ok.status).isEqualTo(ImportItemStatus.Ready)
        assertThat((ok.preview as ImportPreview.Gpx).pointCount).isEqualTo(1)
        ok.staged?.let { ingestion.cleanup(it) }
        atCap.delete()

        val over = writeGpxOfSize("over-cap.gpx", ImportSizeCaps.GPX_BYTES + 1)
        val overController = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        overController.inspectUris(
            context.contentResolver,
            listOf(IncomingImportUri(registerFile("over-cap.gpx", over, "application/gpx+xml"), "application/gpx+xml")),
        )
        val failed = overController.state.value.items.single().status as ImportItemStatus.Failed
        assertThat(failed.errorCode).isEqualTo(ImportErrorCode.TOO_LARGE)
        assertThat(failed.reason).contains("200 MiB")
    }

    private fun writeGpxOfSize(name: String, total: Long): File {
        val head = ("<gpx version=\"1.1\" creator=\"test\" xmlns=\"http://www.topografix.com/GPX/1/1\">" +
            "<wpt lat=\"49\" lon=\"14\"/><!--").toByteArray()
        val tail = "--></gpx>".toByteArray()
        val file = File(tmp.root, name)
        file.outputStream().buffered(1 shl 20).use { out ->
            out.write(head)
            var remaining = total - head.size - tail.size
            val chunk = ByteArray(1 shl 20) { 'x'.code.toByte() }
            while (remaining > 0) {
                val n = minOf(chunk.size.toLong(), remaining).toInt()
                out.write(chunk, 0, n)
                remaining -= n
            }
            out.write(tail)
        }
        return file
    }

    /**
     * The preview card must keep only counts/metadata: the point geometry of a large export would
     * otherwise stay in hub UI state (the GC-thrash/OOM precursor), while the import still stores
     * the original bytes verbatim.
     */
    @Test
    fun gpx_previewKeepsCountsNotGeometry_andImportStoresOriginalBytes() = runTest {
        val gpx = File(tmp.root, "mixed.gpx").apply {
            writeText(
                "<gpx version=\"1.1\" creator=\"test\" xmlns=\"http://www.topografix.com/GPX/1/1\">" +
                    "<metadata><name>Mixed</name><desc>Survey</desc></metadata>" +
                    "<wpt lat=\"49.0\" lon=\"14.0\"/><wpt lat=\"50.0\" lon=\"15.0\"/>" +
                    "<trk><name>Track</name><trkseg><trkpt lat=\"51.0\" lon=\"16.0\"/><trkpt lat=\"52.0\" lon=\"17.0\"/></trkseg></trk>" +
                    "</gpx>",
            )
        }
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(gpx, "mixed.gpx", "application/gpx+xml")))

        val preview = controller.state.value.items.single().preview as ImportPreview.Gpx
        assertThat(preview.pointCount).isEqualTo(4)
        assertThat(preview.trackCount).isEqualTo(1)
        assertThat(preview.routeCount).isEqualTo(0)
        assertThat(preview.areaCount).isEqualTo(0)
        assertThat(preview.segmentCount).isEqualTo(1)
        assertThat(preview.errorCount).isEqualTo(0)
        assertThat(preview.layer.waypoints).isEmpty()
        assertThat(preview.layer.tracks).isEmpty()
        assertThat(preview.layer.name).isEqualTo("Mixed")

        controller.importAllReady()
        assertThat(controller.state.value.doneCount).isEqualTo(1)
        assertThat(backend.importedMapBytes.single()).isEqualTo(gpx.readBytes())
    }

    /** Importing without a prior preview (direct handler use) must fall back to parsing. */
    @Test
    fun gpx_previewCountsPolygonsAndImportPassesTheAreaChoice() = runTest {
        val ring = "<trk><name>ring</name><trkseg>" + listOf("50,14", "50,14.001", "50.001,14.001", "50.001,14", "50,14").joinToString("") { val (a, b) = it.split(','); "<trkpt lat=\"$a\" lon=\"$b\"/>" } + "</trkseg></trk>"
        val adit = "<trk><name>adit</name><trkseg>" + listOf("50,14", "50,14.001", "50.001,14.001", "50.001,14").joinToString("") { val (a, b) = it.split(','); "<trkpt lat=\"$a\" lon=\"$b\"/>" } + "</trkseg></trk>"
        val gpx = File(tmp.root, "areas.gpx").apply {
            writeText("<gpx version=\"1.1\" creator=\"t\" xmlns=\"http://www.topografix.com/GPX/1/1\"><wpt lat=\"50\" lon=\"14\"/>$ring$adit</gpx>")
        }
        val session = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        session.inspectFiles(listOf(stage(gpx, "areas.gpx", "application/gpx+xml")))
        val item = session.state.value.items.single()
        val preview = item.preview as ImportPreview.Gpx
        assertThat(preview.polygonCount).isEqualTo(1)
        assertThat(preview.lineSegmentCount).isEqualTo(1)
        assertThat(item.options.importMapAreas).isTrue()
        session.updateOptions(item.id) { it.copy(importMapAreas = false) }
        session.importAllReady()
        assertThat(backend.importedMapAreas).containsExactly(false)
    }

    @Test
    fun gpx_aFileOfOnlyAreasCannotBeImportedWithAreasOff() = runTest {
        val ring = "<trk><name>ring</name><trkseg>" + listOf("50,14", "50,14.001", "50.001,14.001", "50.001,14", "50,14").joinToString("") { val (a, b) = it.split(','); "<trkpt lat=\"$a\" lon=\"$b\"/>" } + "</trkseg></trk>"
        val gpx = File(tmp.root, "ring.gpx").apply {
            writeText("<gpx version=\"1.1\" creator=\"t\" xmlns=\"http://www.topografix.com/GPX/1/1\">$ring</gpx>")
        }
        val session = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        session.inspectFiles(listOf(stage(gpx, "ring.gpx", "application/gpx+xml")))
        val item = session.state.value.items.single()
        assertThat(item.canImport).isTrue()
        session.updateOptions(item.id) { it.copy(importMapAreas = false) }
        assertThat(session.state.value.items.single().canImport).isFalse()
        assertThat(session.state.value.hasActionableItems).isFalse()
        // Direct use of the handler does not report a success with nothing in it either.
        val handler = GpxImportHandler(backend, ContextImportStrings(context))
        val staged = stage(gpx, "ring.gpx", "application/gpx+xml")
        handler.preview(staged)
        assertThat(handler.import(staged, ImportOptions(importMapAreas = false))).isInstanceOf(ImportResult.Failure::class.java)
    }

    @Test
    fun gpx_importWithoutPreviewFallsBackToParse() = runTest {
        val gpx = File(tmp.root, "direct.gpx").apply {
            writeText("<gpx version=\"1.1\" creator=\"test\" xmlns=\"http://www.topografix.com/GPX/1/1\"><wpt lat=\"49\" lon=\"14\"/></gpx>")
        }
        val handler = GpxImportHandler(backend, ContextImportStrings(context))
        val result = handler.import(stage(gpx, "direct.gpx", "application/gpx+xml"), ImportOptions())
        assertThat(result).isInstanceOf(ImportResult.Success::class.java)
        assertThat((result as ImportResult.Success).message).contains("Imported points: 1")
        assertThat(backend.importedMapBytes.single()).isEqualTo(gpx.readBytes())
    }

    /** A ContentProvider display name is untrusted: it is shown, but never used as a path. */
    @Test
    fun gpx_providerDisplayNameIsSanitizedForStaging() = runTest {
        val gpx = File(tmp.root, "real.gpx").apply {
            writeText("<gpx version=\"1.1\" creator=\"test\" xmlns=\"http://www.topografix.com/GPX/1/1\"><wpt lat=\"49\" lon=\"14\"/></gpx>")
        }
        val uri = registerFile("real.gpx", gpx, "application/gpx+xml", displayName = "../../evil.gpx")
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectUris(context.contentResolver, listOf(IncomingImportUri(uri, "application/gpx+xml")))

        val item = controller.state.value.items.single()
        assertThat(item.status).isEqualTo(ImportItemStatus.Ready)
        val staged = checkNotNull(item.staged)
        // The staged copy lives inside the staging directory under a name that cannot traverse.
        assertThat(staged.file.parentFile!!.parentFile).isEqualTo(stagingDir)
        assertThat(app.fieldtick.data.storage.FileStore.isSafeName(staged.file.name)).isTrue()
        assertThat(staged.file.name).doesNotContain("/")
        assertThat(staged.file.readBytes()).isEqualTo(gpx.readBytes())
    }

    /** A provider stream that never delivers data must fail the item, not spin forever. */
    @Test
    fun ingestion_zeroReadingStreamFailsInsteadOfSpinning() {
        val zeroStream = object : java.io.InputStream() {
            override fun read(): Int = 0
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = 0
        }
        var thrown: ImportException? = null
        try {
            ingestion.copyFromStream(zeroStream, "zero.bin")
        } catch (e: ImportException) {
            thrown = e
        }
        assertThat(thrown?.code).isEqualTo(ImportErrorCode.READ_FAILED)
    }

    /**
     * Regression for the unbounded pre-cap read: an oversize track must fail as TOO_LARGE based on
     * its staged size, without first materialising the file as a document-sized String.
     */
    @Test
    fun track_oversizeFileIsRejectedBySizeCap() = runTest {
        val big = File(tmp.root, "oversize.rctrk")
        val target = 33L * 1024 * 1024 // > the 32 MiB TSV cap
        big.outputStream().buffered().use { out ->
            out.write(("Track: Big\tRC-110-000123\t \tEC\n" +
                "Timestamp\tTime\tLatitude\tLongitude\tAccuracy\tDoseRate\tCountRate\tComment\n").toByteArray())
            val row = "134109538153470000\t2026-06-21 17:31:14\t50\t14.5\t3\t13.5\t11.2\t \n".toByteArray()
            val chunk = ByteArray(64 * 1024)
            for (i in chunk.indices) chunk[i] = row[i % row.size]
            var written = 0L
            while (written + chunk.size <= target) {
                out.write(chunk)
                written += chunk.size
            }
            out.write(chunk, 0, (target - written).toInt())
        }
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(big, "oversize.rctrk", "application/octet-stream")))

        val failed = controller.state.value.items.single().status as ImportItemStatus.Failed
        assertThat(failed.errorCode).isEqualTo(ImportErrorCode.TOO_LARGE)
    }

    /** An empty/truncated download is corrupt, not "unsupported". */
    @Test
    fun emptyFile_isReportedAsCorruptNotUnsupported() = runTest {
        val empty = File(tmp.root, "empty.bin").apply { writeBytes(ByteArray(0)) }
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(empty, "empty.bin", "application/octet-stream")))

        val failed = controller.state.value.items.single().status as ImportItemStatus.Failed
        assertThat(failed.errorCode).isEqualTo(ImportErrorCode.CORRUPT_FILE)
        assertThat(failed.reason).contains("empty")
    }

    @Test
    fun gpx_previewFailureRetainsMatchedFormat() = runTest {
        val empty = File(tmp.root, "empty.gpx").apply {
            writeText("<gpx version=\"1.1\" creator=\"test\" xmlns=\"http://www.topografix.com/GPX/1/1\"/>")
        }
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(empty, empty.name, "application/gpx+xml")))

        val item = controller.state.value.items.single()
        assertThat(item.kind).isEqualTo(ImportKind.GPX)
        assertThat(item.handlerId).isEqualTo("gpx.map-layer")
        val failed = item.status as ImportItemStatus.Failed
        assertThat(failed.errorCode).isEqualTo(ImportErrorCode.CORRUPT_FILE)
        assertThat(failed.reason).contains("no importable geographic items")
    }

    @Test
    fun outOfMemoryInPreviewIsIsolatedToItem() = runTest {
        val gpx = File(tmp.root, "memory.gpx").apply {
            writeText("<gpx version=\"1.1\" creator=\"test\" xmlns=\"http://www.topografix.com/GPX/1/1\"><wpt lat=\"49\" lon=\"14\"/></gpx>")
        }
        val oomRegistry = ImportRegistry(listOf(object : ImportHandler {
            override val id: String = "test.oom"
            override val kind: ImportKind = ImportKind.GPX
            override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence =
                if (sniff.looksLikeXml && sniff.xmlRootName == "gpx") ImportConfidence.EXACT else ImportConfidence.NONE
            override suspend fun preview(file: StagedImportFile): ImportPreview {
                throw OutOfMemoryError("simulated allocation failure")
            }
            override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult =
                ImportResult.Failure(kind, "not reached")
        }))
        val controller = ImportSessionController(ingestion, oomRegistry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(gpx, gpx.name, "application/gpx+xml")))

        val item = controller.state.value.items.single()
        assertThat(item.kind).isEqualTo(ImportKind.GPX)
        val failed = item.status as ImportItemStatus.Failed
        assertThat(failed.errorCode).isEqualTo(ImportErrorCode.OUT_OF_MEMORY)
        assertThat(failed.reason).contains("Not enough memory")
    }

    @Test
    fun gpx_malformedInputIsIsolatedAndOpenWithExtractsIt() = runTest {
        val valid = File(tmp.root, "valid.gpx").apply {
            writeText("""<gpx version="1.1" creator="test" xmlns="http://www.topografix.com/GPX/1/1"><wpt lat="49" lon="14"/></gpx>""")
        }
        val invalid = File(tmp.root, "invalid.gpx").apply { writeText("<gpx>") }
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(valid, "valid.gpx", "application/gpx+xml"), stage(invalid, "invalid.gpx", "application/xml")))
        assertThat(controller.state.value.readyCount).isEqualTo(1)
        assertThat(controller.state.value.failedCount).isEqualTo(1)

        val view = Intent(Intent.ACTION_VIEW).apply { setDataAndType(Uri.parse("content://$AUTHORITY/invalid.gpx"), "application/gpx+xml") }
        assertThat(IntentUriExtractor.extract(view).single().uri.lastPathSegment).isEqualTo("invalid.gpx")
    }

    // ---- Handler golden fixtures + invariants ---------------------------------------------------

    @Test
    fun backupZip_stagesWithoutAutoApply() = runTest {
        val zip = writeValidBackupZip()
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(zip, "FieldTick-backup.zip", "application/zip")))
        controller.importAllReady()

        val done = controller.state.value.items.single().status as ImportItemStatus.Done
        assertThat(done.result.requiresRestartConfirm).isTrue()
        assertThat(done.result.openTarget).isEqualTo(OpenTarget.BackupSettings)
        assertThat(backend.stagedBackups).hasSize(1)
        assertThat(backend.autoAppliedOrRestarted).isFalse()
    }

    @Test
    fun detectorSettings_previewAndSaveSnapshot() = runTest {
        val snap = DeviceSettingsSnapshot(
            identity = DetectorIdentity(
                driverId = "radiacode",
                vendor = "Scan-Electronics",
                model = "RC-110",
                serial = "RC-110-001234",
                firmware = emptyList(),
                storageKey = "RC-110-001234",
            ),
            takenAtWallMs = 1_735_000_000_000L,
            values = linkedMapOf(SettingKeys.DISPLAY_BRIGHTNESS to "5", SettingKeys.SOUND_ON to "true"),
        )
        val file = File(tmp.root, "rc.fieldtick-settings.json").apply { writeText(snap.toJson(includeSerial = true)) }
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(file, file.name, "application/json")))
        controller.updateOptions(controller.state.value.items.single().id) {
            it.copy(detectorSettingsAction = DetectorSettingsAction.SAVE_SNAPSHOT)
        }
        controller.importAllReady()

        val done = controller.state.value.items.single().status as ImportItemStatus.Done
        assertThat(done.result.kind).isEqualTo(ImportKind.DETECTOR_SETTINGS)
        assertThat(backend.savedSnapshots.single().name).endsWith(".fieldtick-settings.json")
    }

    @Test
    fun bgeigieLog_isSniffedByContent_importsWithChecksumAndGpsHandling() = runTest {
        fun rec(body: String) = app.fieldtick.export.BgeigieLogReader.withChecksum(body)
        val text = listOf(
            "# NEW LOG",
            "# format=1.2.6nano",
            rec("BNRDD,9001,2024-05-04T10:00:05Z,334,5,60,A,5005.0000,N,01425.0000,E,250.0,A,6,1.10"),
            rec("BNRDD,9001,2024-05-04T10:00:10Z,668,6,127,A,5005.0600,N,01425.0600,E,251.0,V,2,9.90"),
            rec("BNRDD,9001,2024-05-04T10:00:15Z,70,6,1199,A,5005.2400,N,01425.2400,E,253.0,A,7,1.00").dropLast(2) + "00",
        ).joinToString("\n") + "\n"
        // Neutral name and MIME: only the content identifies the format.
        val file = File(tmp.root, "GEIGIE.TXT").apply { writeText(text) }

        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(file, "GEIGIE.TXT", "application/octet-stream")))
        val item = controller.state.value.items.single()
        assertThat(item.status).isEqualTo(ImportItemStatus.Ready)
        val preview = item.preview as ImportPreview.Track
        assertThat(preview.pointCount).isEqualTo(2)
        assertThat(preview.skippedRows).isEqualTo(1) // bad checksum
        assertThat(preview.deviceModel).isEqualTo("bGeigie Nano")
        assertThat(preview.warning).isNotNull()

        controller.importAllReady()
        assertThat(backend.importedSessions).hasSize(1)
        assertThat(backend.importedSessions.single().deviceSerial).isEqualTo("9001")
        val samples = backend.importedSamples.single()
        assertThat(samples[0].doseRateMicroSvH).isWithin(1e-9).of(1.0)
        assertThat(samples[0].lat).isWithin(1e-9).of(50.0 + 5.0 / 60.0)
        assertThat(samples[1].lat).isNull() // GPS flag V
        assertThat(samples[1].doseRateMicroSvH).isWithin(1e-9).of(2.0)
    }

    @Test
    fun track_importsAndDeduplicatesByContentHash() = runTest {
        val tsv = """
            Track: Forest Walk	RC-110-001234	 	EC
            Timestamp	Time	Latitude	Longitude	Accuracy	DoseRate	CountRate	Comment
            134109522740000000	2025-12-23 08:31:14	49.12345	14.54321	5	18	14.2	 
            134109522760000000	2025-12-23 08:31:16	49.12348	14.54325	4	22	16.5	hot spot
        """.trimIndent() + "\n"
        val file = File(tmp.root, "walk.rctrk").apply { writeText(tsv) }

        val first = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        first.inspectFiles(listOf(stage(file, "walk.rctrk", "text/tab-separated-values")))
        first.importAllReady()
        assertThat(backend.importedSessions).hasSize(1)
        assertThat(backend.importedSessions.single().deviceSerial).isEqualTo("RC-110-001234")

        // Second import of identical content is flagged as duplicate and blocked by default.
        val second = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        second.inspectFiles(listOf(stage(file, "walk-copy.rctrk", "application/octet-stream")))
        val item = second.state.value.items.single()
        assertThat((item.preview as ImportPreview.Track).duplicateSessionId).isNotNull()
        assertThat(item.canImport).isFalse()

        // Explicit override allows importing anyway.
        second.updateOptions(item.id) { it.copy(allowDuplicateTrack = true) }
        second.importAllReady()
        assertThat(backend.importedSessions).hasSize(2)
    }

    @Test
    fun spectrum_importsRadiacodeXmlAndN42WithBackground() = runTest {
        val bg = ExportSpectrum(longArrayOf(1, 2, 3, 4), 0.0, 2.0, 0.0, 600.0, 595.0, 1000L, 601_000L, "RC-110-1", "RadiaCode-110", name = "BG")
        val fg = ExportSpectrum(longArrayOf(10, 50, 20, 5), 0.0, 2.0, 0.0, 300.0, 298.0, 700_000L, 1_000_000L, "RC-110-1", "RadiaCode-110", name = "Sample", background = bg)

        val rcFile = File(tmp.root, "rc.xml").apply { writeText(SpectrumXmlWriter.toString(fg)) }
        val n42File = File(tmp.root, "sample.n42").apply { writeText(N42Writer.toString(fg)) }

        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(rcFile, "rc.xml", "application/xml"), stage(n42File, "sample.n42", "application/xml")))
        controller.importAllReady()

        assertThat(backend.savedSpectra).hasSize(4) // 2 foreground + 2 background
        assertThat(backend.savedSpectra.count { it.isBackground }).isEqualTo(2)
    }

    @Test
    fun spectrum_importQualifiesEqualSerialsFromDifferentDrivers() = runTest {
        val rc = ExportSpectrum(
            longArrayOf(10, 20), 0.0, 2.0, 0.0, 300.0, 298.0, 700_000L, 1_000_000L,
            serial = "SC-1", model = "RadiaCode-110", name = "RadiaCode sample",
        )
        val sc = rc.copy(serial = "SC-1", model = "ScintiCore", name = "ScintiCore sample")
        val rcFile = File(tmp.root, "rc-same-serial.xml").apply { writeText(SpectrumXmlWriter.toString(rc)) }
        val scFile = File(tmp.root, "sc-same-serial.n42").apply { writeText(N42Writer.toString(sc)) }

        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(rcFile, rcFile.name, "application/xml"), stage(scFile, scFile.name, "application/xml")))
        controller.importAllReady()

        val saved = backend.savedSpectra
        assertThat(saved).hasSize(2)
        val rcSaved = saved.single { it.deviceDriver == "radiacode" }
        val scSaved = saved.single { it.deviceDriver == "scinticore" }
        assertThat(rcSaved.deviceSerial).isEqualTo("SC-1")
        assertThat(scSaved.deviceSerial).isEqualTo("SC-1")
        assertThat(rcSaved.deviceKey).isEqualTo("SC-1")
        assertThat(scSaved.deviceKey).isEqualTo("scinticore:SC-1")
        assertThat(rcSaved.deviceKey).isNotEqualTo(scSaved.deviceKey)
    }

    @Test
    fun image_attachesToNewFind_andStripsExif() = runTest {
        val png = File(tmp.root, "rock.png")
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        FileOutputStream(png).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(png, "rock.png", "image/png")))
        val item = controller.state.value.items.single()
        assertThat(item.preview).isInstanceOf(ImportPreview.Image::class.java)
        controller.updateOptions(item.id) { it.copy(newFindName = "Uraninite rock", stripImageExif = true) }
        controller.importAllReady()

        assertThat(backend.createdFinds).hasSize(1)
        assertThat(backend.createdFinds.single().name).isEqualTo("Uraninite rock")
    }

    @Test
    fun appSettings_diffsAndMergesSelectedSections() = runTest {
        val incoming = AppSettingsJson.encode(
            AppSettings(
                alarm = AppSettings().alarm.copy(doseRateWarning = 33.0),
                display = AppSettings().display.copy(gloveMode = true),
            ),
        )
        val file = File(tmp.root, "prefs.fieldtick-app-settings.json").apply { writeText(incoming) }
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(file, file.name, "application/json")))

        val item = controller.state.value.items.single()
        val preview = item.preview as ImportPreview.AppSettings
        assertThat(preview.diffs.size).isEqualTo(2)

        // Import only display, not alarm
        controller.updateOptions(item.id) { it.copy(selectedAppSettingsSections = setOf("display")) }
        controller.importAllReady()

        assertThat(backend.settings.display.gloveMode).isTrue()
        assertThat(backend.settings.alarm.doseRateWarning).isEqualTo(AppSettings().alarm.doseRateWarning)
    }

    @Test
    fun detectorConfig_invokesRegisteredPlugin() = runTest {
        var appliedDriver: String? = null
        configRegistry.register(
            object : DetectorConfigPlugin {
                override val driverId = "serial-line"
                override val displayName = "Serial text-line"
                override fun validate(config: CustomDetectorConfig) = DetectorConfigValidation(valid = true)
                override suspend fun apply(config: CustomDetectorConfig): Result<String> {
                    appliedDriver = config.driverId
                    return Result.success("Configured ${config.displayName}")
                }
            },
        )
        val env = CustomDetectorConfig(
            id = "diy",
            driverId = "serial-line",
            displayName = "DIY Geiger",
            configJson = buildJsonObject { put("baud", 9600) }.toString(),
            createdAt = 1_735_000_000_000L,
        )
        val file = File(tmp.root, "diy.fieldtick-detector.json").apply { writeText(env.toJson()) }
        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectFiles(listOf(stage(file, file.name, "application/json")))
        controller.importAllReady()

        assertThat(appliedDriver).isEqualTo("serial-line")
        assertThat(controller.state.value.items.single().status).isInstanceOf(ImportItemStatus.Done::class.java)
    }

    @Test
    fun detectorConfig_rejectsWhatTheSharedCodecRejects() = runTest {
        val bad = mapOf(
            "blank-name.fieldtick-detector.json" to """{"schema":"fieldtick.detector-config","version":1,"driverId":"serial-line","displayName":" ","config":{}}""",
            "newer.fieldtick-detector.json" to """{"schema":"fieldtick.detector-config","version":2,"driverId":"serial-line","displayName":"X","config":{}}""",
            "long.fieldtick-detector.json" to """{"schema":"fieldtick.detector-config","version":1,"driverId":"serial-line","displayName":"X","config":{"u":"${"u".repeat(3_000)}"}}""",
        )
        for ((name, text) in bad) {
            val file = File(tmp.root, name).apply { writeText(text) }
            val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
            controller.inspectFiles(listOf(stage(file, file.name, "application/json")))
            assertThat(controller.state.value.items.single().status).isInstanceOf(ImportItemStatus.Failed::class.java)
        }
    }

    @Test
    fun sendMultiple_isolatesPerItemErrors() = runTest {
        val validTrack = File(tmp.root, "ok.rctrk").apply {
            writeText("Track: Good\tRC-110-1\t \tEC\nTimestamp\tTime\tLatitude\tLongitude\tAccuracy\tDoseRate\tCountRate\tComment\n134109522740000000\t2025-12-23 08:31:14\t49.0\t14.0\t5\t10\t8\t \n")
        }
        val badXml = File(tmp.root, "bad.xml").apply { writeText("<!DOCTYPE x><ResultDataFile/>") }
        val unknown = File(tmp.root, "random.bin").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }

        val u1 = registerFile("ok.rctrk", validTrack, "text/plain")
        val u2 = registerFile("bad.xml", badXml, "application/xml")
        val u3 = registerFile("random.bin", unknown, "application/octet-stream")

        val controller = ImportSessionController(ingestion, registry, ContextImportStrings(context))
        controller.inspectUris(
            context.contentResolver,
            listOf(IncomingImportUri(u1), IncomingImportUri(u2), IncomingImportUri(u3)),
        )
        assertThat(controller.state.value.readyCount).isEqualTo(1)
        assertThat(controller.state.value.failedCount).isEqualTo(2)

        controller.importAllReady()
        assertThat(controller.state.value.doneCount).isEqualTo(1)
        assertThat(controller.state.value.failedCount).isEqualTo(2)
        assertThat(backend.importedSessions).hasSize(1)
    }

    // ---- helpers --------------------------------------------------------------------------------

    private fun stage(file: File, displayName: String, mime: String?): StagedImportFile =
        file.inputStream().use { ingestion.copyFromStream(it, displayName, mime) }

    private fun registerFile(name: String, file: File, mime: String): Uri =
        registerFile(name, file, mime, displayName = null)

    private fun registerFile(name: String, file: File, mime: String, displayName: String?): Uri {
        val uri = Uri.parse("content://$AUTHORITY/$name")
        TestFileProvider.files[name] = TestFileProvider.Entry(file, mime, displayName)
        return uri
    }

    private fun writeValidBackupZip(): File {
        val f = File(tmp.root, "backup.zip")
        val manifest = """{"format":1,"createdAt":1735000000000,"dbVersion":4,"sessions":2,"finds":1,"rockMeasurements":0,"spectra":1,"photos":0,"deviceSnapshots":0,"app":"FieldTick"}"""
        ZipOutputStream(FileOutputStream(f)).use { z ->
            z.putNextEntry(ZipEntry("manifest.json"))
            z.write(manifest.toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("database/fieldtick.db"))
            z.write("SQLite format 3\u0000".toByteArray())
            z.closeEntry()
        }
        return f
    }

    private class FakeImportBackend(
        private val photosDir: File,
        private val snapshotsDir: File,
    ) : ImportBackend {
        val stagedBackups = mutableListOf<File>()
        var autoAppliedOrRestarted = false
        val savedSnapshots = mutableListOf<File>()
        val importedSessions = mutableListOf<Session>()
        val importedSamples = mutableListOf<List<SamplePoint>>()
        val importedMapLayers = mutableListOf<CustomMapLayerRecord>()
        val importedMapAreas = mutableListOf<Boolean>()
        /** Bytes of the staged file handed to [importMapLayer], captured because staging is cleaned up. */
        val importedMapBytes = mutableListOf<ByteArray>()
        private val hashes = HashMap<String, Long>()
        private val mapHashes = HashMap<String, Long>()
        val savedSpectra = mutableListOf<SpectrumSnapshot>()
        val createdFinds = mutableListOf<Find>()
        var settings = AppSettings()

        override suspend fun stageBackupRestore(zip: File): BackupManifest {
            stagedBackups += zip
            return BackupManifest(1, 1_735_000_000_000L, 4, 2, 1, 0, 1, 0, 0)
        }

        override suspend fun saveDeviceSnapshotFile(fileName: String, content: String): File =
            File(snapshotsDir, fileName).apply { writeText(content) }.also { savedSnapshots += it }

        override suspend fun openDetectorRestorePreview(json: String, sourceLabel: String) = Unit
        override fun isDetectorConnectedForRestore(): Boolean = false
        override suspend fun findImportedSessionByHash(sha256: String): Long? = hashes[sha256]

        override suspend fun importSession(
            session: Session,
            samples: List<SamplePoint>,
            contentHash: String,
            sourceLabel: String,
            format: String,
        ): Long {
            val id = (importedSessions.size + 1).toLong()
            importedSessions += session.copy(id = id)
            importedSamples += samples
            hashes[contentHash] = id
            return id
        }

        override suspend fun findImportedMapLayerByHash(sha256: String): Long? = mapHashes[sha256]

        override suspend fun importMapLayer(layer: CustomMapLayerRecord, source: File, allowDuplicate: Boolean, importAreas: Boolean): Long {
            importedMapAreas += importAreas
            if (!allowDuplicate) mapHashes[layer.contentHash]?.let { return it }
            val id = (importedMapLayers.size + 1).toLong()
            importedMapBytes += source.readBytes()
            importedMapLayers += layer.copy(id = id)
            mapHashes[layer.contentHash] = id
            return id
        }

        override suspend fun saveSpectrum(snapshot: SpectrumSnapshot): Long {
            val id = (savedSpectra.size + 1).toLong()
            savedSpectra += snapshot.copy(id = id)
            return id
        }

        override suspend fun setOnlyBackgroundSpectrum(id: Long): Boolean = true
        override suspend fun currentSettings(): AppSettings = settings
        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings): AppSettings {
            settings = transform(settings)
            return settings
        }

        override suspend fun listFinds(): List<FindChoice> = createdFinds.map { FindChoice(it.id, it.name, it.wallMs, it.lat, it.lon) }
        override fun newPhotoFile(prefix: String, extension: String): File = File(photosDir, "${prefix}_${System.nanoTime()}.$extension")
        override suspend fun addPhotoToFind(findId: Long, photo: File): Boolean = createdFinds.any { it.id == findId }
        override suspend fun createFind(find: Find): Long {
            val id = (createdFinds.size + 1).toLong()
            createdFinds += find.copy(id = id)
            return id
        }
    }

    class TestFileProvider : ContentProvider() {
        data class Entry(val file: File, val mime: String, val displayName: String? = null)

        override fun onCreate(): Boolean = true
        override fun getType(uri: Uri): String? = files[uri.lastPathSegment]?.mime
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val entry = files[uri.lastPathSegment] ?: error("Missing test file: $uri")
            return ParcelFileDescriptor.open(entry.file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            val name = uri.lastPathSegment.orEmpty()
            val entry = files[name]
            val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            if (entry != null) cursor.addRow(arrayOf<Any?>(entry.displayName ?: name, entry.file.length()))
            return cursor
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        companion object {
            val files = HashMap<String, Entry>()
        }
    }

    companion object {
        const val AUTHORITY = "app.fieldtick.testprovider"
    }
}
