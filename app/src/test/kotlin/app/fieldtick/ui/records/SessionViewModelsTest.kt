package app.fieldtick.ui.records

import app.fieldtick.sessions.track.SessionTrack
import app.fieldtick.model.FindVisibility
import app.fieldtick.R
import app.fieldtick.data.db.EventKinds
import app.fieldtick.model.SamplePoint
import app.fieldtick.data.db.SessionEvent
import app.fieldtick.export.BgeigieLogReader
import app.fieldtick.export.CoordinateBlur
import app.fieldtick.export.CsvWriter
import app.fieldtick.export.RcTrackReader
import app.fieldtick.export.TripArchive
import app.fieldtick.export.TripFormat
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.profile.ElevationSource
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.SessionExportFormat
import app.fieldtick.sessions.model.TimelineKind
import app.fieldtick.sessions.model.TripShareOptions
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.json.JSONObject
import org.junit.Test
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class SessionViewModelsTest : RecordsTestBase() {

    private fun TestScope.detail(id: Long) = SessionDetailViewModel(id, store, files, app, dispatchers, ZoneOffset.UTC, clock = { T0 + 100_000 })

    private fun seed(withGps: Boolean = true): Long {
        val sid = store.addSession(session(), walk(withGps = withGps))
        val fid = store.addFind(find(sid))
        store.events.value = listOf(
            SessionEvent(id = 1, sessionId = sid, wallMs = T0 + 25_000, kind = EventKinds.ALARM, level = AlarmLevel.NOTICE, payload = """{"message":"×10","findId":$fid}"""),
            SessionEvent(id = 2, sessionId = sid, wallMs = T0 + 40_000, kind = EventKinds.DISCONNECTED),
        )
        return sid
    }

    @Test fun sessionsListMapsSummariesAndDisplay() = test {
        val sid = seed()
        store.settingsFlow.value = store.settingsFlow.value.let { it.copy(sharing = it.sharing.copy(blurMeters = 500)) }
        val vm = track(SessionsViewModel(store, files, app, dispatchers, ZoneOffset.UTC)).also { track(it, it.state) }
        advanceUntilIdle()
        val s = vm.state.value
        assertThat(s.loading).isFalse()
        val item = s.items.single()
        assertThat(item.id).isEqualTo(sid)
        assertThat(item.deviceModel).isEqualTo("RC-110")
        assertThat(item.findCount).isEqualTo(1)
        assertThat(item.eventCount).isEqualTo(2)
        assertThat(item.level).isAtLeast(AlarmLevel.NOTICE)
        assertThat(s.display.defaultBlurMeters).isEqualTo(500)

        vm.onRename(sid, "  Jáchymov  ", " n ")
        vm.onSetPrivate(sid, false)
        advanceUntilIdle()
        assertThat(store.sessions.value[sid]!!.name).isEqualTo("Jáchymov")
        assertThat(store.sessions.value[sid]!!.isPrivate).isFalse()
    }

    @Test fun sessionsListDeleteRefusesActiveAndExportsFromSheet() = test {
        val sid = seed()
        val vm = track(SessionsViewModel(store, files, app, dispatchers, ZoneOffset.UTC)).also { track(it, it.state) }
        store.activeSessionId = sid
        vm.onDelete(sid, deleteFinds = false)
        advanceUntilIdle()
        assertThat(store.sessions.value).containsKey(sid)
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_session_recording_cant_delete)

        vm.onExport(sid)
        assertThat(vm.exportFor.value).isEqualTo(sid)
        vm.export(SessionExportFormat.CSV, ExportTarget.SAVE)
        advanceUntilIdle()
        val save = lastEffect<RecordsEffect.SaveFile>()
        assertThat(save.mime).isEqualTo("text/csv")
        val lines = save.file.readText().trimEnd().split("\r\n")
        assertThat(lines.first()).isEqualTo(CsvWriter.COLUMNS.joinToString(","))
        assertThat(lines).hasSize(51)
        assertThat(vm.exportFor.value).isNull()
        assertThat(vm.exporting.value).isNull()

        store.activeSessionId = null
        vm.onDelete(sid, deleteFinds = true)
        advanceUntilIdle()
        assertThat(store.sessions.value).doesNotContainKey(sid)
        assertThat(store.finds.value).isEmpty()
    }

    @Test fun detailMapsHeaderFindsEventsAndTrack() = test {
        val sid = seed()
        val vm = track(detail(sid)).also { track(it, it.state, it.map) }
        advanceUntilIdle()
        val s = vm.state.value
        assertThat(s.loading).isFalse()
        assertThat(s.header!!.id).isEqualTo(sid)
        assertThat(s.header!!.maxRatio).isWithin(0.01).of(90.0)
        assertThat(s.finds.single().name).isEqualTo("Uraninite?")
        assertThat(s.finds.single().deviceModel).isEqualTo("RC-110")
        assertThat(s.events.map { it.kind }).containsExactly(TimelineKind.ALARM, TimelineKind.DISCONNECTED).inOrder()
        assertThat(s.events.first().findId).isEqualTo(s.finds.single().id)
        assertThat(s.chart).hasSize(50)
        assertThat(s.hasTrack).isTrue()
        assertThat(s.hottestLat).isWithin(1e-9).of(lat0 + 25 * 0.000013)
        assertThat(s.hottestLon).isWithin(1e-9).of(lon0 + 25 * 0.000021)
        val map = vm.map.value
        assertThat(map.track).hasSize(50)
        assertThat(map.track.all { it.wallMs != null }).isTrue()
        assertThat(map.heat).isNotEmpty()
        assertThat(map.finds).hasSize(1)
        assertThat(map.colorScale.backgroundMicroSvH).isEqualTo(0.13)
    }

    @Test fun shareTripFromDetailWritesAReadableFileWithFindsAndNoSerial() = test {
        val sid = seed()
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onShareTrip(TripShareOptions(title = "Krušné hory", author = "Honza", includePrivateFinds = true))
        advanceUntilIdle()
        val share = lastEffect<RecordsEffect.ShareFile>()
        assertThat(share.mime).isEqualTo(TripFormat.MIME)
        assertThat(share.file.name).endsWith(".fieldtick")
        assertThat(share.file.name).doesNotContain("-shared")
        TripArchive.open(share.file).use { a ->
            assertThat(a.manifest.title).isEqualTo("Krušné hory")
            assertThat(a.manifest.author).isEqualTo("Honza")
            assertThat(a.manifest.roundedToM).isEqualTo(0)
            val t = a.readTrack(a.sessionEntries.single())
            val orig = store.samplesBySession[sid]!!
            assertThat(t.sampleCount).isEqualTo(orig.size)
            // exact by default
            assertThat(t.lat[25]).isWithin(1e-6).of(orig[25].lat!!)
            assertThat(t.deviceModel).isEqualTo("RadiaCode-110")
            assertThat(a.readFinds()).hasSize(1)
        }
        java.util.zip.ZipFile(share.file).use { z ->
            for (e in z.entries()) assertThat(z.getInputStream(e).readBytes().toString(Charsets.UTF_8)).doesNotContain("000123")
        }
    }

    @Test fun shareTripLeavesPrivateFindsOutUnlessTicked() = test {
        val sid = seed() // the seeded find is Private (only me)
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onShareTrip(TripShareOptions(title = "No private"))
        advanceUntilIdle()
        TripArchive.open(lastEffect<RecordsEffect.ShareFile>().file).use { a -> assertThat(a.readFinds()).isEmpty() }
        store.setFindVisibility(store.finds.value.keys.toList(), FindVisibility.GROUP)
        advanceUntilIdle()
        vm.onShareTrip(TripShareOptions(title = "Group finds"))
        advanceUntilIdle()
        TripArchive.open(lastEffect<RecordsEffect.ShareFile>().file).use { a -> assertThat(a.readFinds()).hasSize(1) }
    }

    @Test fun shareTripRoundedAndSavedFromTheListSnapsPositionsAndDropsNotes() = test {
        val sid = seed()
        val vm = track(SessionsViewModel(store, files, app, dispatchers, ZoneOffset.UTC)).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onShareTrip(listOf(sid))
        assertThat(vm.tripFor.value).containsExactly(sid)
        vm.shareTrip(listOf(sid), TripShareOptions(title = "", roundMeters = 100, target = ExportTarget.SAVE, includePrivateFinds = true))
        assertThat(vm.tripFor.value).isNull()
        advanceUntilIdle()
        val save = lastEffect<RecordsEffect.SaveFile>()
        assertThat(save.mime).isEqualTo("application/octet-stream")
        assertThat(save.file.name).endsWith("-shared.fieldtick")
        TripArchive.open(save.file).use { a ->
            assertThat(a.manifest.roundedToM).isEqualTo(100)
            // an empty title falls back to the session's own title
            assertThat(a.manifest.title).isEqualTo("Svornost dump")
            val t = a.readTrack(a.sessionEntries.single())
            val orig = store.samplesBySession[sid]!!
            assertThat(t.lat[25]).isNotEqualTo(orig[25].lat!!)
            assertThat(Math.abs(t.lat[25] - orig[25].lat!!)).isLessThan(0.002)
            assertThat(t.note).isEmpty()
            assertThat(t.altitudeM.all { it.isNaN() }).isTrue()
            assertThat(a.readFinds().single().note).isEmpty()
        }
    }

    @Test fun everyExportFormatIsValidAndExact() = test {
        val sid = seed()
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        val orig = store.samplesBySession[sid]!!
        for (format in SessionExportFormat.entries) {
            vm.onExport(format, ExportTarget.SHARE)
            advanceUntilIdle()
            val share = lastEffect<RecordsEffect.ShareFile>()
            assertThat(share.file.name).endsWith("." + format.extension)
            // Each export gets its own directory (no same-minute name collisions).
            assertThat(share.file.parentFile!!.parentFile!!.canonicalFile).isEqualTo(files.exportsDir.canonicalFile)
            when (format) {
                SessionExportFormat.RCTRK -> {
                    val r = RcTrackReader.read(share.file.readText())
                    assertThat(r.skippedRows).isEqualTo(0)
                    assertThat(r.track.points).hasSize(50)
                    assertThat(r.track.points[25].lat).isWithin(1e-7).of(orig[25].lat!!)
                    assertThat(r.track.points[25].doseRateMicroSvH).isWithin(1e-3).of(11.7)
                    assertThat(r.track.deviceSerial).isEqualTo("RC-110-000123")
                }
                SessionExportFormat.CSV -> assertThat(share.file.readText().trimEnd().split("\r\n")).hasSize(51)
                SessionExportFormat.GPX -> {
                    val d = xml(share.file)
                    assertThat(d.getElementsByTagNameNS("*", "trkpt").length).isEqualTo(50)
                    assertThat(d.getElementsByTagNameNS("*", "wpt").length).isEqualTo(1)
                }
                SessionExportFormat.KML -> assertThat(xml(share.file).getElementsByTagNameNS("*", "Placemark").length).isAtLeast(2)
                SessionExportFormat.LOG -> {
                    // bGeigie-style name (made-up device id + UTC month/day), a header and valid checksummed rows; the serial never appears.
                    assertThat(share.file.name).matches("\\d{6}\\d{4}\\.LOG")
                    val r = BgeigieLogReader.read(share.file.reader())
                    assertThat(r.badChecksumRows).isEqualTo(0)
                    assertThat(r.points).isNotEmpty()
                    assertThat(share.file.readText()).doesNotContain("RC-110-000123")
                }
                SessionExportFormat.GEOJSON -> {
                    val j = JSONObject(share.file.readText())
                    assertThat(j.getString("type")).isEqualTo("FeatureCollection")
                    assertThat(j.getJSONArray("features").length()).isAtLeast(2)
                }
            }
        }
    }

    @Test fun onePointGeoJsonExportKeepsTheTrack() = test {
        val sid = store.addSession(session(), walk(1))
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onExport(SessionExportFormat.GEOJSON, ExportTarget.SHARE)
        advanceUntilIdle()
        val share = lastEffect<RecordsEffect.ShareFile>()
        val features = JSONObject(share.file.readText()).getJSONArray("features")
        assertThat(features.length()).isEqualTo(1)
        val feature = features.getJSONObject(0)
        assertThat(feature.getJSONObject("geometry").getString("type")).isEqualTo("Point")
        assertThat(feature.getJSONObject("properties").getString("kind")).isEqualTo("sample")
    }

    @Test fun zhavaMistaExportOnlyContainsBlurredCoordinates() = test {
        val sid = seed()
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        val orig = store.samplesBySession[sid]!!
        vm.onExportForSharing(SessionExportFormat.RCTRK, 500)
        advanceUntilIdle()
        val share = lastEffect<RecordsEffect.ShareFile>()
        assertThat(share.file.name).contains("-shared")
        val text = share.file.readText()
        val r = RcTrackReader.read(text)
        assertThat(r.track.points).hasSize(50)
        r.track.points.zip(orig).forEach { (p, o) ->
            val b = CoordinateBlur.blur(o.lat!!, o.lon!!, 500)
            assertThat(p.lat).isWithin(1e-7).of(b.lat)
            assertThat(p.lon).isWithin(1e-7).of(b.lon)
            assertThat(p.accuracyM).isWithin(0.01).of(500.0)
        }
        // No exact coordinate (to 5 decimals ≈ 1 m) and no private note leaks into the shared file.
        orig.forEach { o -> assertThat(text).doesNotContain(String.format(java.util.Locale.ROOT, "%.5f", o.lat!!)) }
        assertThat(text).doesNotContain("private note")

        // Other formats published through the same path: private finds are left out…
        vm.onExportForSharing(SessionExportFormat.GPX, 1000)
        advanceUntilIdle()
        assertThat(xml(lastEffect<RecordsEffect.ShareFile>().file).getElementsByTagNameNS("*", "wpt").length).isEqualTo(0)
        // …and public ones are blurred, without their note.
        store.finds.value = store.finds.value.mapValues { (_, f) -> f.copy(isPrivate = false) }
        advanceUntilIdle()
        vm.onExportForSharing(SessionExportFormat.GPX, 1000)
        advanceUntilIdle()
        val gpxFile = lastEffect<RecordsEffect.ShareFile>().file
        assertThat(gpxFile.readText()).doesNotContain("on the dump")
        val gpx = xml(gpxFile)
        val wpt = gpx.getElementsByTagNameNS("*", "wpt").item(0) as org.w3c.dom.Element
        val f = store.finds.value.values.single()
        val bf = CoordinateBlur.blur(f.lat!!, f.lon!!, 1000)
        assertThat(wpt.getAttribute("lat").toDouble()).isWithin(1e-7).of(bf.lat)
        assertThat(wpt.getAttribute("lon").toDouble()).isWithin(1e-7).of(bf.lon)
        val trkpts = gpx.getElementsByTagNameNS("*", "trkpt")
        for (i in 0 until trkpts.length) {
            val e = trkpts.item(i) as org.w3c.dom.Element
            val b = CoordinateBlur.blur(orig[i].lat!!, orig[i].lon!!, 1000)
            assertThat(e.getAttribute("lat").toDouble()).isWithin(1e-7).of(b.lat)
        }
        assertThat(gpx.getElementsByTagNameNS("*", "ele").length).isEqualTo(0)
        // The serial identifies the owner's detector: never in a published file, in any format.
        for (format in SessionExportFormat.entries) {
            vm.onExportForSharing(format, 500)
            advanceUntilIdle()
            val t = lastEffect<RecordsEffect.ShareFile>().file.readText()
            assertThat(t).doesNotContain("RC-110-000123")
            assertThat(t).doesNotContain("000123")
        }
        assertThat(RcTrackReader.read(run {
            vm.onExportForSharing(SessionExportFormat.RCTRK, 500); advanceUntilIdle(); lastEffect<RecordsEffect.ShareFile>().file.readText()
        }).track.deviceSerial).isNull()
    }

    @Test fun sameMinuteExactAndSharedExportsNeverOverwriteEachOther() = test {
        val sid = seed()
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onExport(SessionExportFormat.RCTRK, ExportTarget.SHARE)
        advanceUntilIdle()
        val exact = lastEffect<RecordsEffect.ShareFile>().file
        val exactText = exact.readText()
        vm.onExport(SessionExportFormat.RCTRK, ExportTarget.SHARE)
        advanceUntilIdle()
        val again = lastEffect<RecordsEffect.ShareFile>().file
        vm.onExportForSharing(SessionExportFormat.RCTRK, 1000)
        advanceUntilIdle()
        val shared = lastEffect<RecordsEffect.ShareFile>().file
        assertThat(again).isNotEqualTo(exact)
        assertThat(shared).isNotEqualTo(exact)
        assertThat(exact.exists()).isTrue()
        assertThat(exact.readText()).isEqualTo(exactText) // a lazily read share Uri still gets what it was made for
        assertThat(shared.readText()).isNotEqualTo(exactText)
    }

    @Test fun publishingWithoutBlurStillDropsNotesAndPrivateFinds() = test {
        val sid = seed()
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        // "Exact" without the per-share confirmation: still clamped to 100 m.
        vm.onExportForSharing(SessionExportFormat.RCTRK, 0)
        advanceUntilIdle()
        val clamped = lastEffect<RecordsEffect.ShareFile>().file
        val cp = RcTrackReader.read(clamped.readText()).track.points[0]
        assertThat(cp.lat).isWithin(1e-7).of(CoordinateBlur.blur(lat0, lon0, 100).lat)
        assertThat(cp.accuracyM).isWithin(0.01).of(100.0)
        // Confirmed for this share: exact coordinates (the user chose that), but nothing private.
        vm.onExportForSharing(SessionExportFormat.RCTRK, 0, exactConfirmed = true)
        advanceUntilIdle()
        val rctrk = lastEffect<RecordsEffect.ShareFile>().file
        assertThat(rctrk.name).contains("-shared")
        assertThat(rctrk.readText()).doesNotContain("private note")
        assertThat(rctrk.readText()).doesNotContain("RC-110-000123")
        assertThat(RcTrackReader.read(rctrk.readText()).track.points[0].lat).isWithin(1e-7).of(lat0)
        vm.onExportForSharing(SessionExportFormat.KML, 0, exactConfirmed = true)
        advanceUntilIdle()
        val kml = lastEffect<RecordsEffect.ShareFile>().file.readText()
        assertThat(kml).doesNotContain("Uraninite?")
        assertThat(kml).doesNotContain("on the dump")
        // The user's own export keeps everything.
        vm.onExport(SessionExportFormat.KML, ExportTarget.SHARE)
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.ShareFile>().file.readText()).contains("Uraninite?")
    }

    /** 400 samples walking north (~5.5 m apart), climbing 60 m (noisy ±1.5 m GNSS altitude), hot spot at 300. */
    private fun climb(altitude: Boolean = true, pressure: Boolean = false): List<SamplePoint> = List(400) { i ->
        val alt = 300.0 + 60.0 * i / 399 + (if (i % 2 == 0) 1.5 else -1.5)
        SamplePoint(
            sessionId = 0, wallMs = T0 + i * 1000L, elapsedMs = 1_000_000L + i * 1000L, cps = 20.0, cpsErrPct = 10.0,
            doseRateMicroSvH = if (i == 300) 2.5 else 0.12, lat = lat0 + i * 0.00005, lon = lon0, accuracyM = 4f,
            altitudeM = if (altitude) alt else null,
            pressureHpa = if (pressure) 1013.25 * Math.pow(1.0 - (alt - 25.0) / 44_330.0, 1.0 / 0.1903) else null,
        )
    }

    @Test fun elevationProfileReachesTheStateAndItsDistanceMatchesTheTrackGate() = test {
        val sid = store.addSession(session(), climb())
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        val ui = vm.state.value.profile!!
        val p = ui.profile
        assertThat(p.ascentM).isWithin(8.0).of(60.0)
        assertThat(p.descentM).isLessThan(8.0)
        assertThat(p.totalDistanceM).isWithin(30.0).of(399 * 5.56)
        assertThat(p.maxDosePoint.doseRateMicroSvH).isEqualTo(2.5)
        assertThat(ui.colorsArgb).hasSize(p.points.size)
        // The hot point is coloured as a higher band than the calm ones.
        assertThat(ui.colorsArgb[p.maxDoseIndex]).isNotEqualTo(ui.colorsArgb.first())
    }

    @Test fun recordedPressureIsPreferredOverGnssAltitude() = test {
        val sid = store.addSession(session(), climb(pressure = true))
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        val p = vm.state.value.profile!!.profile
        assertThat(p.source).isEqualTo(ElevationSource.BAROMETER)
        assertThat(p.ascentM).isWithin(3.0).of(60.0)
    }

    @Test fun noAltitudeOrNoGpsMeansNoProfile() = test {
        val noAlt = store.addSession(session(), climb(altitude = false))
        val a = track(detail(noAlt)).also { track(it, it.state) }
        val noGps = store.addSession(session(), walk(withGps = false))
        val b = track(detail(noGps)).also { track(it, it.state) }
        advanceUntilIdle()
        assertThat(a.state.value.profile).isNull()
        assertThat(b.state.value.profile).isNull()
        assertThat(a.state.value.hasTrack).isTrue()
    }

    @Test fun poorFixesAreLeftOutOfTheProfileLikeTheHeaderDistance() = test {
        val samples = climb().mapIndexed { i, s -> if (i in 100..140) s.copy(accuracyM = 80f) else s }
        val p = SessionTrack.profileOf(samples)!!
        assertThat(p.points.size).isAtMost(400 - 41)
        // The distance still ends where the gated builder ends (jitter gate, bad fixes skipped).
        assertThat(p.totalDistanceM).isWithin(60.0).of(399 * 5.56)
    }

    @Test fun walkWithoutGpsOnlyExportsCsv() = test {
        val sid = seed(withGps = false)
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        assertThat(vm.state.value.hasTrack).isFalse()
        vm.onExport(SessionExportFormat.GPX, ExportTarget.SHARE)
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_export_no_gps)
        assertThat(effects.filterIsInstance<RecordsEffect.ShareFile>()).isEmpty()
        vm.onExport(SessionExportFormat.CSV, ExportTarget.SAVE)
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.SaveFile>().file.exists()).isTrue()
    }

    @Test fun rctrkIsSavedAsOctetStreamSoProvidersKeepTheExtension() = test {
        val sid = seed()
        val vm = track(detail(sid)).also { track(it, it.state) }
        vm.onExport(SessionExportFormat.RCTRK, ExportTarget.SAVE)
        advanceUntilIdle()
        val save = lastEffect<RecordsEffect.SaveFile>()
        assertThat(save.mime).isEqualTo("application/octet-stream")
        assertThat(save.suggestedName).endsWith(".rctrk")
    }

    @Test fun exportFileIsNamedLikeTheSessionInTheApp() = test {
        val named = store.addSession(session(name = "Svornost dump"), walk())
        val unnamed = store.addSession(session(name = ""), walk())
        val vm = track(
            SessionDetailViewModel(named, store, files, app, dispatchers, ZoneOffset.UTC, clock = { T0 + 100_000 }, untitled = { "Vycházka st 23. 12." }),
        ).also { track(it, it.state) }
        vm.onExport(SessionExportFormat.GPX, ExportTarget.SAVE)
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.SaveFile>().suggestedName).startsWith("Svornost dump-")
        val vm2 = track(
            SessionDetailViewModel(unnamed, store, files, app, dispatchers, ZoneOffset.UTC, clock = { T0 + 100_000 }, untitled = { "Vycházka st 23. 12." }),
        ).also { track(it, it.state) }
        vm2.onExport(SessionExportFormat.GPX, ExportTarget.SHARE)
        advanceUntilIdle()
        val share = lastEffect<RecordsEffect.ShareFile>()
        // The list's fallback title ("Walk …", localized), not "FieldTick 2026-12-23 14:05".
        assertThat(share.file.name).startsWith("Vycházka st 23. 12")
        assertThat(share.subject).isEqualTo("Vycházka st 23. 12.")
    }

    @Test fun blurChangePersistsAndDeleteNavigatesBack() = test {
        val sid = seed()
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onBlurChange(500)
        advanceUntilIdle()
        assertThat(store.settingsFlow.value.sharing.blurMeters).isEqualTo(500)
        assertThat(vm.state.value.display.defaultBlurMeters).isEqualTo(500)

        vm.onRename("New", "note")
        vm.onSetPrivate(false)
        advanceUntilIdle()
        assertThat(vm.state.value.header!!.name).isEqualTo("New")
        assertThat(vm.state.value.header!!.isPrivate).isFalse()

        vm.onOpenUrl("https://mapa.zhavamista.cz/?lat=50&lng=12&zoom=14")
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.OpenUrl>().url).contains("zhavamista")

        vm.onDelete(deleteFinds = false)
        advanceUntilIdle()
        assertThat(effects.last()).isEqualTo(RecordsEffect.Back)
        assertThat(store.sessions.value).doesNotContainKey(sid)
        assertThat(store.finds.value.values.single().sessionId).isNull()
    }

    @Test fun recordingSessionChartUsesNowNotOpenEnd() = test {
        val sid = store.addSession(session().copy(endWallMs = null), walk())
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceTimeByAndRun(1)
        assertThat(vm.state.value.chart).hasSize(50)
        assertThat(vm.state.value.header!!.isActive).isTrue()
    }

    private fun TestScope.advanceTimeByAndRun(ms: Long) {
        testScheduler.advanceTimeBy(ms)
        testScheduler.runCurrent()
    }
}
