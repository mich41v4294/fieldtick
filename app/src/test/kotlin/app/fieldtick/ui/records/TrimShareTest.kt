package app.fieldtick.ui.records

import app.fieldtick.R
import app.fieldtick.export.ExportFind
import app.fieldtick.export.ExportTrackPoint
import app.fieldtick.export.KeptRange
import app.fieldtick.export.ShareTrim
import app.fieldtick.export.TrimSpec
import app.fieldtick.export.TripArchive
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.SessionExportFormat
import app.fieldtick.sessions.model.TripShareOptions
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Test
import java.time.ZoneOffset

/**
 * "Trim start and end" on the real export paths: GPX (and every session format through the same writer), the trip file and the
 * sheets' preview. Only the shared copy is trimmed; the stored walk keeps every sample.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrimShareTest : RecordsTestBase() {
    private fun TestScope.detail(id: Long) = SessionDetailViewModel(id, store, files, app, dispatchers, ZoneOffset.UTC, clock = { T0 + 1_000_000 })

    /** About 1.2 km in 10 minutes (one fix a second, ~2 m apart); a hot find at 25 s (near the start) and one at 300 s. */
    private fun seedLong(): Long {
        val sid = store.addSession(session().copy(endWallMs = T0 + 599_000), walk(n = 600))
        store.addFind(find(sid))
        store.addFind(find(sid, name = "Kept").copy(wallMs = T0 + 300_000, lat = lat0 + 300 * 0.000013, lon = lon0 + 300 * 0.000021))
        return sid
    }

    private val lats = Regex("""<trkpt lat="([0-9.]+)"""")

    @Test fun gpxLeavesOutTheStartAndEndAndTheFindsThereButNotFromTheStoredWalk() = test {
        val sid = seedLong()
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onExport(SessionExportFormat.GPX, ExportTarget.SHARE, ShareTrim(TrimSpec(meters = 250)))
        advanceUntilIdle()
        val gpx = lastEffect<RecordsEffect.ShareFile>().file.readText()
        val trackLats = lats.findAll(gpx).map { it.groupValues[1].toDouble() }.toList()
        // ~250 m at ~2.1 m a fix: the first ~120 fixes at each end are gone.
        assertThat(trackLats.size).isIn(300..400)
        assertThat(trackLats.first()).isGreaterThan(lat0 + 115 * 0.000013)
        assertThat(trackLats.last()).isLessThan(lat0 + 485 * 0.000013)
        // The find made 25 s in is in the left-out start; the one in the middle stays.
        assertThat(gpx).contains("Kept")
        assertThat(gpx).doesNotContain("Uraninite?")
        // The stored walk is untouched.
        assertThat(store.samplesBySession[sid]!!).hasSize(600)
    }

    @Test fun untrimmedExportsAreUnchanged() = test {
        val sid = seedLong()
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onExport(SessionExportFormat.GPX, ExportTarget.SHARE)
        advanceUntilIdle()
        val gpx = lastEffect<RecordsEffect.ShareFile>().file.readText()
        assertThat(lats.findAll(gpx).count()).isEqualTo(600)
        assertThat(gpx).contains("Uraninite?")
    }

    @Test fun aTrimThatWouldLeaveNothingIsRefused() = test {
        val sid = store.addSession(session(), walk()) // ~100 m
        store.addFind(find(sid))
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onExport(SessionExportFormat.GPX, ExportTarget.SHARE, ShareTrim(TrimSpec(meters = 250)))
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_export_trim_all)
        assertThat(effects.filterIsInstance<RecordsEffect.ShareFile>()).isEmpty()
        vm.onShareTrip(TripShareOptions(title = "Too short", trim = ShareTrim(TrimSpec(minutes = 1))))
        advanceUntilIdle()
        assertThat(effects.filterIsInstance<RecordsEffect.ShareFile>()).isEmpty()
        assertThat(effects.filterIsInstance<RecordsEffect.Message>().count { it.res == R.string.rec_export_trim_all }).isEqualTo(2)
    }

    @Test fun theTripFileCarriesOnlyTheKeptPartWithRecomputedStatistics() = test {
        val sid = seedLong()
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onShareTrip(TripShareOptions(title = "Trimmed", includePrivateFinds = true, trim = ShareTrim(TrimSpec(meters = 250, minutes = 1))))
        advanceUntilIdle()
        TripArchive.open(lastEffect<RecordsEffect.ShareFile>().file).use { a ->
            val t = a.readTrack(a.sessionEntries.single())
            assertThat(t.sampleCount).isIn(300..400)
            // Real times: the track starts where the kept part does.
            assertThat(t.startMs).isEqualTo(t.wallMs.first())
            assertThat(t.endMs).isEqualTo(t.wallMs.last())
            assertThat(t.wallMs.first()).isAtLeast(T0 + 115_000)
            // The 11.7 µSv/h reading at 25 s is in the cut part: the shared maximum is the kept one.
            assertThat(t.maxDoseRate).isLessThan(1.0)
            assertThat(t.distanceM).isLessThan(140.0)
            assertThat(t.sessionDoseMicroSv).isLessThan(0.01)
            assertThat(a.readFinds().map { it.name }).containsExactly("Kept")
        }
    }

    @Test fun theSliderRangeIsWhatTheExportKeepsAndTheWalkTellsWhatIsCut() = test {
        val sid = seedLong()
        val vm = track(detail(sid)).also { track(it, it.state) }
        advanceUntilIdle()
        val walk = vm.trimWalks().single()
        assertThat(walk.size).isEqualTo(600)
        // The handles start where the Settings rule cuts.
        val start = walk.initialRange(TrimSpec(meters = 250))
        assertThat(start.fromMs - T0).isIn(115_000L..130_000L)
        val cut = walk.cut(start)
        assertThat(cut.droppedFinds).isEqualTo(1)
        assertThat(cut.startCutM).isWithin(20.0).of(260.0)
        assertThat(cut.kept!!.maxDoseRate).isLessThan(1.0)
        // The user drags the handles to 3 and 8 minutes: the GPX holds exactly that.
        val range = KeptRange(T0 + 180_000, T0 + 480_000)
        vm.onExport(SessionExportFormat.GPX, ExportTarget.SHARE, ShareTrim(TrimSpec(meters = 250), mapOf(sid to range)))
        advanceUntilIdle()
        val gpx = lastEffect<RecordsEffect.ShareFile>().file.readText()
        assertThat(lats.findAll(gpx).count()).isEqualTo(301)
        assertThat(lats.findAll(gpx).first().groupValues[1].toDouble()).isWithin(1e-6).of(lat0 + 180 * 0.000013)
        val list = track(SessionsViewModel(store, files, app, dispatchers, ZoneOffset.UTC))
        assertThat(list.trimWalks(listOf(sid)).single().sessionId).isEqualTo(sid)
    }

    @Test fun friendsTracksAreTrimmedAtTheirOwnEnds() {
        val friend = (0 until 600).map { i ->
            ExportTrackPoint(wallMs = T0 + i * 1000L, lat = lat0 + i * 0.000013, lon = lon0 + i * 0.000021, accuracyM = 4.0, doseRateMicroSvH = 0.1, cps = 10.0)
        }
        val snap = GroupShareSnapshot(
            "Outing",
            listOf(GroupShareMember("me", "Me", isMe = true, allowsPublicSharing = true), GroupShareMember("f", "Jana", isMe = false, allowsPublicSharing = true)),
            mapOf("f" to friend),
            listOf(
                GroupShareFind("f", ExportFind("At the car", T0 + 10_000, lat0, lon0, 0.2)),
                GroupShareFind("f", ExportFind("Middle", T0 + 300_000, lat0 + 300 * 0.000013, lon0 + 300 * 0.000021, 0.2)),
            ),
        )
        val all = GroupShare.export(snap, publish = false, blurMeters = 0)
        assertThat(all.tracks.single().points).hasSize(600)
        val trimmed = GroupShare.export(snap, publish = false, blurMeters = 0, trim = TrimSpec(meters = 250))
        assertThat(trimmed.tracks.single().points.size).isIn(300..400)
        assertThat(trimmed.finds.map { it.name }).containsExactly("Jana: Middle")
        // A friend who never left the circle is left out entirely, with their finds.
        val still = GroupShare.export(snap, publish = false, blurMeters = 0, trim = TrimSpec(meters = 1_000))
        assertThat(still.tracks).isEmpty()
        assertThat(still.finds).isEmpty()
        // Without a rule, clipped to the time the user kept of their own walk (the outing started together).
        val clipped = GroupShare.export(snap, publish = false, blurMeters = 0, clip = KeptRange(T0 + 200_000, T0 + 400_000))
        assertThat(clipped.tracks.single().points.map { it.wallMs }).containsExactlyElementsIn((200..400).map { T0 + it * 1000L })
        assertThat(clipped.finds.map { it.name }).containsExactly("Jana: Middle")
    }
}
