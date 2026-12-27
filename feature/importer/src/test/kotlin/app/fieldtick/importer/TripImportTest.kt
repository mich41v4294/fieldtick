package app.fieldtick.importer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.ExistingUuids
import app.fieldtick.data.TripFindData
import app.fieldtick.data.TripImportOutcome
import app.fieldtick.data.TripSessionData
import app.fieldtick.data.TripSpectrumData
import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.data.db.CustomMapLayerRecord
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.FindWithRock
import app.fieldtick.data.db.RockMeasurement
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.db.VoiceNote
import app.fieldtick.export.TripContent
import app.fieldtick.export.TripFind
import app.fieldtick.export.TripFormat
import app.fieldtick.export.TripJpeg
import app.fieldtick.export.TripPhoto
import app.fieldtick.export.TripTrack
import app.fieldtick.export.TripVoiceNote
import app.fieldtick.export.TripWriter
import app.fieldtick.importer.handlers.TripImportHandler
import app.fieldtick.importer.trip.TripBuildOptions
import app.fieldtick.importer.trip.TripBuilder
import app.fieldtick.importer.trip.TripSource
import app.fieldtick.importer.trip.TripVoiceSource
import app.fieldtick.model.AppSettings
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class TripImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var strings: ContextImportStrings
    private lateinit var backend: TripFakeBackend
    private lateinit var handler: TripImportHandler

    private val trip = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    private val s1 = "11111111-1111-4111-8111-111111111111"
    private val f1 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val f2 = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
    private val sp = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
    private val t0 = 1_700_000_000_000L

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        strings = ContextImportStrings(context)
        backend = TripFakeBackend(tmp.newFolder("photos"))
        handler = TripImportHandler(backend, strings)
    }

    // ---- fixtures ---------------------------------------------------------------------------------------

    private fun jpeg(withExif: Boolean = true, w: Int = 30, h: Int = 20): ByteArray {
        val b = ByteArrayOutputStream()
        fun seg(marker: Int, payload: ByteArray) {
            b.write(0xFF); b.write(marker)
            b.write((payload.size + 2) shr 8); b.write((payload.size + 2) and 0xFF)
            b.write(payload)
        }
        b.write(0xFF); b.write(0xD8)
        seg(0xE0, "JFIF\u0000\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0000\u0000".toByteArray(Charsets.ISO_8859_1))
        if (withExif) {
            seg(0xE1, "Exif\u0000\u0000II*\u0000GPSLatitude 50.37 Example Phone".toByteArray(Charsets.ISO_8859_1))
            seg(0xFE, "comment".toByteArray())
        }
        seg(0xC0, byteArrayOf(8, (h shr 8).toByte(), h.toByte(), (w shr 8).toByte(), w.toByte(), 1, 1, 0x11, 0))
        seg(0xDA, byteArrayOf(1, 1, 0, 0, 0x3F, 0))
        b.write(byteArrayOf(1, 2, 3))
        b.write(0xFF); b.write(0xD9)
        return b.toByteArray()
    }

    private fun session(uuid: String = s1, serial: String = "RC-110-000042", note: String = "walk note") = Session(
        id = 7, uuid = uuid, startWallMs = t0, endWallMs = t0 + 4000, deviceSerial = serial, deviceModel = "RC-110", name = "Jáchymov",
        note = note, backgroundCps = 3.0, backgroundMicroSvH = 0.1, backgroundCapturedAt = t0, maxDoseRate = 3.0, maxCps = 90.0,
        sessionDoseMicroSv = 1.0, distanceM = 100.0, sampleCount = 5, isPrivate = false, deviceDriver = "radiacode", deviceKey = serial,
    )

    private fun samples() = (0 until 5).map { i ->
        SamplePoint(
            sessionId = 7, wallMs = t0 + i * 1000L, elapsedMs = i * 1000L, cps = 10.0 + i, cpsErrPct = 5.0, doseRateMicroSvH = 0.25 + i * 0.5,
            doseRateErrPct = 6.0, lat = if (i == 0) null else 50.0 + i * 1e-4, lon = if (i == 0) null else 12.0 + i * 1e-4,
            accuracyM = if (i == 0) null else 4f, altitudeM = if (i == 0) null else 610.0,
        )
    }

    private fun find(uuid: String, photos: List<String> = emptyList(), isPrivate: Boolean = true, spectrumId: Long? = null) = FindWithRock(
        Find(
            id = 3, uuid = uuid, sessionId = 7, wallMs = t0 + 2000, lat = 50.0002, lon = 12.0002, accuracyM = 4f, name = "Rock", note = "secret adit",
            photoPaths = photos, peakDoseRate = 2.5, peakCps = 80.0, ratio = 25.0, isPrivate = isPrivate, spectrumId = spectrumId,
        ),
        null,
    )

    private fun spectrum(isBackground: Boolean = false) = SpectrumSnapshot(
        id = 9, uuid = sp, startWallMs = t0, endWallMs = t0 + 60_000, realTimeS = 60.0, a0 = 1.0, a1 = 2.0, a2 = 0.0,
        counts = longArrayOf(5, 6, 7, 8), deviceSerial = "RC-110-000042", deviceModel = "RC-110", name = "bg?", isBackground = isBackground,
    )

    private fun build(options: TripBuildOptions, sources: List<TripSource>, photos: app.fieldtick.importer.trip.TripPhotoSource? = null) =
        TripBuilder.build(sources, options, photos)

    private fun opts(rounded: Int = 0, photos: Boolean = false, spectra: Boolean = true, voice: Boolean = false) = TripBuildOptions(
        title = "Krušné hory", author = "Honza", includePhotos = photos, includeSpectra = spectra, includeVoiceNotes = voice, roundMeters = rounded,
        appVersion = "1.0", createdAtMs = t0 + 10_000,
    )

    private fun write(content: TripContent, name: String = "trip.fieldtick"): StagedImportFile {
        val dir = tmp.newFolder()
        val f = File(dir, name)
        f.outputStream().use { TripWriter.write(content, it) }
        return staged(f)
    }

    private fun staged(f: File) = StagedImportFile("id-${f.name}", f, f.name, TripFormat.MIME, f.length(), "00")

    private fun zip(vararg entries: Pair<String, ByteArray>): StagedImportFile {
        val f = File(tmp.newFolder(), "hostile.fieldtick")
        ZipOutputStream(f.outputStream()).use { z -> for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return staged(f)
    }

    private fun manifest() = """{"format":"fieldtick.trip","formatVersion":1,"tripUuid":"$trip","createdAtMs":$t0}""".toByteArray()

    private suspend fun import(f: StagedImportFile, o: ImportOptions = ImportOptions()): ImportResult = handler.import(f, o)

    // ---- builder (export side) -------------------------------------------------------------------------

    @Test fun builderNeverCopiesASerialAndKeepsOnlyThePublicModel() {
        val c = build(opts(), listOf(TripSource(session(), samples(), listOf(find(f1)))))
        assertThat(c.tracks.single().deviceModel).isEqualTo("RadiaCode-110")
        val file = write(c)
        java.util.zip.ZipFile(file.file).use { z ->
            for (e in z.entries()) {
                val text = z.getInputStream(e).readBytes().toString(Charsets.UTF_8)
                assertThat(text).doesNotContain("000042")
                assertThat(text).doesNotContain("RC-110-")
            }
        }
        // a model string that is really the serial is dropped as well
        assertThat(TripBuilder.publicModel("RC-110-000042", "RC-110-000042")).isEmpty()
    }

    @Test fun tripUuidIsStableForTheSameSessionsAndDifferentOtherwise() {
        assertThat(TripBuilder.tripUuid(listOf("b", "a"))).isEqualTo(TripBuilder.tripUuid(listOf("a", "b")))
        assertThat(TripBuilder.tripUuid(listOf("a"))).isNotEqualTo(TripBuilder.tripUuid(listOf("a", "b")))
    }

    private fun area(name: String, lat: Double = 50.0, lon: Double = 12.0) = app.fieldtick.export.TripArea(
        name, listOf(app.fieldtick.export.TripPoint(lat, lon), app.fieldtick.export.TripPoint(lat, lon + 0.001), app.fieldtick.export.TripPoint(lat + 0.001, lon + 0.001), app.fieldtick.export.TripPoint(lat + 0.001, lon)),
    )

    @Test fun onlyAreasTheSharedSessionsWereWalkedInAreIncluded() {
        // The samples lie at about 50.0001..50.0004 / 12.0001..12.0004 (four fixes, so the area needs at least five to count: use a longer walk).
        val walk = (0 until 30).map { i -> samples().first().copy(rowId = 0, wallMs = t0 + i * 1000L, elapsedMs = i * 1000L, lat = 50.0004, lon = 12.0004) }
        val src = TripSource(session(), walk, emptyList())
        val used = TripBuilder.areasUsedBy(listOf(area("Halda 2"), area("Elsewhere", 49.0, 13.0)), listOf(src))
        assertThat(used.map { it.name }).containsExactly("Halda 2")
        // Too few fixes inside an area is just a path past it.
        assertThat(TripBuilder.areasUsedBy(listOf(area("Halda 2")), listOf(TripSource(session(), samples(), emptyList())))).isEmpty()
    }

    @Test fun areasTravelInTheFileAndAreRoundedLikeEverythingElse() {
        val walk = (0 until 30).map { i -> samples().first().copy(rowId = 0, wallMs = t0 + i * 1000L, lat = 50.0004, lon = 12.0004) }
        val src = TripSource(session(), walk, emptyList())
        val wide = app.fieldtick.export.TripArea("Wide", listOf(app.fieldtick.export.TripPoint(49.99, 11.99), app.fieldtick.export.TripPoint(49.99, 12.01), app.fieldtick.export.TripPoint(50.01, 12.01), app.fieldtick.export.TripPoint(50.01, 11.99)))
        val exact = TripBuilder.build(listOf(src), opts(), areas = listOf(wide))
        assertThat(exact.areas.single().outer[0].lat).isEqualTo(49.99)
        val rounded = TripBuilder.build(listOf(src), opts(rounded = 100), areas = listOf(wide))
        assertThat(rounded.areas.single().outer[0].lat).isNotEqualTo(49.99)
    }

    @Test fun importAddsTheSharedAreasWhenAsked() = runTest {
        val c = build(opts(), listOf(TripSource(session(), samples(), listOf(find(f1))))).let { c ->
            TripContent(c.tripUuid, c.title, c.author, c.appVersion, c.createdAtMs, c.roundedToM, c.tracks, c.finds, c.spectra, areas = listOf(area("Halda 2")))
        }
        val preview = handler.preview(write(c)) as ImportPreview.Trip
        assertThat(preview.areaCount).isEqualTo(1)
        val result = import(write(c))
        assertThat(result).isInstanceOf(ImportResult.Success::class.java)
        assertThat(backend.areaImports.map { it.first }).containsExactly("Halda 2")
        // Declined: nothing added.
        backend.areaImports.clear()
        import(write(c), ImportOptions(tripIncludeAreas = false))
        assertThat(backend.areaImports).isEmpty()
    }

    @Test fun aFailureAfterTheRecordsWereStoredKeepsThePhotosTheyPointTo() = runTest {
        // The areas step runs after the finds were committed. Deleting every copied photo on its failure (or on a cancel
        // there) left the stored finds pointing at missing files, and a re-import skips those finds: the photos were lost.
        val content = TripContent(
            trip, "t", "", "1", t0, 0, listOf(trackOf()),
            listOf(TripFind(f1, s1, "Rock", "", t0, 50.0, 12.0, photos = listOf(TripFormat.photoEntry(f1, 0)))),
            emptyList(), listOf(TripPhoto(TripFormat.photoEntry(f1, 0)) { jpeg(withExif = false) }),
            areas = listOf(area("Halda 2")),
        )
        backend.areasFailure = IllegalStateException("database closed")
        val r = import(write(content), ImportOptions(tripIncludePhotos = true))
        assertThat(r).isNotInstanceOf(ImportResult.Success::class.java)
        val name = backend.imported.single().finds.single().find.photoPaths.single()
        assertThat(File(backend.photosDir, name).exists()).isTrue()
    }

    @Test fun aTripFromAnOlderVersionHasNoAreasAndImportsAsBefore() = runTest {
        val c = build(opts(), listOf(TripSource(session(), samples(), listOf(find(f1)))))
        val preview = handler.preview(write(c)) as ImportPreview.Trip
        assertThat(preview.areaCount).isEqualTo(0)
        import(write(c))
        assertThat(backend.areaImports).isEmpty()
    }

    @Test fun privateFindsAreIncludedAndPhotosAreOptIn() {
        val src = TripSource(session(), samples(), listOf(find(f1, photos = listOf("p1.jpg"), isPrivate = true)))
        val off = build(opts(photos = false), listOf(src), { jpeg() })
        assertThat(off.finds.single().photos).isEmpty()
        assertThat(off.photos).isEmpty()
        val on = build(opts(photos = true), listOf(src), { jpeg() })
        assertThat(on.finds.single().photos).containsExactly(TripFormat.photoEntry(f1, 0))
        assertThat(on.photos).hasSize(1)
    }

    @Test fun backgroundSpectraAreNeverExportedAndSpectraAreOptional() {
        val finds = listOf(find(f1, spectrumId = 9))
        val withBg = build(opts(), listOf(TripSource(session(), samples(), finds, mapOf(9L to spectrum(isBackground = true)))))
        assertThat(withBg.spectra).isEmpty()
        assertThat(withBg.finds.single().spectrumUuid).isNull()
        val ok = build(opts(), listOf(TripSource(session(), samples(), finds, mapOf(9L to spectrum()))))
        assertThat(ok.spectra.single().uuid).isEqualTo(sp)
        assertThat(ok.finds.single().spectrumUuid).isEqualTo(sp)
        val off = build(opts(spectra = false), listOf(TripSource(session(), samples(), finds, mapOf(9L to spectrum()))))
        assertThat(off.spectra).isEmpty()
        assertThat(off.finds.single().spectrumUuid).isNull()
    }

    @Test fun roundedExportSnapsEverythingAndDropsNotes() {
        val c = build(opts(rounded = 100), listOf(TripSource(session(), samples(), listOf(find(f1)))))
        val t = c.tracks.single()
        assertThat(t.note).isEmpty()
        assertThat(t.altitudeM.all { it.isNaN() }).isTrue()
        assertThat(t.lat[1]).isNotEqualTo(50.0001)
        assertThat(c.finds.single().note).isEmpty()
        assertThat(c.finds.single().lat).isNotEqualTo(50.0002)
        assertThat(c.roundedToM).isEqualTo(100)
        val noted = spectrum().copy(note = "under the adit")
        val withSpec = build(opts(rounded = 100), listOf(TripSource(session(), samples(), listOf(find(f1, spectrumId = 9)), mapOf(9L to noted))))
        assertThat(withSpec.spectra.single().note).isEmpty()
        val exact = build(opts(), listOf(TripSource(session(), samples(), listOf(find(f1, spectrumId = 9)), mapOf(9L to noted))))
        assertThat(exact.spectra.single().note).isEqualTo("under the adit")
    }

    // ---- round trip export -> import ------------------------------------------------------------------

    @Test fun roundTripExportThenMergeRestoresTheData() = runTest {
        val photo = jpeg()
        val c = build(
            opts(photos = true),
            listOf(TripSource(session(), samples(), listOf(find(f1, photos = listOf("p1.jpg"), spectrumId = 9)), mapOf(9L to spectrum()))),
            { photo },
        )
        val file = write(c)
        val r = import(file)
        assertThat(r).isInstanceOf(ImportResult.Success::class.java)
        val bundle = backend.imported.single()
        assertThat(bundle.tripUuid).isEqualTo(c.tripUuid)
        val s = bundle.sessions.single()
        assertThat(s.session.uuid).isEqualTo(s1)
        assertThat(s.session.name).isEqualTo("Jáchymov")
        assertThat(s.session.note).isEqualTo("walk note")
        assertThat(s.session.startWallMs).isEqualTo(t0)
        assertThat(s.session.endWallMs).isEqualTo(t0 + 4000)
        assertThat(s.session.backgroundMicroSvH).isEqualTo(0.1)
        assertThat(s.session.deviceModel).isEqualTo("RadiaCode-110")
        // imported rows are private, carry the origin, and hold no device identity
        assertThat(s.session.isPrivate).isTrue()
        assertThat(s.session.deviceSerial).isEmpty()
        assertThat(s.session.deviceKey).isEqualTo("shared:${c.tripUuid}")
        assertThat(s.session.originTripUuid).isEqualTo(c.tripUuid)
        assertThat(s.session.originLabel).isEqualTo("Krušné hory · Honza")
        // samples, including the one without a fix
        assertThat(s.samples).hasSize(5)
        assertThat(s.samples[0].lat).isNull()
        assertThat(s.samples[2].lat).isWithin(1e-7).of(50.0002)
        assertThat(s.samples[2].cps).isWithin(1e-6).of(12.0)
        assertThat(s.samples[3].doseRateMicroSvH).isWithin(1e-6).of(1.75)
        assertThat(s.samples[2].elapsedMs).isEqualTo(2000)
        val f = bundle.finds.single()
        assertThat(f.find.uuid).isEqualTo(f1)
        assertThat(f.sessionUuid).isEqualTo(s1)
        assertThat(f.find.name).isEqualTo("Rock")
        assertThat(f.find.note).isEqualTo("secret adit")
        assertThat(f.find.peakDoseRate).isWithin(1e-6).of(2.5)
        assertThat(f.find.isPrivate).isTrue()
        assertThat(f.find.originLabel).isEqualTo("Krušné hory · Honza")
        assertThat(f.spectrumUuid).isEqualTo(sp)
        val spec = bundle.spectra.single().spectrum
        assertThat(spec.uuid).isEqualTo(sp)
        assertThat(spec.counts).isEqualTo(longArrayOf(5, 6, 7, 8))
        assertThat(spec.isBackground).isFalse()
        assertThat(spec.deviceSerial).isEmpty()
        // photo copied into the photo store
        assertThat(f.find.photoPaths).hasSize(1)
        assertThat(File(backend.photosDir, f.find.photoPaths.single()).exists()).isTrue()
    }

    @Test fun importedPhotosLoseExifEvenIfTheSenderLeftItIn() = runTest {
        val dirty = jpeg(withExif = true)
        assertThat(TripJpeg.hasMetadata(dirty)).isTrue()
        val content = TripContent(
            trip, "t", "", "1", t0, 0, listOf(trackOf()), listOf(TripFind(f1, s1, "Rock", "", t0, 50.0, 12.0, photos = listOf(TripFormat.photoEntry(f1, 0)))),
            emptyList(), listOf(TripPhoto(TripFormat.photoEntry(f1, 0)) { dirty }),
        )
        import(write(content))
        val name = backend.imported.single().finds.single().find.photoPaths.single()
        val stored = File(backend.photosDir, name).readBytes()
        assertThat(TripJpeg.hasMetadata(stored)).isFalse()
        assertThat(String(stored, Charsets.ISO_8859_1)).doesNotContain("Pixel")
        assertThat(TripJpeg.inspect(stored)).isEqualTo(TripJpeg.Info(30, 20))
    }

    @Test fun nonJpegAndGiantPhotosAreSkippedNotStored() = runTest {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
        val giant = jpeg(w = 30_000, h = 30_000)
        val content = TripContent(
            trip, "t", "", "1", t0, 0, listOf(trackOf()),
            listOf(TripFind(f1, s1, "Rock", "", t0, 50.0, 12.0, photos = listOf(TripFormat.photoEntry(f1, 0), TripFormat.photoEntry(f1, 1)))),
            emptyList(), listOf(TripPhoto(TripFormat.photoEntry(f1, 0)) { png }, TripPhoto(TripFormat.photoEntry(f1, 1)) { giant }),
        )
        val r = import(write(content))
        assertThat(r).isInstanceOf(ImportResult.Success::class.java)
        assertThat(backend.imported.single().finds.single().find.photoPaths).isEmpty()
        assertThat(backend.photosDir.listFiles().orEmpty()).isEmpty()
    }

    @Test fun photosCanBeLeftOutOnImport() = runTest {
        val content = TripContent(
            trip, "t", "", "1", t0, 0, listOf(trackOf()),
            listOf(TripFind(f1, s1, "Rock", "", t0, 50.0, 12.0, photos = listOf(TripFormat.photoEntry(f1, 0)))),
            emptyList(), listOf(TripPhoto(TripFormat.photoEntry(f1, 0)) { jpeg(false) }),
        )
        import(write(content), ImportOptions(tripIncludePhotos = false))
        assertThat(backend.imported.single().finds.single().find.photoPaths).isEmpty()
        assertThat(backend.photosDir.listFiles().orEmpty()).isEmpty()
    }

    // ---- voice notes ------------------------------------------------------------------------------------

    private fun m4a(n: Int = 500): ByteArray = ByteArray(n) { it.toByte() }.also {
        it[4] = 'f'.code.toByte(); it[5] = 't'.code.toByte(); it[6] = 'y'.code.toByte(); it[7] = 'p'.code.toByte()
    }

    private fun voiceNote(id: Long, name: String, label: String = "") = VoiceNote(id = id, findId = 3, fileName = name, durationMs = 8_000, createdAtWallMs = t0 + 3_000, label = label)

    private fun voiceSource() = TripSource(
        session(), samples(), listOf(find(f1)), voiceNotes = mapOf(3L to listOf(voiceNote(1, "a.m4a", "By the adit"), voiceNote(2, "b.m4a"))),
    )

    @Test fun voiceNotesAreOptInAndNeverLeaveInARoundedExport() {
        val bytes = TripVoiceSource { m4a() }
        val off = TripBuilder.build(listOf(voiceSource()), opts(), voice = bytes)
        assertThat(off.voiceNotes).isEmpty()
        assertThat(off.finds.single().voiceNotes).isEmpty()
        val on = TripBuilder.build(listOf(voiceSource()), opts(voice = true), voice = bytes)
        assertThat(on.voiceNotes.map { it.entryName }).containsExactly(TripFormat.voiceEntry(f1, 0), TripFormat.voiceEntry(f1, 1)).inOrder()
        assertThat(on.finds.single().voiceNotes.map { it.label }).containsExactly("By the adit", "").inOrder()
        assertThat(on.finds.single().voiceNotes.first().durationMs).isEqualTo(8_000)
        // "About 100 m" shares widely: a spoken note could name the spot, so none goes out even when asked for.
        val rounded = TripBuilder.build(listOf(voiceSource()), opts(rounded = 100, voice = true), voice = bytes)
        assertThat(rounded.voiceNotes).isEmpty()
        assertThat(rounded.finds.single().voiceNotes).isEmpty()
    }

    @Test fun voiceNotesRoundTripIntoTheVoiceStore() = runTest {
        val c = TripBuilder.build(listOf(voiceSource()), opts(voice = true), voice = TripVoiceSource { m4a(it.length * 100) })
        val r = import(write(c))
        assertThat(r).isInstanceOf(ImportResult.Success::class.java)
        val notes = backend.imported.single().finds.single().voiceNotes
        assertThat(notes.map { it.label }).containsExactly("By the adit", "").inOrder()
        assertThat(notes.map { it.durationMs }).containsExactly(8_000L, 8_000L)
        assertThat(notes.all { it.createdAtWallMs == t0 + 3_000 }).isTrue()
        assertThat(File(backend.voiceDir, notes[0].fileName).readBytes()).isEqualTo(m4a("a.m4a".length * 100))
        assertThat(backend.voiceDir.listFiles().orEmpty()).hasLength(2)
    }

    @Test fun voiceNotesCanBeLeftOutOnImport() = runTest {
        val c = TripBuilder.build(listOf(voiceSource()), opts(voice = true), voice = TripVoiceSource { m4a() })
        import(write(c), ImportOptions(tripIncludeVoiceNotes = false))
        assertThat(backend.imported.single().finds.single().voiceNotes).isEmpty()
        assertThat(backend.voiceDir.listFiles().orEmpty()).isEmpty()
    }

    @Test fun previewCountsVoiceNotes() = runTest {
        val c = TripBuilder.build(listOf(voiceSource()), opts(voice = true), voice = TripVoiceSource { m4a() })
        val p = handler.preview(write(c)) as ImportPreview.Trip
        assertThat(p.voiceNoteCount).isEqualTo(2)
    }

    @Test fun nonAudioVoiceEntriesAreNotStored() = runTest {
        val entry = TripFormat.voiceEntry(f1, 0)
        val bad = zip(
            "manifest.json" to manifest(),
            "finds.geojson" to """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":null,"properties":{"uuid":"$f1","timeMs":$t0,
                "voiceNotes":[{"entry":"$entry","durationMs":1000,"createdMs":$t0}]}}]}""".toByteArray(),
            entry to "#!/bin/sh\necho this is a script and not audio, however long it is".toByteArray(),
        )
        import(bad)
        assertThat(backend.imported.single().finds.single().voiceNotes).isEmpty()
        assertThat(backend.voiceDir.listFiles().orEmpty()).isEmpty()
    }

    // ---- dedupe ---------------------------------------------------------------------------------------

    @Test fun knownUuidsAreNotImportedAgainAndAreReportedInThePreview() = runTest {
        val c = build(opts(), listOf(TripSource(session(), samples(), listOf(find(f1), find(f2)))))
        val file = write(c)
        val fresh = handler.preview(file) as ImportPreview.Trip
        assertThat(fresh.newSessionCount).isEqualTo(1)
        assertThat(fresh.newFindCount).isEqualTo(2)
        backend.known = ExistingUuids(setOf(s1), setOf(f1), emptySet())
        val p = handler.preview(file) as ImportPreview.Trip
        assertThat(p.sessionCount).isEqualTo(1)
        assertThat(p.newSessionCount).isEqualTo(0)
        assertThat(p.newFindCount).isEqualTo(1)
        assertThat(p.warning).isNull()
        import(file)
        val b = backend.imported.single()
        assertThat(b.sessions.single().samples).isEmpty()
        assertThat(b.finds.map { it.find.uuid }).containsExactly(f2)
    }

    @Test fun everythingKnownGivesAnInformationalResultNotAnError() = runTest {
        val file = write(build(opts(), listOf(TripSource(session(), samples(), listOf(find(f1))))))
        backend.known = ExistingUuids(setOf(s1), setOf(f1), emptySet())
        assertThat((handler.preview(file) as ImportPreview.Trip).warning).isNotNull()
        backend.outcome = TripImportOutcome(0, 1, 0, 1, 0, 0, 5L, null, emptySet())
        val r = import(file) as ImportResult.Success
        assertThat(r.openTarget).isEqualTo(OpenTarget.Session(5L))
    }

    // ---- preview metadata -------------------------------------------------------------------------------

    @Test fun previewShowsAuthorCountsDatesAndRounding() = runTest {
        val c = build(opts(rounded = 100, photos = true), listOf(TripSource(session(), samples(), listOf(find(f1, photos = listOf("a.jpg")))), TripSource(session(uuid = "22222222-2222-4222-8222-222222222222"), samples(), emptyList())), { jpeg() })
        val p = handler.preview(write(c)) as ImportPreview.Trip
        assertThat(p.tripTitle).isEqualTo("Krušné hory")
        assertThat(p.author).isEqualTo("Honza")
        assertThat(p.sessionCount).isEqualTo(2)
        assertThat(p.findCount).isEqualTo(1)
        assertThat(p.photoCount).isEqualTo(1)
        assertThat(p.roundedToM).isEqualTo(100)
        assertThat(p.startMs).isEqualTo(t0)
        assertThat(p.endMs).isEqualTo(t0 + 4000)
        assertThat(p.createdAtMs).isEqualTo(t0 + 10_000)
    }

    // ---- layer only -------------------------------------------------------------------------------------

    @Test fun viewOnlyModeAddsOneGpxLayerAndNoRecords() = runTest {
        val file = write(build(opts(), listOf(TripSource(session(), samples(), listOf(find(f1))))))
        val r = import(file, ImportOptions(tripMode = TripImportMode.LAYER_ONLY)) as ImportResult.Success
        assertThat(r.openTarget).isEqualTo(OpenTarget.Map)
        assertThat(backend.imported).isEmpty()
        val layer = backend.layers.single()
        assertThat(layer.contentHash).isEqualTo("fieldtick-trip:${TripBuilder.tripUuid(listOf(s1))}")
        assertThat(layer.sourceLabel).startsWith("fieldtick-trip:")
        assertThat(layer.name).isEqualTo("Krušné hory · Honza")
        val gpx = backend.layerBytes.single().toString(Charsets.UTF_8)
        assertThat(gpx).contains("<trkpt")
        assertThat(gpx).contains("<wpt")
        // a second import of the same trip is recognised
        val again = import(file, ImportOptions(tripMode = TripImportMode.LAYER_ONLY)) as ImportResult.Success
        assertThat(backend.layers).hasSize(1)
        assertThat(again.title).isEqualTo(strings.get(R.string.imp_msg_trip_known_title))
    }

    // ---- hostile files ----------------------------------------------------------------------------------

    @Test fun registryPicksTheTripHandlerForATripAndNotTheBackupHandler() = runTest {
        val registry = createDefaultImportRegistry(backend, strings)
        val file = write(build(opts(), listOf(TripSource(session(), samples(), emptyList()))))
        assertThat(registry.resolve(file).handler.kind).isEqualTo(ImportKind.TRIP)
    }

    @Test fun backupZipIsNotTreatedAsATrip() = runTest {
        val backup = zip("manifest.json" to """{"format":1,"dbVersion":6,"app":"FieldTick"}""".toByteArray(), "database/fieldtick.db" to ByteArray(8))
        val sniff = ContentSniffer.inspect(backup.file, strings)
        assertThat(handler.detect(backup, sniff)).isEqualTo(ImportConfidence.NONE)
    }

    @Test fun zipSlipIsRejectedAtSniffTimeAsASecurityViolation() = runTest {
        val registry = createDefaultImportRegistry(backend, strings)
        for (bad in listOf("../../evil.json", "/etc/passwd", "sessions/../../x.json")) {
            val e = assertThrows(ImportException::class.java) {
                kotlinx.coroutines.runBlocking { registry.resolve(zip("manifest.json" to manifest(), bad to ByteArray(1))) }
            }
            assertThat(e.code).isEqualTo(ImportErrorCode.UNSAFE_ZIP_PATH)
        }
    }

    @Test fun hugeSessionEntryIsStoppedAsAZipBombAtImport() = runTest {
        val bomb = zip("manifest.json" to manifest(), TripFormat.sessionEntry(s1) to ByteArray(40 * 1024 * 1024))
        val r = import(bomb)
        assertThat(r).isInstanceOf(ImportResult.Failure::class.java)
        assertThat((r as ImportResult.Failure).securityViolation).isTrue()
        assertThat(backend.imported).isEmpty()
    }

    @Test fun badJsonIsAFailureNotACrashAndNothingIsImported() = runTest {
        val f = zip("manifest.json" to manifest(), TripFormat.sessionEntry(s1) to "{\"uuid\":".toByteArray())
        val r = import(f)
        assertThat(r).isInstanceOf(ImportResult.Failure::class.java)
        assertThat((r as ImportResult.Failure).securityViolation).isFalse()
        assertThat(backend.imported).isEmpty()
        val ex = assertThrows(ImportException::class.java) { kotlinx.coroutines.runBlocking { handler.preview(zip("manifest.json" to "{nope".toByteArray())) } }
        assertThat(ex.code).isEqualTo(ImportErrorCode.UNSUPPORTED_FORMAT)
    }

    @Test fun newerFormatVersionGivesAnActionableMessage() = runTest {
        val f = zip("manifest.json" to """{"format":"fieldtick.trip","formatVersion":42,"tripUuid":"$trip"}""".toByteArray())
        val sniff = ContentSniffer.inspect(f.file, strings)
        assertThat(handler.detect(f, sniff)).isEqualTo(ImportConfidence.EXACT)
        val ex = assertThrows(ImportException::class.java) { kotlinx.coroutines.runBlocking { handler.preview(f) } }
        assertThat(ex.message).isEqualTo(strings.get(R.string.imp_msg_trip_err_version))
    }

    @Test fun emptyTripIsReportedNotImported() = runTest {
        val f = zip("manifest.json" to manifest())
        val p = handler.preview(f) as ImportPreview.Trip
        assertThat(p.warning).isEqualTo(strings.get(R.string.imp_msg_trip_empty))
        assertThat(import(f)).isInstanceOf(ImportResult.Failure::class.java)
    }

    @Test fun tripCapIsBinaryUnitsAndConsistentWithTheFormat() {
        assertThat(ImportSizeCaps.TRIP_BYTES).isEqualTo(256L * 1024 * 1024)
        assertThat(ImportSizeCaps.TRIP_BYTES).isEqualTo(TripFormat.MAX_FILE_BYTES)
        assertThat(ImportSizeCaps.TRIP_UNCOMPRESSED_BYTES).isEqualTo(TripFormat.MAX_UNCOMPRESSED_BYTES)
        assertThat(ImportSizeCaps.capFor(ImportKind.TRIP)).isEqualTo(ImportSizeCaps.TRIP_BYTES)
    }

    private fun trackOf(uuid: String = s1): TripTrack {
        val n = 2
        return TripTrack(
            uuid, "w", "", t0, t0 + 1000, "RadiaCode-110", "radiacode", wallMs = longArrayOf(t0, t0 + 1000),
            cps = DoubleArray(n) { 1.0 }, cpsErrPct = DoubleArray(n), doseRateMicroSvH = DoubleArray(n) { 0.1 }, doseRateErrPct = DoubleArray(n),
            lat = doubleArrayOf(50.0, 50.0001), lon = doubleArrayOf(12.0, 12.0001), accuracyM = DoubleArray(n) { Double.NaN }, altitudeM = DoubleArray(n) { Double.NaN },
        )
    }
}

/** Records what the handler hands to the backend; implements only what the trip handler needs. */
internal class TripFakeBackend(val photosDir: File, val voiceDir: File = File(photosDir.parentFile, "voice").also { it.mkdirs() }) : ImportBackend {
    class Imported(val tripUuid: String, val sessions: List<TripSessionData>, val finds: List<TripFindData>, val spectra: List<TripSpectrumData>)

    val imported = mutableListOf<Imported>()
    val layers = mutableListOf<CustomMapLayerRecord>()
    val layerBytes = mutableListOf<ByteArray>()
    var known = ExistingUuids(emptySet(), emptySet(), emptySet())
    var outcome: TripImportOutcome? = null

    override suspend fun existingTripUuids(sessionUuids: Collection<String>, findUuids: Collection<String>, spectrumUuids: Collection<String>) =
        ExistingUuids(sessionUuids.filter { it in known.sessions }.toSet(), findUuids.filter { it in known.finds }.toSet(), spectrumUuids.filter { it in known.spectra }.toSet())

    override suspend fun importTrip(tripUuid: String, sessions: List<TripSessionData>, finds: List<TripFindData>, spectra: List<TripSpectrumData>): TripImportOutcome {
        imported += Imported(tripUuid, sessions, finds, spectra)
        return outcome ?: TripImportOutcome(
            sessions.size, 0, finds.size, 0, spectra.size, 0, sessions.firstOrNull()?.let { 1L }, finds.firstOrNull()?.let { 2L },
            finds.flatMap { it.find.photoPaths }.toSet(),
            finds.flatMap { f -> f.voiceNotes.map { it.fileName } }.toSet(),
        )
    }

    val areaImports = mutableListOf<Pair<String, app.fieldtick.model.coverage.GeoPolygon>>()
    /** Thrown by [importSharedAreas] (after the records were committed by [importTrip]). */
    var areasFailure: Throwable? = null
    override suspend fun importSharedAreas(areas: List<Pair<String, app.fieldtick.model.coverage.GeoPolygon>>, label: String): Int {
        areasFailure?.let { throw it }
        areaImports += areas
        return areas.size
    }

    override suspend fun findImportedMapLayerByHash(sha256: String): Long? = layers.indexOfFirst { it.contentHash == sha256 }.takeIf { it >= 0 }?.toLong()

    override suspend fun importMapLayer(layer: CustomMapLayerRecord, source: File, allowDuplicate: Boolean, importAreas: Boolean): Long {
        layers += layer
        layerBytes += source.readBytes()
        return layers.size.toLong()
    }

    override fun newPhotoFile(prefix: String, extension: String): File = File(photosDir, "${prefix}_${System.nanoTime()}.$extension")
    override fun newVoiceNoteFile(): File = File(voiceDir, "note_${System.nanoTime()}.m4a")

    override suspend fun stageBackupRestore(zip: File): BackupManifest = error("unused")
    override suspend fun saveDeviceSnapshotFile(fileName: String, content: String): File = error("unused")
    override suspend fun openDetectorRestorePreview(json: String, sourceLabel: String) = error("unused")
    override fun isDetectorConnectedForRestore(): Boolean = false
    override suspend fun findImportedSessionByHash(sha256: String): Long? = null
    override suspend fun importSession(session: Session, samples: List<SamplePoint>, contentHash: String, sourceLabel: String, format: String): Long = error("unused")
    override suspend fun saveSpectrum(snapshot: SpectrumSnapshot): Long = error("unused")
    override suspend fun setOnlyBackgroundSpectrum(id: Long): Boolean = error("unused")
    override suspend fun currentSettings(): AppSettings = AppSettings()
    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings): AppSettings = error("unused")
    override suspend fun listFinds(): List<FindChoice> = emptyList()
    override suspend fun addPhotoToFind(findId: Long, photo: File): Boolean = error("unused")
    override suspend fun createFind(find: Find): Long = error("unused")
}
