package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TripFormatTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sessionA = "11111111-1111-4111-8111-111111111111"
    private val sessionB = "22222222-2222-4222-8222-222222222222"
    private val findA = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val spec = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
    private val trip = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"

    private fun track(uuid: String, n: Int = 5, startMs: Long = 1_700_000_000_000L): TripTrack {
        val nan = Double.NaN
        return TripTrack(
            uuid = uuid, name = "Jáchymov \"dump\"", note = "line1\nline2", startMs = startMs, endMs = startMs + n * 1000L,
            deviceModel = "RadiaCode-110", deviceDriver = "radiacode",
            backgroundCps = 3.5, backgroundMicroSvH = 0.12, backgroundCapturedAtMs = startMs,
            maxDoseRate = 4.25, maxCps = 120.5, sessionDoseMicroSv = 1.5, distanceM = 812.5,
            wallMs = LongArray(n) { startMs + it * 1000L },
            cps = DoubleArray(n) { 10.0 + it },
            cpsErrPct = DoubleArray(n) { 5.5 },
            doseRateMicroSvH = DoubleArray(n) { 0.1 + it * 0.01 },
            doseRateErrPct = DoubleArray(n) { 7.25 },
            // The first sample has no fix: the track keeps it (a GPX could not).
            lat = DoubleArray(n) { if (it > 0) 50.3712345 + it * 1e-4 else nan },
            lon = DoubleArray(n) { if (it > 0) 12.8512345 + it * 1e-4 else nan },
            accuracyM = DoubleArray(n) { if (it > 0) 4.5 else nan },
            altitudeM = DoubleArray(n) { if (it > 0) 612.5 else nan },
        )
    }

    /** Doubles are written with a fixed number of decimals (documented precision), so compare with a tolerance. */
    private fun assertTrackEquals(expected: TripTrack, actual: TripTrack) {
        assertThat(actual.uuid).isEqualTo(expected.uuid)
        assertThat(actual.name).isEqualTo(expected.name)
        assertThat(actual.note).isEqualTo(expected.note)
        assertThat(actual.startMs).isEqualTo(expected.startMs)
        assertThat(actual.endMs).isEqualTo(expected.endMs)
        assertThat(actual.deviceModel).isEqualTo(expected.deviceModel)
        assertThat(actual.deviceDriver).isEqualTo(expected.deviceDriver)
        assertThat(actual.backgroundCps).isEqualTo(expected.backgroundCps)
        assertThat(actual.backgroundMicroSvH).isEqualTo(expected.backgroundMicroSvH)
        assertThat(actual.backgroundCapturedAtMs).isEqualTo(expected.backgroundCapturedAtMs)
        assertThat(actual.maxDoseRate).isEqualTo(expected.maxDoseRate)
        assertThat(actual.distanceM).isEqualTo(expected.distanceM)
        assertThat(actual.wallMs).isEqualTo(expected.wallMs)
        fun close(name: String, e: DoubleArray, a: DoubleArray) {
            assertThat(a.size).isEqualTo(e.size)
            for (i in e.indices) {
                if (e[i].isNaN()) assertThat(a[i].isNaN()).isTrue() else assertThat(a[i]).isWithin(1e-6).of(e[i])
            }
        }
        close("cps", expected.cps, actual.cps)
        close("cpsErr", expected.cpsErrPct, actual.cpsErrPct)
        close("dose", expected.doseRateMicroSvH, actual.doseRateMicroSvH)
        close("doseErr", expected.doseRateErrPct, actual.doseRateErrPct)
        close("lat", expected.lat, actual.lat)
        close("lon", expected.lon, actual.lon)
        close("acc", expected.accuracyM, actual.accuracyM)
        close("alt", expected.altitudeM, actual.altitudeM)
    }

    private fun find(uuid: String, session: String?, photos: List<String> = emptyList()) = TripFind(
        uuid = uuid, sessionUuid = session, name = "Rock <1> & \"2\"", note = "near the adit", wallMs = 1_700_000_002_000L,
        lat = 50.3714, lon = 12.8514, accuracyM = 5.0, doseRateMicroSvH = 2.5, cps = 80.0, ratio = 20.0,
        deviceModel = "RadiaCode-110", photos = photos, spectrumUuid = spec,
        rock = TripRock(score = 12.5, netCps = 70.0, contactMicroSvH = 2.1, ratio = 18.0, settled = true, isotopeHint = "U_SERIES", geometry = "SPECIMEN"),
    )

    private fun spectrum() = TripSpectrum(
        uuid = spec, findUuid = findA, sessionUuid = sessionA, name = "rock", startMs = 1_700_000_001_000L, endMs = 1_700_000_061_000L,
        realTimeS = 60.0, liveTimeS = 59.5, a0 = -1.5, a1 = 2.75, a2 = 0.000123, deviceModel = "RadiaCode-110",
        counts = LongArray(1024) { (it % 17).toLong() },
    )

    private fun jpegWithExif(): ByteArray {
        val b = ByteArrayOutputStream()
        fun seg(marker: Int, payload: ByteArray) {
            b.write(0xFF); b.write(marker)
            b.write((payload.size + 2) shr 8); b.write((payload.size + 2) and 0xFF)
            b.write(payload)
        }
        b.write(0xFF); b.write(0xD8)
        seg(0xE0, "JFIF\u0000\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0000\u0000".toByteArray(Charsets.ISO_8859_1))
        seg(0xE1, "Exif\u0000\u0000II*\u0000GPSLatitude 50.37 GPSLongitude 12.85 Example Phone".toByteArray(Charsets.ISO_8859_1))
        seg(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta/>".toByteArray(Charsets.ISO_8859_1))
        seg(0xFE, "made by someone".toByteArray())
        seg(0xDB, ByteArray(65) { 1 })
        seg(0xC0, byteArrayOf(8, 0, 20, 0, 30, 1, 1, 0x11, 0))        // 30 wide, 20 high
        seg(0xDA, byteArrayOf(1, 1, 0, 0, 0x3F, 0))
        b.write(byteArrayOf(1, 2, 3, 4, 5))                           // entropy data
        b.write(0xFF); b.write(0xD9)
        return b.toByteArray()
    }

    private fun content(
        tracks: List<TripTrack> = listOf(track(sessionA), track(sessionB, n = 3, startMs = 1_700_100_000_000L)),
        photos: List<TripPhoto> = emptyList(),
        finds: List<TripFind> = listOf(find(findA, sessionA, listOf(TripFormat.photoEntry(findA, 0)))),
        spectra: List<TripSpectrum> = listOf(spectrum()),
        rounded: Int = 0,
        voice: List<TripVoiceNote> = emptyList(),
    ) = TripContent(trip, "Krušné hory trip", "Honza", "1.2.3", 1_700_200_000_000L, rounded, tracks, finds, spectra, photos, voice)

    private fun write(c: TripContent): File {
        val f = tmp.newFile()
        f.outputStream().use { TripWriter.write(c, it) }
        return f
    }

    // ---- round trip -------------------------------------------------------------------------------------

    @Test fun spectraCarryTheCubicTermAndTheCalibrationProvenance() {
        val made = 1_700_000_000_000L
        val provenance = app.fieldtick.model.CalibrationProvenance(
            app.fieldtick.model.CalibrationSourceKind.IN_APP, "rec-1", 4, made, listOf(3.0, 1.4, 2.0e-5, 1.0e-8), stale = false,
        )
        val cubic = TripSpectrum(
            uuid = spec, findUuid = findA, sessionUuid = sessionA, name = "KC761", startMs = 1_700_000_001_000L, endMs = 1_700_000_061_000L,
            realTimeS = 60.0, a0 = 3.0, a1 = 1.4, a2 = 0.00002, deviceModel = "KC761", counts = LongArray(16) { it.toLong() },
            a3 = 0.00000001, calibration = provenance,
        )
        TripArchive.open(write(content(spectra = listOf(cubic)))).use { a ->
            val back = a.readSpectrum(TripFormat.spectrumEntry(spec))
            assertThat(back.a3).isEqualTo(0.00000001)
            assertThat(back.calibration).isEqualTo(provenance)
            assertThat(back).isEqualTo(cubic)
        }
        // A quadratic spectrum without provenance is written as before (three coefficients) and reads back unchanged.
        TripArchive.open(write(content())).use { a ->
            val back = a.readSpectrum(TripFormat.spectrumEntry(spec))
            assertThat(back.a3).isEqualTo(0.0)
            assertThat(back.calibration).isNull()
        }
    }

    @Test fun roundTripPreservesEverything() {
        val photo = jpegWithExif()
        val tracks = listOf(track(sessionA), track(sessionB, n = 3, startMs = 1_700_100_000_000L))
        val file = write(content(tracks = tracks, photos = listOf(TripPhoto(TripFormat.photoEntry(findA, 0)) { photo })))
        TripArchive.open(file).use { a ->
            assertThat(a.manifest.tripUuid).isEqualTo(trip)
            assertThat(a.manifest.title).isEqualTo("Krušné hory trip")
            assertThat(a.manifest.author).isEqualTo("Honza")
            assertThat(a.manifest.formatVersion).isEqualTo(1)
            assertThat(a.manifest.appVersion).isEqualTo("1.2.3")
            assertThat(a.manifest.sessionCount).isEqualTo(2)
            assertThat(a.manifest.photoCount).isEqualTo(1)
            assertThat(a.manifest.roundedToM).isEqualTo(0)
            assertThat(a.sessionEntries).containsExactly(TripFormat.sessionEntry(sessionA), TripFormat.sessionEntry(sessionB))
            tracks.forEach { t -> assertTrackEquals(t, a.readTrack(TripFormat.sessionEntry(t.uuid))) }
            val finds = a.readFinds()
            assertThat(finds).containsExactly(find(findA, sessionA, listOf(TripFormat.photoEntry(findA, 0))))
            assertThat(a.readSpectrum(TripFormat.spectrumEntry(spec))).isEqualTo(spectrum())
            assertThat(a.readPhoto(TripFormat.photoEntry(findA, 0))).isEqualTo(photo)
        }
    }

    @Test fun fileContainsNoDeviceIdentifiersOrAbsolutePaths() {
        val file = write(content())
        java.util.zip.ZipFile(file).use { z ->
            for (e in z.entries()) {
                val text = z.getInputStream(e).readBytes().toString(Charsets.UTF_8)
                assertThat(text).doesNotContain("serial")
                assertThat(text).doesNotContain("RC-110-")
                assertThat(text).doesNotContain("/data/")
            }
        }
    }

    @Test fun missingPhotoBytesAreDroppedFromFindReferences() {
        val file = write(content(photos = listOf(TripPhoto(TripFormat.photoEntry(findA, 0)) { null })))
        TripArchive.open(file).use { a ->
            assertThat(a.manifest.photoCount).isEqualTo(0)
            assertThat(a.readFinds().single().photos).isEmpty()
        }
    }

    @Test fun findWithoutPositionSurvives() {
        val f = find(findA, null).copy(lat = Double.NaN, lon = Double.NaN, accuracyM = null, spectrumUuid = null, rock = null)
        val file = write(content(finds = listOf(f), spectra = emptyList()))
        TripArchive.open(file).use { a ->
            val back = a.readFinds().single()
            assertThat(back.hasPosition).isFalse()
            assertThat(back.name).isEqualTo(f.name)
        }
    }

    // ---- voice notes ------------------------------------------------------------------------------------

    private fun m4a(n: Int = 600): ByteArray = ByteArray(n) { (it * 3).toByte() }.also {
        // size box + "ftypM4A " like the files MediaRecorder writes
        it[3] = 0x20; it[4] = 'f'.code.toByte(); it[5] = 't'.code.toByte(); it[6] = 'y'.code.toByte(); it[7] = 'p'.code.toByte()
    }

    private fun voiceRef(i: Int, label: String = "") = TripVoiceRef(TripFormat.voiceEntry(findA, i), label, 12_500, 1_700_000_003_000L)

    @Test fun voiceNotesRoundTripWithTheirTitlesAndDurations() {
        val refs = listOf(voiceRef(0, "By the adit"), voiceRef(1))
        val audio = listOf(TripVoiceNote(refs[0].entry) { m4a(600) }, TripVoiceNote(refs[1].entry) { m4a(900) })
        val file = write(content(finds = listOf(find(findA, sessionA).copy(voiceNotes = refs)), spectra = emptyList(), voice = audio))
        TripArchive.open(file).use { a ->
            assertThat(a.manifest.voiceNoteCount).isEqualTo(2)
            assertThat(a.voiceEntries).containsExactly(refs[0].entry, refs[1].entry)
            val find = a.readFinds().single()
            assertThat(find.voiceNotes).isEqualTo(refs)
            assertThat(a.readVoice(refs[0].entry)).isEqualTo(m4a(600))
            assertThat(a.readVoice(refs[1].entry)).hasLength(900)
        }
    }

    @Test fun voiceNotesWithoutUsableBytesAreDroppedFromTheFind() {
        val refs = listOf(voiceRef(0), voiceRef(1), voiceRef(2))
        val audio = listOf(
            TripVoiceNote(refs[0].entry) { null },
            TripVoiceNote(refs[1].entry) { ByteArray(200) },                                  // not an MP4 container
            TripVoiceNote(refs[2].entry) { ByteArray(TripFormat.MAX_VOICE_BYTES + 1).also { m4a(20).copyInto(it) } }, // too big
        )
        val file = write(content(finds = listOf(find(findA, sessionA).copy(voiceNotes = refs)), spectra = emptyList(), voice = audio))
        TripArchive.open(file).use { a ->
            assertThat(a.manifest.voiceNoteCount).isEqualTo(0)
            assertThat(a.voiceEntries).isEmpty()
            assertThat(a.readFinds().single().voiceNotes).isEmpty()
        }
    }

    @Test fun aFileWithoutVoiceNotesStaysTheSameFormat() {
        val file = write(content())
        TripArchive.open(file).use { a ->
            assertThat(a.manifest.formatVersion).isEqualTo(1)
            assertThat(a.voiceEntries).isEmpty()
            assertThat(a.readFinds().single().voiceNotes).isEmpty()
        }
        java.util.zip.ZipFile(file).use { z -> assertThat(z.entries().toList().map { it.name }.none { it.startsWith("voice/") }).isTrue() }
    }

    @Test fun roundingDropsVoiceNotesLikeWrittenNotes() {
        val f = find(findA, sessionA).copy(voiceNotes = listOf(voiceRef(0)))
        assertThat(TripPrivacy.round(f, 100).voiceNotes).isEmpty()
        assertThat(TripPrivacy.round(f.copy(lat = Double.NaN, lon = Double.NaN), 100).voiceNotes).isEmpty()
        assertThat(TripPrivacy.round(f, 0).voiceNotes).hasSize(1)
    }

    @Test fun voiceReferencesToMissingEntriesAreDropped() {
        val geo = """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":null,"properties":{"uuid":"$findA","timeMs":1700000002000,
            "voiceNotes":[{"entry":"voice/$findA-0.m4a","durationMs":5000,"createdMs":1700000003000},{"entry":"voice/gone.m4a","durationMs":1}]}}]}"""
        val f = zip("manifest.json" to manifestJson(), "finds.geojson" to geo.toByteArray(), "voice/$findA-0.m4a" to m4a())
        TripArchive.open(f).use { a ->
            assertThat(a.readFinds().single().voiceNotes.map { it.entry }).containsExactly("voice/$findA-0.m4a")
        }
    }

    @Test fun voiceEntryNamesAreWhitelistedAndOversizedOnesStopped() {
        val unsafe = assertThrows(TripException::class.java) { TripArchive.open(zip("manifest.json" to manifestJson(), "voice/../evil.m4a" to m4a())) }
        assertThat(unsafe.code).isEqualTo(TripError.UNSAFE_PATH)
        // A voice entry with a name outside the pattern is just an unknown entry: never read.
        TripArchive.open(zip("manifest.json" to manifestJson(), "voice/a b.m4a" to m4a(), "voice/ok-0.m4a" to m4a())).use { a ->
            assertThat(a.voiceEntries).containsExactly("voice/ok-0.m4a")
        }
        val big = zip("manifest.json" to manifestJson(), "voice/$findA-0.m4a" to ByteArray(TripFormat.MAX_VOICE_BYTES + 10))
        TripArchive.open(big).use { a ->
            val e = assertThrows(TripException::class.java) { a.readVoice("voice/$findA-0.m4a") }
            assertThat(e.code).isEqualTo(TripError.ZIP_BOMB)
        }
    }

    // ---- privacy -----------------------------------------------------------------------------------------

    @Test fun roundingSnapsPositionsAndDropsAltitudeAndNotes() {
        val t = track(sessionA)
        val r = TripPrivacy.round(t, 100)
        assertThat(r.lat[0].isNaN()).isTrue()
        for (i in 1 until t.sampleCount) {
            assertThat(r.altitudeM[i].isNaN()).isTrue()
            assertThat(r.accuracyM[i]).isEqualTo(100.0)
            // within ~one cell of the true position, never the true position itself
            assertThat(Math.abs(r.lat[i] - t.lat[i])).isLessThan(0.002)
            assertThat(r.lat[i]).isNotEqualTo(t.lat[i])
        }
        assertThat(r.note).isEmpty()
        val f = TripPrivacy.round(find(findA, sessionA), 100)
        assertThat(f.note).isEmpty()
        assertThat(f.lat).isNotEqualTo(50.3714)
        assertThat(f.accuracyM).isEqualTo(100.0)
        assertThat(TripPrivacy.round(t, 0)).isSameInstanceAs(t)
    }

    @Test fun nullIslandSamplesAreTreatedAsNoFixOnRoundingAndImport() {
        val t = track(sessionA)
        t.lat[2] = 0.0; t.lon[2] = 0.0
        val rounded = TripPrivacy.round(t, 100)
        assertThat(rounded.lat[2].isNaN()).isTrue()
        assertThat(rounded.lon[2].isNaN()).isTrue()
        assertThat(rounded.lat[3].isNaN()).isFalse()
        // A file written with a 0/0 sample reads back without a position for it.
        val file = write(content(tracks = listOf(t)))
        TripArchive.open(file).use { a ->
            val back = a.readTrack(TripFormat.sessionEntry(t.uuid))
            assertThat(back.lat[2].isNaN()).isTrue()
            assertThat(back.lon[2].isNaN()).isTrue()
            assertThat(back.lat[3].isNaN()).isFalse()
        }
    }

    @Test fun findAtNullIslandImportsWithoutPosition() {
        val f = find(findA, null).copy(lat = 0.0, lon = 0.0, spectrumUuid = null, rock = null)
        val file = write(content(finds = listOf(f), spectra = emptyList()))
        TripArchive.open(file).use { a -> assertThat(a.readFinds().single().hasPosition).isFalse() }
    }

    @Test fun roundedFileRecordsPrecisionInManifest() {
        val file = write(content(rounded = 100))
        TripArchive.open(file).use { assertThat(it.manifest.roundedToM).isEqualTo(100) }
    }

    @Test fun jpegStripRemovesExifXmpAndCommentsButKeepsImage() {
        val src = jpegWithExif()
        assertThat(TripJpeg.hasMetadata(src)).isTrue()
        val out = TripJpeg.stripMetadata(src)!!
        assertThat(TripJpeg.hasMetadata(out)).isFalse()
        assertThat(String(out, Charsets.ISO_8859_1)).doesNotContain("Pixel")
        assertThat(String(out, Charsets.ISO_8859_1)).doesNotContain("made by")
        assertThat(String(out, Charsets.ISO_8859_1)).contains("JFIF")
        assertThat(TripJpeg.inspect(out)).isEqualTo(TripJpeg.Info(30, 20))
        // entropy data and EOI intact
        assertThat(out.takeLast(7)).containsExactly(1.toByte(), 2.toByte(), 3.toByte(), 4.toByte(), 5.toByte(), 0xFF.toByte(), 0xD9.toByte()).inOrder()
    }

    @Test fun jpegStripRejectsNonJpegAndTruncated() {
        assertThat(TripJpeg.stripMetadata(byteArrayOf(1, 2, 3, 4, 5))).isNull()
        assertThat(TripJpeg.stripMetadata("<html>".toByteArray())).isNull()
        val j = jpegWithExif()
        assertThat(TripJpeg.stripMetadata(j.copyOf(12))).isNull()
        assertThat(TripJpeg.inspect(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))).isNull()
    }

    // ---- hostile files -----------------------------------------------------------------------------------

    private fun zip(vararg entries: Pair<String, ByteArray>): File {
        val f = tmp.newFile()
        ZipOutputStream(f.outputStream()).use { z ->
            for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
        }
        return f
    }

    private fun manifestJson(extra: String = "") =
        """{"format":"fieldtick.trip","formatVersion":1,"tripUuid":"$trip","createdAtMs":1700000000000$extra}""".toByteArray()

    @Test fun zipSlipEntryIsRejected() {
        for (bad in listOf("../evil.json", "sessions/../../evil.json", "/abs/evil", "a\\b", "C:/x", "sessions/./x.json")) {
            val e = assertThrows(TripException::class.java) { TripArchive.open(zip("manifest.json" to manifestJson(), bad to ByteArray(1))) }
            assertThat(e.code).isEqualTo(TripError.UNSAFE_PATH)
        }
    }

    @Test fun notATripIsRecognised() {
        assertThat(assertThrows(TripException::class.java) { TripArchive.open(tmp.newFile().also { it.writeText("hello") }) }.code)
            .isEqualTo(TripError.NOT_A_TRIP)
        assertThat(assertThrows(TripException::class.java) { TripArchive.open(zip("a.txt" to ByteArray(1))) }.code).isEqualTo(TripError.NOT_A_TRIP)
        val backup = zip("manifest.json" to """{"format":1,"dbVersion":6}""".toByteArray(), "database/fieldtick.db" to ByteArray(10))
        assertThat(assertThrows(TripException::class.java) { TripArchive.open(backup) }.code).isEqualTo(TripError.NOT_A_TRIP)
    }

    @Test fun newerFormatVersionIsRefused() {
        val f = zip("manifest.json" to """{"format":"fieldtick.trip","formatVersion":99,"tripUuid":"$trip"}""".toByteArray())
        assertThat(assertThrows(TripException::class.java) { TripArchive.open(f) }.code).isEqualTo(TripError.UNSUPPORTED_VERSION)
    }

    @Test fun badManifestJsonOrUuidIsRejected() {
        assertThat(assertThrows(TripException::class.java) { TripArchive.open(zip("manifest.json" to "{not json".toByteArray())) }.code)
            .isEqualTo(TripError.NOT_A_TRIP)
        val f = zip("manifest.json" to """{"format":"fieldtick.trip","formatVersion":1,"tripUuid":"../../x"}""".toByteArray())
        assertThat(assertThrows(TripException::class.java) { TripArchive.open(f) }.code).isEqualTo(TripError.CORRUPT)
    }

    @Test fun duplicateEntryNamesAreRejected() {
        val f = tmp.newFile()
        // java.util.zip refuses exact duplicates when writing, so the second entry differs by case only.
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("manifest.json")); z.write(manifestJson()); z.closeEntry()
            z.putNextEntry(ZipEntry("finds.geojson")); z.write("{}".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("FINDS.geojson")); z.write("{}".toByteArray()); z.closeEntry()
        }
        assertThat(assertThrows(TripException::class.java) { TripArchive.open(f) }.code).isEqualTo(TripError.CORRUPT)
    }

    @Test fun tooManyEntriesIsAZipBomb() {
        val f = tmp.newFile()
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("manifest.json")); z.write(manifestJson()); z.closeEntry()
            for (i in 0..TripFormat.MAX_ENTRIES) { z.putNextEntry(ZipEntry("x/$i")); z.closeEntry() }
        }
        assertThat(assertThrows(TripException::class.java) { TripArchive.open(f) }.code).isEqualTo(TripError.ZIP_BOMB)
    }

    @Test fun hugeEntryIsStoppedWhileDecompressing() {
        // 40 MiB of zeros compress to a few KiB: the bound must come from counting real bytes.
        val big = ByteArray(40 * 1024 * 1024)
        val f = zip("manifest.json" to manifestJson(), TripFormat.sessionEntry(sessionA) to big)
        assertThat(f.length()).isLessThan(200_000L)
        TripArchive.open(f).use { a ->
            val e = assertThrows(TripException::class.java) { a.readTrack(TripFormat.sessionEntry(sessionA)) }
            assertThat(e.code).isEqualTo(TripError.ZIP_BOMB)
        }
    }

    @Test fun oversizedManifestIsRejected() {
        val f = zip("manifest.json" to ByteArray(TripFormat.MAX_MANIFEST_BYTES + 1) { ' '.code.toByte() })
        assertThat(assertThrows(TripException::class.java) { TripArchive.open(f) }.code).isEqualTo(TripError.ZIP_BOMB)
    }

    @Test fun badJsonInASessionIsCorruptNotACrash() {
        val f = zip("manifest.json" to manifestJson(), TripFormat.sessionEntry(sessionA) to "{\"uuid\": ".toByteArray())
        TripArchive.open(f).use { a ->
            assertThat(assertThrows(TripException::class.java) { a.readTrack(TripFormat.sessionEntry(sessionA)) }.code).isEqualTo(TripError.CORRUPT)
        }
    }

    @Test fun mismatchedColumnLengthsAndBadValuesAreCorrupt() {
        fun session(samples: String) = """{"uuid":"$sessionA","startMs":1700000000000,"samples":$samples}""".toByteArray()
        for (s in listOf(
            """{"wallMs":[1700000000000,1700000001000],"cps":[1]}""",
            """{"wallMs":[-5]}""",
            """{"wallMs":["x"]}""",
            """{"wallMs":5}""",
        )) {
            val f = zip("manifest.json" to manifestJson(), TripFormat.sessionEntry(sessionA) to session(s))
            TripArchive.open(f).use { a ->
                assertThrows(TripException::class.java) { a.readTrack(TripFormat.sessionEntry(sessionA)) }
            }
        }
    }

    @Test fun outOfRangePositionsBecomeMissingNotGarbage() {
        val json = """{"uuid":"$sessionA","samples":{"wallMs":[1700000000000],"lat":[123.0],"lon":[12.0]}}""".toByteArray()
        val f = zip("manifest.json" to manifestJson(), TripFormat.sessionEntry(sessionA) to json)
        TripArchive.open(f).use { a ->
            val t = a.readTrack(TripFormat.sessionEntry(sessionA))
            assertThat(t.lat[0].isNaN()).isTrue()
            assertThat(t.lon[0].isNaN()).isTrue()
        }
    }

    @Test fun invalidSessionUuidIsRejectedSoNoOddKeysReachTheDatabase() {
        val json = """{"uuid":"'; DROP TABLE sessions;--","samples":{"wallMs":[1700000000000]}}""".toByteArray()
        val f = zip("manifest.json" to manifestJson(), "sessions/x.json" to json)
        TripArchive.open(f).use { a ->
            assertThat(assertThrows(TripException::class.java) { a.readTrack("sessions/x.json") }.code).isEqualTo(TripError.CORRUPT)
        }
    }

    @Test fun sessionEntryNameMustMatchItsUuid() {
        val json = """{"uuid":"$sessionB","samples":{"wallMs":[1700000000000]}}""".toByteArray()
        val f = zip("manifest.json" to manifestJson(), TripFormat.sessionEntry(sessionA) to json)
        TripArchive.open(f).use { a ->
            assertThat(assertThrows(TripException::class.java) { a.readTrack(TripFormat.sessionEntry(sessionA)) }.code).isEqualTo(TripError.CORRUPT)
        }
    }

    @Test fun controlCharactersAndLongTextAreCleaned() {
        val json = """{"format":"fieldtick.trip","formatVersion":1,"tripUuid":"$trip","author":"Ho\u0000n\u0007za ${"x".repeat(500)}"}""".toByteArray()
        TripArchive.open(zip("manifest.json" to json)).use { a ->
            assertThat(a.manifest.author).startsWith("Honza x")
            assertThat(a.manifest.author.length).isAtMost(80)
        }
    }

    @Test fun findsWithBadUuidAreSkippedAndUnknownPhotoReferencesDropped() {
        val geo = """{"type":"FeatureCollection","features":[
            {"type":"Feature","geometry":{"type":"Point","coordinates":[12.5,50.5]},"properties":{"uuid":"nope","timeMs":1700000000000}},
            {"type":"Feature","geometry":{"type":"Point","coordinates":[12.5,50.5]},"properties":{"uuid":"$findA","timeMs":1700000000000,"photos":["photos/ghost.jpg","../x.jpg"]}}
        ]}""".toByteArray()
        TripArchive.open(zip("manifest.json" to manifestJson(), "finds.geojson" to geo)).use { a ->
            val f = a.readFinds().single()
            assertThat(f.uuid).isEqualTo(findA)
            assertThat(f.photos).isEmpty()
        }
    }

    @Test fun unknownSafeEntriesAreIgnored() {
        val f = zip("manifest.json" to manifestJson(), "extra/readme.txt" to "hi".toByteArray())
        TripArchive.open(f).use { assertThat(it.sessionEntries).isEmpty() }
    }

    // ---- group outings: several members' tracks in one file -------------------------------------------------

    @Test fun memberSessionsWithAuthorsRoundTripAndAuthorIsOptional() {
        val own = track(sessionA)
        val jana = TripTrack(
            sessionB, "Jana", "", 1_700_000_000_000L, 1_700_000_003_000L, "", "radiacode", null, null, null, 1.0, 9.0, 0.0, 0.0,
            LongArray(3) { 1_700_000_000_000L + it * 1000L }, DoubleArray(3) { 5.0 }, DoubleArray(3), DoubleArray(3) { 0.2 }, DoubleArray(3),
            DoubleArray(3) { 50.0 + it * 1e-4 }, DoubleArray(3) { 12.0 }, DoubleArray(3) { 5.0 }, DoubleArray(3) { Double.NaN }, author = "Jana",
        )
        val friendFind = find(findA, sessionB).copy(author = "Jana", spectrumUuid = null, rock = null)
        val file = write(content(tracks = listOf(own, jana), finds = listOf(friendFind), spectra = emptyList()))
        TripArchive.open(file).use { a ->
            assertThat(a.sessionEntries).hasSize(2)
            assertThat(a.readTrack(TripFormat.sessionEntry(sessionA)).author).isEmpty()
            assertThat(a.readTrack(TripFormat.sessionEntry(sessionB)).author).isEqualTo("Jana")
            assertThat(a.readFinds().single().author).isEqualTo("Jana")
        }
        // No member ids or keys, only the display name.
        java.util.zip.ZipFile(file).use { z -> for (e in z.entries()) assertThat(z.getInputStream(e).readBytes().toString(Charsets.UTF_8)).doesNotContain("memberId") }
    }

    @Test fun unknownFieldsInSessionsAndFindsAreIgnoredByTheReader() {
        val session = """{"uuid":"$sessionA","author":"Jana","somethingNew":{"a":1},"samples":{"wallMs":[1700000000000],"lat":[50.1],"lon":[12.1]}}""".toByteArray()
        val geo = """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"Point","coordinates":[12.5,50.5]},"properties":{"uuid":"$findA","timeMs":1700000000000,"author":"Jana","future":[1,2]}}]}""".toByteArray()
        TripArchive.open(zip("manifest.json" to manifestJson(), "sessions/$sessionA.json" to session, "finds.geojson" to geo)).use { a ->
            assertThat(a.readTrack(TripFormat.sessionEntry(sessionA)).author).isEqualTo("Jana")
            assertThat(a.readFinds().single().uuid).isEqualTo(findA)
        }
    }

    // ---- saved areas (optional section) ---------------------------------------------------------------

    private fun square(name: String, lat: Double = 50.37, lon: Double = 12.85) = TripArea(
        name, listOf(TripPoint(lat, lon), TripPoint(lat, lon + 0.001), TripPoint(lat + 0.001, lon + 0.001), TripPoint(lat + 0.001, lon)),
        holes = listOf(listOf(TripPoint(lat + 0.0003, lon + 0.0003), TripPoint(lat + 0.0003, lon + 0.0006), TripPoint(lat + 0.0006, lon + 0.0006))),
    )

    @Test fun savedAreasRoundTripAndAreCountedInTheManifest() {
        val areas = listOf(square("Halda 2"), square("Kruh").copy(circle = true, holes = emptyList()))
        val file = write(content().let { c -> TripContent(c.tripUuid, c.title, c.author, c.appVersion, c.createdAtMs, 0, c.tracks, c.finds, areas = areas) })
        TripArchive.open(file).use { a ->
            assertThat(a.hasAreas).isTrue()
            assertThat(a.manifest.areaCount).isEqualTo(2)
            val read = a.readAreas()
            assertThat(read.map { it.name }).containsExactly("Halda 2", "Kruh").inOrder()
            assertThat(read[0].outer).hasSize(4)          // the closing point of the GeoJSON ring is not kept
            assertThat(read[0].holes).hasSize(1)
            assertThat(read[0].outer[2].lat).isWithin(1e-7).of(50.371)
            assertThat(read[1].circle).isTrue()
        }
    }

    @Test fun aFileWithoutAreasHasNoSectionAndOldReadersLoseNothing() {
        val file = write(content())
        TripArchive.open(file).use { a ->
            assertThat(a.hasAreas).isFalse()
            assertThat(a.manifest.areaCount).isEqualTo(0)
            assertThat(a.readAreas()).isEmpty()
        }
        java.util.zip.ZipFile(file).use { z -> assertThat(z.getEntry("areas.geojson")).isNull() }
    }

    @Test fun anArchiveWithAreasStillOpensForReadersThatIgnoreTheEntry() {
        // The same archive minus knowledge of the section: the manifest, sessions and finds are unaffected by it.
        val c = content()
        val file = write(TripContent(c.tripUuid, c.title, c.author, c.appVersion, c.createdAtMs, 0, c.tracks, c.finds, areas = listOf(square("A"))))
        TripArchive.open(file).use { a ->
            assertThat(a.sessionEntries).hasSize(2)
            assertThat(a.readFinds()).hasSize(1)
        }
    }

    @Test fun damagedAreasAreSkippedOneByOne() {
        val good = """{"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[12.0,50.0],[12.1,50.0],[12.1,50.1],[12.0,50.0]]]},"properties":{"name":"ok"}}"""
        val twoPoints = """{"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[12.0,50.0],[12.1,50.0]]]},"properties":{}}"""
        val outOfRange = """{"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[912.0,50.0],[12.1,50.0],[12.1,50.1]]]},"properties":{}}"""
        val point = """{"type":"Feature","geometry":{"type":"Point","coordinates":[12.0,50.0]},"properties":{}}"""
        val areas = """{"type":"FeatureCollection","features":[$twoPoints,$good,$outOfRange,$point]}""".toByteArray()
        TripArchive.open(zip("manifest.json" to manifestJson(), "areas.geojson" to areas)).use { a ->
            assertThat(a.readAreas().map { it.name }).containsExactly("ok")
        }
    }

    @Test fun roundingSnapsAreaCornersAndDropsAreasThatCollapse() {
        val wide = TripArea("w", listOf(TripPoint(50.0, 12.0), TripPoint(50.0, 12.05), TripPoint(50.05, 12.05), TripPoint(50.05, 12.0)))
        val snapped = TripPrivacy.round(wide, 100)!!
        assertThat(snapped.outer).hasSize(4)
        assertThat(snapped.circle).isFalse()
        // A 20 m area snapped to a 100 m grid collapses to fewer than three distinct corners: it is not shared.
        val tiny = TripArea("t", listOf(TripPoint(50.37, 12.85), TripPoint(50.37, 12.8501), TripPoint(50.3701, 12.8501), TripPoint(50.3701, 12.85)))
        assertThat(TripPrivacy.round(tiny, 100)).isNull()
        assertThat(TripPrivacy.round(tiny, 0)).isEqualTo(tiny)
    }
}
