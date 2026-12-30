package app.fieldtick.importer

import app.fieldtick.data.db.Find
import app.fieldtick.data.db.FindWithRock
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.export.TripArchive
import app.fieldtick.export.TripArea
import app.fieldtick.export.TripContent
import app.fieldtick.export.TripPoint
import app.fieldtick.export.TripWriter
import app.fieldtick.export.TrimSpec
import app.fieldtick.importer.trip.GroupTripExport
import app.fieldtick.importer.trip.GroupTripFind
import app.fieldtick.importer.trip.GroupTripMember
import app.fieldtick.importer.trip.GroupTripPoint
import app.fieldtick.importer.trip.TripBuildOptions
import app.fieldtick.importer.trip.TripBuilder
import app.fieldtick.importer.trip.TripGroup
import app.fieldtick.importer.trip.TripSource
import app.fieldtick.importer.trip.TripTrim
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * A trimmed trip, built the way the app's trip export does it ([TripTrim] then [TripBuilder]): the file holds only the kept part
 * of the walk with its own statistics, no finds or saved areas from the cut ends, and the friends' tracks are trimmed too.
 */
class TripTrimTest {
    @get:Rule val tmp = TemporaryFolder()

    private val t0 = 1_700_000_000_000L
    private val lat0 = 49.61
    private val lon0 = 15.37

    /** 1 km north in 1000 s; a hot reading 20 s in (still at the start). */
    private fun samples() = (0..1_000).map { i ->
        SamplePoint(
            sessionId = 7, wallMs = t0 + i * 1000L, elapsedMs = i * 1000L, cps = if (i == 20) 900.0 else 20.0, cpsErrPct = 5.0,
            doseRateMicroSvH = if (i == 20) 9.0 else 0.12, lat = lat0 + i / 111_195.0, lon = lon0, accuracyM = 4.25f,
        )
    }

    private fun session() = Session(
        id = 7, uuid = "11111111-1111-4111-8111-111111111111", startWallMs = t0, endWallMs = t0 + 1_000_000, deviceModel = "RC-110",
        name = "Ridge", maxDoseRate = 9.0, maxCps = 900.0, sessionDoseMicroSv = 0.04, distanceM = 1_000.0, sampleCount = 1_001,
    )

    private fun find(uuid: String, atS: Int) = FindWithRock(
        Find(id = atS.toLong(), uuid = uuid, sessionId = 7, wallMs = t0 + atS * 1000L, lat = lat0 + atS / 111_195.0, lon = lon0, name = "F$atS", peakDoseRate = 1.0, peakCps = 30.0),
        null,
    )

    private val nearStart = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val middle = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"

    /** What `TripExportJob` does with a trim choice. */
    private fun trimmedSource(spec: TrimSpec): TripSource {
        val all = samples()
        val w = TripTrim.window(all, spec)
        val kept = TripTrim.keep(all, w)
        val finds = listOf(find(nearStart, 30), find(middle, 500)).filter { w.keeps(it.find.wallMs) }
        return TripSource(session(), kept, finds, trimmed = if (w.trimmed) TripTrim.keptStats(session(), all, kept) else null)
    }

    private fun opts() = TripBuildOptions(title = "Ridge", createdAtMs = t0 + 2_000_000)

    private fun roundTrip(c: TripContent): File = File(tmp.newFolder(), "t.fieldtick").also { f -> f.outputStream().use { TripWriter.write(c, it) } }

    private fun square(lat: Double, name: String) = TripArea(
        name, listOf(TripPoint(lat - 0.0005, lon0 - 0.0005), TripPoint(lat - 0.0005, lon0 + 0.0005), TripPoint(lat + 0.0005, lon0 + 0.0005), TripPoint(lat + 0.0005, lon0 - 0.0005)),
    )

    @Test fun theFileHoldsOnlyTheKeptPartWithItsOwnStatistics() {
        val src = trimmedSource(TrimSpec(meters = 250))
        val file = roundTrip(TripBuilder.build(listOf(src), opts()))
        TripArchive.open(file).use { a ->
            val t = a.readTrack(a.sessionEntries.single())
            // The first fix more than 250 m (+ both fixes' 4.25 m accuracy) from the start is 259 s in; the last one as far from the end 741 s.
            assertThat(t.wallMs.first()).isEqualTo(t0 + 259_000)
            assertThat(t.wallMs.last()).isEqualTo(t0 + 741_000)
            assertThat(t.startMs).isEqualTo(t0 + 259_000)
            assertThat(t.endMs).isEqualTo(t0 + 741_000)
            assertThat(t.maxDoseRate).isWithin(1e-9).of(0.12)
            assertThat(t.maxCps).isWithin(1e-9).of(20.0)
            // Scaled from the stored totals: about half of the walk is kept.
            // (+-20: the jitter filter withholds the last partial gate of the kept and of the whole walk, which skews the ratio)
            assertThat(t.distanceM).isWithin(20.0).of(482.0)
            assertThat(t.sessionDoseMicroSv).isLessThan(0.04 * 0.6)
            assertThat(a.readFinds().map { it.uuid }).containsExactly(middle)
        }
    }

    @Test fun untrimmedTripsKeepTheStoredStatistics() {
        val src = trimmedSource(TrimSpec.OFF)
        assertThat(src.trimmed).isNull()
        val t = TripBuilder.build(listOf(src), opts()).tracks.single()
        assertThat(t.startMs).isEqualTo(t0)
        assertThat(t.maxDoseRate).isEqualTo(9.0)
        assertThat(t.distanceM).isEqualTo(1_000.0)
        assertThat(t.sampleCount).isEqualTo(1_001)
    }

    @Test fun aSavedAreaAroundTheStartStaysOutOfATrimmedTrip() {
        val home = square(lat0 + 50 / 111_195.0, "Home")
        val ridge = square(lat0 + 500 / 111_195.0, "Ridge top")
        val whole = TripBuilder.areasUsedBy(listOf(home, ridge), listOf(trimmedSource(TrimSpec.OFF)))
        assertThat(whole.map { it.name }).containsExactly("Home", "Ridge top")
        val trimmed = TripBuilder.areasUsedBy(listOf(home, ridge), listOf(trimmedSource(TrimSpec(meters = 250))))
        assertThat(trimmed.map { it.name }).containsExactly("Ridge top")
    }

    @Test fun friendsTracksAndFindsAreTrimmedAtTheirOwnEnds() {
        val base = TripBuilder.build(listOf(trimmedSource(TrimSpec(meters = 250))), opts())
        fun pts(n: Int) = List(n) { GroupTripPoint(t0 + it * 1000L, lat0 + 0.01 + it / 111_195.0, lon0, 4.25, 0.1, 10.0) }
        val group = GroupTripExport(
            "0123456789abcdef0123456789abcdef", "Ridge",
            members = listOf(
                GroupTripMember("m-jana", "Jana", false, pts(1_001)),
                GroupTripMember("m-petr", "Petr", false, pts(100)), // never 250 m from his start: left out
            ),
            finds = listOf(
                GroupTripFind("cccccccc-cccc-4ccc-8ccc-cccccccccccc", "m-jana", "Car park", "", t0 + 5_000, lat0 + 0.01, lon0, 4.0, 0.2, 20.0, null),
                GroupTripFind("dddddddd-dddd-4ddd-8ddd-dddddddddddd", "m-jana", "Vein", "", t0 + 500_000, lat0 + 0.01 + 500 / 111_195.0, lon0, 4.0, 2.0, 90.0, null),
                GroupTripFind("eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee", "m-petr", "Petr's", "", t0 + 50_000, lat0 + 0.01, lon0, 4.0, 2.0, 90.0, null),
            ),
        )
        val c = TripGroup.extend(base, group, roundMeters = 0, trim = TrimSpec(meters = 250))
        val jana = c.tracks.single { it.author == "Jana" }
        assertThat(jana.wallMs.first()).isEqualTo(t0 + 259_000)
        assertThat(c.tracks.none { it.author == "Petr" }).isTrue()
        assertThat(c.finds.map { it.name }).containsExactly("F500", "Vein")
        // Clipped to the time the user kept of their own walk.
        val clipped = TripGroup.extend(base, group, roundMeters = 0, clip = app.fieldtick.export.KeptRange(t0 + 300_000, t0 + 600_000))
        assertThat(clipped.tracks.single { it.author == "Jana" }.wallMs.first()).isEqualTo(t0 + 300_000)
        assertThat(clipped.tracks.none { it.author == "Petr" }).isTrue()
        // Without a trim everyone and everything goes in, as before.
        val untrimmed = TripGroup.extend(base, group, roundMeters = 0)
        assertThat(untrimmed.tracks.map { it.author }).containsAtLeast("Jana", "Petr")
        assertThat(untrimmed.finds).hasSize(4)
    }

    @Test fun myOwnTrimmedAwayFindsDoNotComeBackThroughTheGroup() {
        // My find near the start was trimmed out of my walk; the group holds a copy of it, and my group track is empty.
        val base = TripBuilder.build(listOf(trimmedSource(TrimSpec(meters = 250))), opts())
        assertThat(base.finds.map { it.uuid }).doesNotContain(nearStart)
        val group = GroupTripExport(
            "0123456789abcdef0123456789abcdef", "Ridge",
            members = listOf(GroupTripMember("m-me", "Me", true, emptyList())),
            finds = listOf(GroupTripFind(nearStart, "m-me", "F30", "", t0 + 30_000, lat0 + 30 / 111_195.0, lon0, 4.0, 1.0, 30.0, null)),
        )
        val leak = TripGroup.extend(base, group, roundMeters = 0, trim = TrimSpec(meters = 250))
        assertThat(leak.finds.map { it.uuid }).contains(nearStart) // what the exclusion below prevents
        val c = TripGroup.extend(base, group, roundMeters = 0, trim = TrimSpec(meters = 250), excludeFindUuids = setOf(nearStart))
        assertThat(c.finds.map { it.uuid }).doesNotContain(nearStart)
    }
}
