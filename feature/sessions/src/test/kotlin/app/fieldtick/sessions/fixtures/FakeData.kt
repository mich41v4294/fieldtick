package app.fieldtick.sessions.fixtures

import android.graphics.Bitmap
import app.fieldtick.data.db.ChartPoint
import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.PhotoRef
import app.fieldtick.sessions.model.RockUi
import app.fieldtick.sessions.model.SessionHeader
import app.fieldtick.sessions.model.SessionListItem
import app.fieldtick.sessions.model.TimelineEvent
import app.fieldtick.sessions.model.TimelineKind
import app.fieldtick.sessions.photo.PhotoLoader
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** Realistic prospecting data (CZ/SK dumps) for screenshots and tests. */
object FakeData {
    val zone: ZoneId = ZoneId.of("Europe/Prague")

    fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    val jachymovStart = at(2026, 12, 19, 9, 12)
    val jachymovEnd = at(2026, 12, 19, 13, 40)

    val sessions: List<SessionListItem> = listOf(
        SessionListItem(
            id = 3, name = "", startWallMs = at(2026, 12, 23, 8, 30), endWallMs = null,
            deviceModel = "RC-110", deviceSerial = "RC-110-000001", maxDoseRate = 0.19, backgroundMicroSvH = 0.12,
            sessionDoseMicroSv = 0.21, distanceM = 640.0, findCount = 0, isPrivate = true, level = AlarmLevel.NONE,
        ),
        SessionListItem(
            id = 1, name = "Halda Jáchymov – šachta Svornost", note = "S Petrem a Janou, odval pod šachtou",
            startWallMs = jachymovStart, endWallMs = jachymovEnd, deviceModel = "RC-110", deviceSerial = "RC-110-000001",
            maxDoseRate = 2.35, maxCps = 182.0, backgroundMicroSvH = 0.14, sessionDoseMicroSv = 3.24, distanceM = 4230.0,
            findCount = 5, eventCount = 11, isPrivate = true, level = AlarmLevel.WARNING,
        ),
        SessionListItem(
            id = 2, name = "Příbram – halda Vojna", startWallMs = at(2026, 12, 13, 10, 5), endWallMs = at(2026, 12, 13, 12, 20),
            deviceModel = "RC-110", maxDoseRate = 0.86, backgroundMicroSvH = 0.11, sessionDoseMicroSv = 1.31, distanceM = 2810.0,
            findCount = 2, isPrivate = false, level = AlarmLevel.NOTICE,
        ),
        SessionListItem(
            id = 4, name = "Smolník – odval Pech", startWallMs = at(2026, 11, 28, 9, 40), endWallMs = at(2026, 11, 28, 15, 2),
            deviceModel = "RC-103", maxDoseRate = 0.31, backgroundMicroSvH = 0.10, sessionDoseMicroSv = 0.98, distanceM = 6120.0,
            findCount = 1, isPrivate = true, level = AlarmLevel.NOTICE,
        ),
        SessionListItem(
            id = 5, name = "Horní Slavkov – Krásno", startWallMs = at(2026, 11, 7, 13, 0), endWallMs = at(2026, 11, 7, 16, 45),
            deviceModel = "RC-110", maxDoseRate = 12.4, backgroundMicroSvH = 0.16, sessionDoseMicroSv = 6.8, distanceM = 3500.0,
            findCount = 3, isPrivate = true, level = AlarmLevel.WARNING,
        ),
        SessionListItem(
            id = 6, name = "", startWallMs = at(2026, 10, 18, 14, 20), endWallMs = at(2026, 10, 18, 15, 5),
            deviceModel = "RC-110", maxDoseRate = 0.16, backgroundMicroSvH = 0.13, sessionDoseMicroSv = 0.11, distanceM = 1490.0,
            findCount = 0, isPrivate = false, level = AlarmLevel.NONE,
        ),
    )

    val jachymovHeader = SessionHeader(
        id = 1, name = "Halda Jáchymov – šachta Svornost", note = "S Petrem a Janou, odval pod šachtou",
        startWallMs = jachymovStart, endWallMs = jachymovEnd, deviceModel = "RC-110", deviceSerial = "RC-110-000001",
        firmware = "4.15", backgroundMicroSvH = 0.14, backgroundCps = 11.2, maxDoseRate = 2.35, maxCps = 182.0,
        sessionDoseMicroSv = 3.24, distanceM = 4230.0, sampleCount = 16_080, isPrivate = true, level = AlarmLevel.WARNING,
    )

    /** 30 s buckets over the walk with two hotspots and a 15-minute link outage. */
    val chart: List<ChartPoint> = buildList {
        val rnd = Random(42)
        val step = 30_000L
        var t = jachymovStart
        var i = 0L
        val outageFrom = at(2026, 12, 19, 12, 10)
        val outageTo = at(2026, 12, 19, 12, 25)
        val h1 = at(2026, 12, 19, 10, 40)
        val h2 = at(2026, 12, 19, 11, 55)
        while (t <= jachymovEnd) {
            if (t !in outageFrom until outageTo) {
                fun bump(center: Long, peak: Double, widthMin: Double): Double {
                    val dm = (t - center) / 60_000.0
                    return peak * exp(-(dm * dm) / (2 * widthMin * widthMin))
                }
                val base = 0.14 + 0.02 * sin(t / 1_800_000.0) + rnd.nextDouble(-0.015, 0.015)
                val avg = base + bump(h1, 0.95, 3.0) + bump(h2, 2.1, 2.0) + bump(at(2026, 12, 19, 13, 10), 0.25, 6.0)
                val spread = 0.03 + avg * 0.18 * rnd.nextDouble(0.4, 1.0)
                val mn = max(0.05, avg - spread)
                val mx = avg + spread * if (t == h2) 1.2 else 1.0
                add(ChartPoint(i, t, avg * 77, mn * 77, mx * 77, avg, mn, mx, 30))
            }
            t += step
            i++
        }
    }

    // ---- photos -------------------------------------------------------------------------------

    val photoJachymov = PhotoRef("/photos/find_jachymov.jpg")
    val photoJachymov2 = PhotoRef("/photos/find_jachymov_2.jpg")
    val photoVojna = PhotoRef("/photos/find_vojna.jpg")
    val photoPetr = PhotoRef("/photos/find_petr.jpg")

    val photos: Map<String, Bitmap> by lazy {
        mapOf(
            photoJachymov.path to SyntheticPhotos.rock(1200, 900, seed = 3),
            photoJachymov2.path to SyntheticPhotos.rock(900, 1200, seed = 5, scene = SyntheticPhotos.Scene.CLOSE_UP),
            photoVojna.path to SyntheticPhotos.rock(1200, 900, seed = 7, scene = SyntheticPhotos.Scene.MEADOW),
            photoPetr.path to SyntheticPhotos.rock(1200, 1200, seed = 11, scene = SyntheticPhotos.Scene.CLOSE_UP),
        )
    }

    /** Serves the synthetic photos synchronously so they are in the first frame. */
    class FakePhotoLoader(private val map: Map<String, Bitmap> = photos) : PhotoLoader {
        override fun peek(ref: PhotoRef, maxSidePx: Int): Bitmap? = map[ref.path]
        override suspend fun load(ref: PhotoRef, maxSidePx: Int): Bitmap? = map[ref.path]
    }

    // ---- rocks & finds --------------------------------------------------------------------------

    private fun rock(
        id: Long, findId: Long?, wallMs: Long, net: Double, sigma: Double, ratio: Double?, k: Double,
        model: String, serial: String, settled: Boolean = true, bgCps: Double = 0.14 * k, durationS: Double = 94.0,
        findName: String? = null, photo: PhotoRef? = null, standard: Boolean = false,
    ) = RockUi(
        id = id, findId = findId, wallMs = wallMs, durationS = durationS, netMicroSvH = net, netMicroSvHSigma = sigma,
        grossCps = net * k + bgCps, netCps = net * k, netCpsSigma = sigma * k, backgroundCps = bgCps,
        ratio = ratio, ratioSigma = ratio?.let { it * 0.04 }, contactMicroSvH = net + 0.14, deviceModel = model,
        deviceSerial = serial, cpsPerMicroSvH = k, settled = settled, score = net, findName = findName, findPhoto = photo,
        protocolVersion = if (standard) 1 else null, compliant = standard, geometry = if (standard) "SPECIMEN" else null,
    )

    val rockJachymov = rock(11, 101, at(2026, 12, 19, 11, 59), 1.84, 0.06, 14.1, 77.0, "RC-110", "RC-110-000001", findName = "Smolinec s autunitem", photo = photoJachymov, standard = true)
    val rockVojna = rock(12, 102, at(2026, 12, 13, 11, 2), 0.62, 0.04, 6.6, 77.0, "RC-110", "RC-110-000001", findName = "Uranová ruda – Vojna", photo = photoVojna)
    val rockPetr = rock(13, 103, at(2026, 12, 19, 12, 40), 1.79, 0.09, 13.8, 30.0, "RC-103", "RC-103-011208", durationS = 180.0, findName = "Petrův vzorek – Krásno", photo = photoPetr, standard = true)
    val rockShort = rock(14, null, at(2026, 11, 7, 14, 30), 0.95, 0.21, 7.1, 77.0, "RC-110", "RC-110-000001", settled = false, durationS = 22.0)
    val rockNoBg = rock(15, null, at(2026, 11, 7, 15, 10), 0.40, 0.05, null, 77.0, "RC-110", "RC-110-000001", bgCps = 0.0)

    val findJachymov = FindItem(
        id = 101, name = "Smolinec s autunitem", note = "Kus z odvalu pod šachtou Svornost, žlutozelené povlaky, černá žilka.",
        wallMs = at(2026, 12, 19, 11, 57), lat = 50.372912, lon = 12.918640, accuracyM = 4f, altitudeM = 712.0,
        peakDoseRate = 2.35, peakCps = 182.0, ratio = 16.8, photos = listOf(photoJachymov, photoJachymov2), rock = rockJachymov,
        isPrivate = true, deviceModel = "RC-110", deviceSerial = "RC-110-000001", deviceFirmware = "4.15", sessionId = 1,
        sessionName = "Halda Jáchymov – šachta Svornost", spectrumId = 7, level = AlarmLevel.WARNING,
    )
    val findVojna = FindItem(
        id = 102, name = "Uranová ruda – Vojna", wallMs = at(2026, 12, 13, 11, 0), lat = 49.6823, lon = 13.9790,
        accuracyM = 6f, peakDoseRate = 0.86, peakCps = 66.0, ratio = 7.8, photos = listOf(photoVojna), rock = rockVojna,
        isPrivate = false, sharedAt = at(2026, 12, 14, 19, 0), deviceModel = "RC-110", sessionId = 2, level = AlarmLevel.NOTICE,
    )
    val findPetr = FindItem(
        id = 103, name = "Petrův vzorek – Krásno", wallMs = at(2026, 12, 19, 12, 38), lat = 50.1102, lon = 12.7881,
        peakDoseRate = 1.9, peakCps = 57.0, ratio = 15.2, photos = listOf(photoPetr), rock = rockPetr, isPrivate = true,
        deviceModel = "RC-103", deviceSerial = "RC-103-011208", observer = "Petr", level = AlarmLevel.WARNING,
    )
    val findQuarry = FindItem(
        id = 104, name = "Žíla v lomu", wallMs = at(2026, 12, 19, 10, 42), lat = 50.3745, lon = 12.9203,
        peakDoseRate = 0.42, peakCps = 33.0, ratio = 3.4, isPrivate = true, deviceModel = "RC-110", sessionId = 1,
        level = AlarmLevel.NOTICE,
    )
    val findSmolnik = FindItem(
        id = 105, name = "Thorianit? – Smolník", wallMs = at(2026, 11, 28, 12, 15), lat = null, lon = null,
        peakDoseRate = 0.31, peakCps = 9.5, ratio = 3.1, isPrivate = false, deviceModel = "RC-103", level = AlarmLevel.NOTICE,
    )
    val finds = listOf(findJachymov, findVojna, findPetr, findQuarry, findSmolnik)
    val rocks = listOf(rockJachymov, rockVojna, rockPetr, rockShort, rockNoBg)

    val events: List<TimelineEvent> = listOf(
        TimelineEvent(1, at(2026, 12, 19, 9, 12), TimelineKind.CONNECTED, AlarmLevel.NONE, "RC-110-000001"),
        TimelineEvent(2, at(2026, 12, 19, 9, 15), TimelineKind.BACKGROUND, AlarmLevel.NONE, doseRate = 0.14),
        TimelineEvent(3, at(2026, 12, 19, 10, 40), TimelineKind.ALARM, AlarmLevel.NOTICE, "×8 background", doseRate = 1.1),
        TimelineEvent(4, at(2026, 12, 19, 10, 42), TimelineKind.FIND, AlarmLevel.NONE, "Žíla v lomu", doseRate = 0.42, findId = 104),
        TimelineEvent(5, at(2026, 12, 19, 11, 52), TimelineKind.HOTSPOT, AlarmLevel.NOTICE, "6.3σ"),
        TimelineEvent(6, at(2026, 12, 19, 11, 55), TimelineKind.ALARM, AlarmLevel.WARNING, "×16.8 background", doseRate = 2.35),
        TimelineEvent(7, at(2026, 12, 19, 11, 57), TimelineKind.FIND, AlarmLevel.NONE, "Smolinec s autunitem", doseRate = 2.35, findId = 101),
        TimelineEvent(8, at(2026, 12, 19, 11, 59), TimelineKind.ROCK, AlarmLevel.NONE, "1.84 ± 0.06 µSv/h", findId = 101),
        TimelineEvent(9, at(2026, 12, 19, 12, 10), TimelineKind.DISCONNECTED, AlarmLevel.CONNECTION_LOST),
        TimelineEvent(10, at(2026, 12, 19, 12, 25), TimelineKind.CONNECTED, AlarmLevel.NONE),
        TimelineEvent(11, at(2026, 12, 19, 13, 0), TimelineKind.NOTE, AlarmLevel.NONE, "Oběd u štoly"),
    )
}
