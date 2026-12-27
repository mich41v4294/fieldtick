package app.fieldtick.importer

import app.fieldtick.export.TripArchive
import app.fieldtick.export.TripContent
import app.fieldtick.export.TripFind
import app.fieldtick.export.TripFormat
import app.fieldtick.export.TripTrack
import app.fieldtick.export.TripWriter
import app.fieldtick.importer.trip.GroupTripExport
import app.fieldtick.importer.trip.GroupTripFind
import app.fieldtick.importer.trip.GroupTripMember
import app.fieldtick.importer.trip.GroupTripPoint
import app.fieldtick.importer.trip.TripGroup
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipFile

/** Trip files of a group outing: the other members' tracks and finds, deterministic ids, display names only. */
class TripGroupTest {
    @get:Rule val tmp = TemporaryFolder()

    private val outing = "0123456789abcdef0123456789abcdef"
    private val mine = "11111111-1111-4111-8111-111111111111"
    private val ownFind = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val janaFind = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
    private val t0 = 1_700_000_000_000L

    private fun ownTrack(): TripTrack {
        val n = 3
        return TripTrack(
            mine, "Hřebeny", "", t0, t0 + 2000, "RadiaCode-110", "radiacode", null, null, null, 1.0, 9.0, 0.0, 10.0,
            LongArray(n) { t0 + it * 1000L }, DoubleArray(n), DoubleArray(n), DoubleArray(n) { 0.1 }, DoubleArray(n),
            DoubleArray(n) { 50.0 + it * 1e-4 }, DoubleArray(n) { 14.0 }, DoubleArray(n) { 5.0 }, DoubleArray(n) { Double.NaN },
        )
    }

    private fun base() = TripContent(
        "dddddddd-dddd-4ddd-8ddd-dddddddddddd", "Hřebeny", "Alex", "1.0", t0 + 10_000, 0, listOf(ownTrack()),
        listOf(TripFind(ownFind, mine, "mine", "", t0 + 500, 50.0001, 14.0, doseRateMicroSvH = 1.0, cps = 10.0)),
    )

    private fun points(n: Int, startLat: Double) = List(n) { GroupTripPoint(t0 + it * 1000L, startLat + it * 1e-4, 14.0001, 4.0, 0.2 + it, 30.0) }

    private fun group() = GroupTripExport(
        outing, "Hřebeny",
        members = listOf(
            GroupTripMember("m-alex", "Alex", true, points(3, 50.0)),
            GroupTripMember("m-jana", "Jana", false, points(5, 50.01)),
            GroupTripMember("m-petr", "Petr", false, emptyList()),
        ),
        finds = listOf(
            GroupTripFind(ownFind, "m-alex", "mine", "", t0 + 500, 50.0001, 14.0, 5.0, 1.0, 10.0, null),
            GroupTripFind(janaFind, "m-jana", "Fluorite", "yellow vein", t0 + 2500, 50.0102, 14.0001, 4.0, 12.5, 400.0, 3.0),
        ),
    )

    @Test fun uuidV5MatchesTheKnownVector() {
        // RFC 4122 DNS namespace, name "python.org" (the standard published test vector).
        assertThat(TripGroup.uuidV5("python.org")).isEqualTo("886313e1-3b8a-5372-9b90-0c9aee199e5d")
    }

    @Test fun memberSessionsAreDeterministicAndValid() {
        val a = TripGroup.memberSessionUuid(outing, "m-jana")
        assertThat(a).isEqualTo(TripGroup.memberSessionUuid(outing, "m-jana"))
        assertThat(a).isNotEqualTo(TripGroup.memberSessionUuid(outing, "m-petr"))
        assertThat(TripFormat.normalizeUuid(a)).isEqualTo(a)
    }

    @Test fun extendAddsOtherMembersOnlyAndKeepsOwnData() {
        val c = TripGroup.extend(base(), group(), 0)
        // my own session + Jana (Petr has no track, Alex is me: the local session already covers it)
        assertThat(c.tracks.map { it.uuid }).containsExactly(mine, TripGroup.memberSessionUuid(outing, "m-jana"))
        val jana = c.tracks.single { it.author == "Jana" }
        assertThat(jana.sampleCount).isEqualTo(5)
        assertThat(jana.name).isEqualTo("Hřebeny · Jana")
        assertThat(jana.maxDoseRate).isWithin(1e-9).of(4.2)
        assertThat(jana.distanceM).isGreaterThan(30.0)
        // own find is not repeated, Jana's is added with her name and linked to her session
        assertThat(c.finds.map { it.uuid }).containsExactly(ownFind, janaFind)
        val f = c.finds.single { it.uuid == janaFind }
        assertThat(f.author).isEqualTo("Jana")
        assertThat(f.sessionUuid).isEqualTo(jana.uuid)
        assertThat(c.finds.single { it.uuid == ownFind }.author).isEmpty()
        // a different trip id than the solo file, stable for the same content
        assertThat(c.tripUuid).isNotEqualTo(base().tripUuid)
        assertThat(TripGroup.extend(base(), group(), 0).tripUuid).isEqualTo(c.tripUuid)
    }

    @Test fun roundedSharesBlurFriendsToo() {
        val c = TripGroup.extend(base().let { TripContent(it.tripUuid, it.title, it.author, it.appVersion, it.createdAtMs, 100, it.tracks, it.finds) }, group(), 100)
        val f = c.finds.single { it.uuid == janaFind }
        assertThat(f.note).isEmpty()
        assertThat(f.accuracyM).isEqualTo(100.0)
        val jana = c.tracks.single { it.author == "Jana" }
        assertThat(jana.altitudeM.all { it.isNaN() }).isTrue()
    }

    @Test fun fileRoundTripsWithNamesOnlyAndNoMemberIds() {
        val file = tmp.newFile()
        file.outputStream().use { TripWriter.write(TripGroup.extend(base(), group(), 0), it) }
        TripArchive.open(file).use { a ->
            assertThat(a.sessionEntries).hasSize(2)
            val authors = a.sessionEntries.map { a.readTrack(it).author }
            assertThat(authors).containsExactly("", "Jana")
            assertThat(a.readFinds().map { it.author }).containsExactly("", "Jana")
        }
        ZipFile(file).use { z ->
            for (e in z.entries()) {
                val text = z.getInputStream(e).readBytes().toString(Charsets.UTF_8)
                assertThat(text).doesNotContain("m-jana")
                assertThat(text).doesNotContain("m-alex")
                assertThat(text).doesNotContain(outing)
            }
        }
    }

    @Test fun duplicateShareIsIdempotent() {
        val once = TripGroup.extend(base(), group(), 0)
        val twice = TripGroup.extend(once, group(), 0)
        assertThat(twice.tracks).hasSize(once.tracks.size)
        assertThat(twice.finds).hasSize(once.finds.size)
    }
}
