package app.fieldtick.sessions.model

import app.fieldtick.data.db.EventKinds
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.FindWithRock
import app.fieldtick.data.db.RockMeasurement
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SessionEvent
import app.fieldtick.data.db.SessionSummary
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.TransportKind
import app.fieldtick.sessions.card.FindCardSharing
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.format.ShareText
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SessionsMapperTest {

    private val session = Session(
        id = 1, startWallMs = 1000, endWallMs = 5000, deviceSerial = "RC-110-000042", deviceModel = "RadiaCode-110",
        name = "Halda", backgroundMicroSvH = 0.1, maxDoseRate = 1.2, isPrivate = false,
    )

    @Test fun sessionSummaryMapping() {
        val item = SessionsMapper.sessionItem(SessionSummary(session, findCount = 3, eventCount = 7))
        assertThat(item.deviceModel).isEqualTo("RC-110")
        assertThat(item.findCount).isEqualTo(3)
        assertThat(item.level).isEqualTo(AlarmLevel.WARNING) // ×12 ≥ hot (10)
        assertThat(item.isPrivate).isFalse()
        val noBg = SessionsMapper.sessionItem(SessionSummary(session.copy(backgroundMicroSvH = null, maxDoseRate = 0.5), 0, 0))
        assertThat(noBg.level).isEqualTo(AlarmLevel.NONE)
        assertThat(SessionsMapper.header(session).maxRatio!!).isWithin(1e-9).of(12.0)
    }

    @Test fun protocolFieldsMapToStandardBadge() {
        val quick = SessionsMapper.rock(rock(77.0, 1.0, 0.05, 10.0).copy(compliant = true))
        assertThat(quick.compliant).isFalse() // compliant without a protocol version is not trusted
        val std = SessionsMapper.rock(rock(77.0, 1.0, 0.05, 10.0).copy(protocolVersion = 1, compliant = true, geometry = "OUTCROP"))
        assertThat(std.compliant).isTrue()
        assertThat(std.protocolVersion).isEqualTo(1)
        assertThat(std.geometry).isEqualTo("OUTCROP")
    }

    private fun rock(k: Double, net: Double, sigma: Double, bg: Double, score: Double = net / k) = RockMeasurement(
        id = 5, findId = 9, wallMs = 0, durationS = 90.0, netCps = net, netCpsSigma = sigma, grossCps = net + bg,
        backgroundCps = bg, ratio = if (bg > 0) (net + bg) / bg else 0.0, contactMicroSvH = 1.0, peakCps = 0.0,
        deviceModel = "RC-103", deviceSerial = "RC-103-1", cpsPerMicroSvH = k, settled = true, score = score,
    )

    @Test fun rockBackgroundKnownComesFromTheStoredFlag() {
        // Stored flag says "no background" even though a background rate is present: no ratio, ranked as unknown.
        val unknown = SessionsMapper.rock(rock(77.0, 154.0, 7.7, 11.0).copy(backgroundKnown = false))
        assertThat(unknown.backgroundKnown).isFalse()
        assertThat(unknown.ratio).isNull()
        assertThat(unknown.ratioSigma).isNull()
        // Known background: ratio and its σ are shown.
        val known = SessionsMapper.rock(rock(77.0, 154.0, 7.7, 11.0).copy(backgroundKnown = true))
        assertThat(known.backgroundKnown).isTrue()
        assertThat(known.ratio).isWithin(1e-9).of(15.0)
        assertThat(known.ratioSigma).isNotNull()
    }

    @Test fun rockIsNormalisedBySensitivity() {
        val rc110 = SessionsMapper.rock(rock(77.0, 154.0, 7.7, 11.0))
        val rc103 = SessionsMapper.rock(rock(30.0, 60.0, 3.0, 4.3))
        assertThat(rc110.netMicroSvH).isWithin(1e-9).of(2.0)
        assertThat(rc103.netMicroSvH).isWithin(1e-9).of(2.0)
        assertThat(rc110.netMicroSvHSigma).isWithin(1e-9).of(0.1)
        assertThat(rc103.backgroundKnown).isTrue()
        assertThat(rc103.deviceModel).isEqualTo("RC-103")
        assertThat(rc110.significance).isWithin(1e-9).of(20.0)
        // The stored score (energy-compensated net µSv/h) wins over the Cs-137 cps conversion; σ scales with it.
        val scored = SessionsMapper.rock(rock(77.0, 235.0, 5.0, 15.0, score = 1.85))
        assertThat(scored.netMicroSvH).isWithin(1e-9).of(1.85)
        assertThat(scored.netMicroSvHSigma).isWithin(1e-9).of(5.0 * 1.85 / 235.0)
        // Ratio σ uses the conservative bound ratio·σnet/b.
        assertThat(scored.ratioSigma!!).isWithin(1e-9).of((250.0 / 15.0) * 5.0 / 15.0)
        val nanScore = SessionsMapper.rock(rock(77.0, 154.0, 7.7, 11.0, score = Double.NaN))
        assertThat(nanScore.netMicroSvH).isWithin(1e-9).of(2.0)
        val noBg = SessionsMapper.rock(rock(0.0, 10.0, 1.0, 0.0, score = Double.NaN))
        assertThat(noBg.backgroundKnown).isFalse()
        assertThat(noBg.ratio).isNull()
        assertThat(noBg.cpsPerMicroSvH).isEqualTo(SessionsMapper.DEFAULT_CPS_PER_USVH)
    }

    @Test fun findTakesDeviceFromRockThenSession() {
        val f = Find(id = 9, wallMs = 0, name = "A", photoPaths = listOf("a.jpg"), peakDoseRate = 2.0, ratio = 12.0, sessionId = 1)
        val withRock = SessionsMapper.find(FindWithRock(f, rock(30.0, 60.0, 3.0, 4.3)), { "/p/$it" }, session)
        assertThat(withRock.deviceModel).isEqualTo("RC-103")
        assertThat(withRock.photos.single().path).isEqualTo("/p/a.jpg")
        assertThat(withRock.photos.single().name).isEqualTo("a.jpg")
        assertThat(withRock.level).isEqualTo(AlarmLevel.WARNING)
        val noRock = SessionsMapper.find(FindWithRock(f, null), { it }, session)
        assertThat(noRock.deviceModel).isEqualTo("RC-110")
        assertThat(noRock.sessionName).isEqualTo("Halda")
        assertThat(noRock.hasLocation).isFalse()
        val exp = SessionsMapper.exportFind(noRock)
        assertThat(exp.lat.isNaN()).isTrue()
        assertThat(exp.device).isEqualTo("RC-110-000042")
        // Out-of-range coordinates (e.g. a corrupt import) count as "no location" and never reach CoordinateBlur.
        val bad = noRock.copy(lat = 123.0, lon = 14.0)
        assertThat(bad.hasLocation).isFalse()
        assertThat(SessionsMapper.exportFind(bad).lat.isNaN()).isTrue()
        assertThat(ShareText.findSummary(bad, 500, FakeData.zone)).doesNotContain("123")
    }

    @Test fun peakEstimateEventsCarryThePosition() {
        fun ev(payload: String) = SessionsMapper.event(SessionEvent(id = 1, sessionId = 1, wallMs = 5, kind = EventKinds.PEAK_ESTIMATE, payload = payload))
        val e = ev("""{"lat":50.1,"lon":14.2,"radiusM":4.5,"peakCps":60.0,"backgroundCps":20.0,"peakWallMs":3}""")
        assertThat(e.kind).isEqualTo(TimelineKind.PEAK)
        assertThat(e.peak).isEqualTo(PeakPoint(50.1, 14.2, 4.5))
        // A damaged payload stays on the timeline but draws no pin.
        assertThat(ev("{broken").peak).isNull()
        assertThat(ev("""{"lat":50.1}""").peak).isNull()
    }

    @Test fun eventsParseTolerantly() {
        fun ev(kind: String, payload: String = "", level: AlarmLevel = AlarmLevel.NONE) =
            SessionsMapper.event(SessionEvent(id = 1, sessionId = 1, wallMs = 0, kind = kind, level = level, payload = payload))
        val alarm = ev(EventKinds.ALARM, """{"message":"×8 background","doseRate":1.1,"findId":0}""", AlarmLevel.NOTICE)
        assertThat(alarm.kind).isEqualTo(TimelineKind.ALARM)
        assertThat(alarm.detail).isEqualTo("×8 background")
        assertThat(alarm.doseRate).isEqualTo(1.1)
        assertThat(alarm.findId).isNull()
        assertThat(ev(EventKinds.ALARM, """{"type":"HOTSPOT"}""").kind).isEqualTo(TimelineKind.HOTSPOT)
        assertThat(ev(EventKinds.FIND, """{"name":"Žíla","findId":42}""").findId).isEqualTo(42L)
        assertThat(ev(EventKinds.NOTE, "not json").detail).isNull()
        assertThat(ev(EventKinds.NOTE, "{broken").kind).isEqualTo(TimelineKind.NOTE)
        assertThat(ev("custom_thing").let { it.kind to it.detail }).isEqualTo(TimelineKind.OTHER to null)
        assertThat(ev(EventKinds.BACKGROUND_CAPTURED, """{"microSvH":0.14}""").doseRate).isEqualTo(0.14)
        assertThat(ev(EventKinds.RECOVERED).kind).isEqualTo(TimelineKind.RECOVERED)
        assertThat(ev(EventKinds.RESUMED).kind).isEqualTo(TimelineKind.RESUMED)
    }

    @Test fun recordedTransportComesFromTheConnectedEvent() {
        fun ev(kind: String, payload: String) =
            SessionEvent(id = 1, sessionId = 1, wallMs = 0, kind = kind, level = AlarmLevel.NONE, payload = payload)
        val scinticore = session.copy(deviceDriver = "scinticore")
        // A ScintiCore session on the DPU UART: the CONNECTED payload records USB, which must beat
        // the driver-id inference (scinticore → BLE) that cannot tell the two links apart.
        val events = listOf(
            ev(EventKinds.CONNECTED, """{"serial":"DPU-UART","transport":"USB"}"""),
            ev(EventKinds.DISCONNECTED, """{"reason":"unplug"}"""),
        )
        assertThat(SessionsMapper.transportFromEvents(events)).isEqualTo(TransportKind.USB)
        assertThat(SessionsMapper.inferTransport("scinticore")).isEqualTo(TransportKind.BLE)
        assertThat(SessionsMapper.header(scinticore, transport = SessionsMapper.transportFromEvents(events)).transport).isEqualTo(TransportKind.USB)
        assertThat(SessionsMapper.header(scinticore).transport).isEqualTo(TransportKind.BLE) // no recorded transport → inference
        // The newest CONNECTED event wins: a reconnect may switch transports.
        val reconnect = events + ev(EventKinds.CONNECTED, """{"serial":"D0:00:00:00:00:42","transport":"BLE"}""")
        assertThat(SessionsMapper.transportFromEvents(reconnect)).isEqualTo(TransportKind.BLE)
        // No event / no field / malformed → null; callers fall back to inference.
        assertThat(SessionsMapper.transportFromEvents(emptyList())).isNull()
        assertThat(SessionsMapper.transportFromEvents(listOf(ev(EventKinds.CONNECTED, """{"serial":"X"}""")))).isNull()
        assertThat(SessionsMapper.transportFromEvents(listOf(ev(EventKinds.NOTE, "not json")))).isNull()
        assertThat(SessionsMapper.transportFromEvents(listOf(ev(EventKinds.CONNECTED, """{"transport":"WARP"}""")))).isNull()
        // find() takes the recorded transport and falls back to inference when absent.
        val f = Find(id = 9, wallMs = 0, name = "A", photoPaths = emptyList(), peakDoseRate = 2.0, ratio = 12.0, sessionId = 1)
        assertThat(SessionsMapper.find(FindWithRock(f, null), { it }, scinticore, transport = TransportKind.USB).transport).isEqualTo(TransportKind.USB)
        assertThat(SessionsMapper.find(FindWithRock(f, null), { it }, scinticore).transport).isEqualTo(TransportKind.BLE)
    }

    @Test fun shareTextBlursAndHandlesMissingPositions() {
        val s = ShareText.sessionSummary(FakeData.jachymovHeader, "Halda Jáchymov", 50.372912, 12.91864, 500, FakeData.zone)
        assertThat(s).contains("2.35 µSv/h (×17 background)")
        assertThat(s).contains("approx. ±500 m")
        assertThat(s).contains("https://mapa.zhavamista.cz/?lat=")
        assertThat(s).doesNotContain("50.372912")
        assertThat(s).contains("Distance: 4.23 km")
        // Shared text keeps the micro sign U+00B5 everywhere; the upright Greek mu U+03BC is for on-screen display only.
        assertThat(s).contains("\u00B5Sv")
        assertThat(s).doesNotContain("\u03BC")
        val noPos = ShareText.sessionSummary(FakeData.jachymovHeader, "X", null, null, 500, FakeData.zone)
        assertThat(noPos).doesNotContain("Map:")
        assertThat(ShareText.zhavaUrl(null, 1.0, 0)).isEqualTo("https://mapa.zhavamista.cz/")
        assertThat(ShareText.zhavaUrl(99.0, 1.0, 0)).isEqualTo("https://mapa.zhavamista.cz/")
        // "Exact" without a per-share confirmation is still 100 m; confirmed → exact.
        assertThat(ShareText.zhavaUrl(50.0, 14.0, 0)).contains("zoom=16")
        assertThat(ShareText.zhavaUrl(50.0, 14.0, 0, exactConfirmed = true)).contains("zoom=17")
        assertThat(ShareText.zhavaUrl(50.0, 14.0, 1000)).contains("zoom=14")
        val find = ShareText.findSummary(FakeData.findSmolnik, 500, FakeData.zone)
        assertThat(find).doesNotContain("Location")
        assertThat(ShareText.findSummary(FakeData.findJachymov, 0, FakeData.zone)).doesNotContain("50.372912")
        assertThat(ShareText.findSummary(FakeData.findJachymov, 0, FakeData.zone, exactConfirmed = true)).contains("50.372912")
    }

    @Test fun shareTextUsesSelectedDoseUnit() {
        val nano = ShareText.sessionSummary(
            FakeData.jachymovHeader, "Halda", 50.372912, 12.91864, 500, FakeData.zone,
            doseUnit = DoseRateUnit.NANO_SV_H,
        )
        assertThat(nano).contains("2350 nSv/h")
        assertThat(nano).contains("140 nSv/h")
        val roentgen = ShareText.sessionSummary(
            FakeData.jachymovHeader, "Halda", 50.372912, 12.91864, 500, FakeData.zone,
            doseUnit = DoseRateUnit.MICRO_R_H,
        )
        assertThat(roentgen).contains("235 µR/h")
        assertThat(roentgen).contains("14 µR/h")
        val find = ShareText.findSummary(FakeData.findJachymov, 500, FakeData.zone, doseUnit = DoseRateUnit.NANO_SV_H)
        assertThat(find).contains("2350 nSv/h")
    }

    @Test fun publicTextNeverCarriesSerialOrNote() {
        val j = FakeData.findJachymov
        for (exact in listOf(false, true)) {
            val f = ShareText.findSummary(j, 0, FakeData.zone, exactConfirmed = exact)
            assertThat(f).doesNotContain("RC-110-000042")
            assertThat(f).doesNotContain(j.note.take(12))
            assertThat(f).contains("Device: RadiaCode-110")
        }
        val s = ShareText.sessionSummary(FakeData.jachymovHeader, "Halda", 50.372912, 12.91864, 0, FakeData.zone)
        assertThat(s).doesNotContain("RC-110-000042")
        assertThat(s).contains("Device: RadiaCode-110")
        assertThat(s).doesNotContain("50.372912")
        assertThat(s).contains("approx. ±100 m")
    }

    @Test fun placedOnMapFindsHaveNoReading() {
        val placed = FakeData.findQuarry.copy(peakDoseRate = 0.0, peakCps = 0.0, ratio = null, rock = null, name = "Placed on map")
        assertThat(placed.hasReading).isFalse()
        assertThat(FakeData.findQuarry.hasReading).isTrue()
        val text = ShareText.findSummary(placed.copy(lat = 50.1, lon = 14.1), 500, FakeData.zone)
        assertThat(text).contains("— µSv/h")
        assertThat(text).doesNotContain("0 µSv/h")
    }

    @Test fun sharePrivacyBlursTracksAndFinds() {
        val pts = listOf(
            app.fieldtick.export.ExportTrackPoint(0, 50.372912, 12.918640, 4.0, 712.0, 2.35, 182.0),
            app.fieldtick.export.ExportTrackPoint(1, 50.372950, 12.918700, 4.0, 713.0, 2.30, 180.0),
            app.fieldtick.export.ExportTrackPoint(2, Double.NaN, 12.0, null, null, 0.1, 9.0),
        )
        val blurred = app.fieldtick.sessions.format.SharePrivacy.blurTrack(pts, 500)
        assertThat(blurred).hasSize(2)
        assertThat(blurred[0].lat).isNotEqualTo(50.372912)
        assertThat(blurred[0].lat).isEqualTo(blurred[1].lat) // same cell → same output
        assertThat(blurred[0].altitudeM).isNull()
        assertThat(blurred[0].accuracyM).isEqualTo(500.0)
        assertThat(blurred[0].doseRateMicroSvH).isEqualTo(2.35)
        assertThat(app.fieldtick.sessions.format.SharePrivacy.blurTrack(pts, 0)).isSameInstanceAs(pts)
        val f = SessionsMapper.exportFind(FakeData.findJachymov)
        val bf = app.fieldtick.sessions.format.SharePrivacy.blurFind(f, 1000)
        assertThat(kotlin.math.abs(bf.lat - f.lat)).isLessThan(0.01)
        assertThat(bf.lat).isNotEqualTo(f.lat)
        assertThat(app.fieldtick.sessions.format.SharePrivacy.blurFind(f.copy(lat = 99.0), 100).lat.isNaN()).isTrue()
    }

    @Test fun cardFileNames() {
        assertThat(FindCardSharing.fileName("Halda Jáchymov – šachta Svornost")).isEqualTo("fieldtick-halda-jachymov-sachta-svornost.png")
        assertThat(FindCardSharing.fileName("???")).isEqualTo("fieldtick-find.png")
    }

    /** G-9: two alarm kinds clearing in the same moment were listed as "Alarm cleared 1.48 µSv/h" twice. */
    @Test fun aClearOfTwoAlarmKindsAtOnceIsListedOnce() {
        // the payloads as AlarmRouting.eventPayload writes them, one per alarm kind
        val p = """{"kind":"DOSE_RATE","type":"RAISED","from":"NONE","value":1.48}"""
        val c1 = """{"kind":"DOSE_RATE","type":"CLEARED","from":"WARNING","value":1.48}"""
        val c2 = """{"kind":"HOTSPOT","type":"CLEARED","from":"NOTICE","value":1.48}"""
        val t = SessionsMapper.timeline(
            listOf(
                SessionEvent(id = 1, sessionId = 1, wallMs = 1_000, kind = EventKinds.ALARM, level = AlarmLevel.WARNING, payload = p),
                SessionEvent(id = 2, sessionId = 1, wallMs = 9_000, kind = EventKinds.ALARM_CLEARED, payload = c1),
                SessionEvent(id = 3, sessionId = 1, wallMs = 9_000, kind = EventKinds.ALARM_CLEARED, payload = c2),
                // a later clear is its own entry
                SessionEvent(id = 4, sessionId = 1, wallMs = 60_000, kind = EventKinds.ALARM_CLEARED, payload = c1),
            ),
        )
        assertThat(t.map { it.id }).containsExactly(1L, 2L, 4L).inOrder()
    }
}
