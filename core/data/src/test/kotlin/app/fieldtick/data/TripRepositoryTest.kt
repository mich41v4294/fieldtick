package app.fieldtick.data

import app.fieldtick.data.db.Find
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SpectrumSnapshot
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TripRepositoryTest {
    private val g = TestGraph()
    private val trips = TripRepository(g.db, g.sessions, kotlinx.coroutines.Dispatchers.IO)

    @After fun tearDown() = g.close()

    private val tripUuid = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    private val s1 = "11111111-1111-4111-8111-111111111111"
    private val s2 = "22222222-2222-4222-8222-222222222222"
    private val f1 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val f2 = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
    private val sp = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"

    private fun session(uuid: String, start: Long) = TripSessionData(
        Session(
            uuid = uuid, startWallMs = start, endWallMs = start + 10_000, name = "From a friend", deviceModel = "RadiaCode-110",
            deviceKey = "shared:$tripUuid", isPrivate = true, originTripUuid = tripUuid, originLabel = "Trip · Honza",
        ),
        (0 until 10).map { i ->
            SamplePoint(
                sessionId = 0, wallMs = start + i * 1000L, elapsedMs = i * 1000L, cps = 20.0 + i, cpsErrPct = 5.0,
                doseRateMicroSvH = 0.2 + i * 0.1, doseRateErrPct = 6.0, lat = 50.0 + i * 1e-4, lon = 12.0, accuracyM = 4f, altitudeM = 600.0,
            )
        },
    )

    private fun find(uuid: String, session: String?, spectrum: String? = null, photos: List<String> = emptyList()) = TripFindData(
        Find(uuid = uuid, wallMs = T0 + 5_000, lat = 50.0003, lon = 12.0, name = "rock", peakDoseRate = 2.0, peakCps = 90.0, photoPaths = photos,
            isPrivate = true, originTripUuid = tripUuid, originLabel = "Trip · Honza"),
        session, spectrum,
    )

    private fun spectrum() = TripSpectrumData(
        SpectrumSnapshot(uuid = sp, startWallMs = T0, endWallMs = T0 + 60_000, realTimeS = 60.0, a0 = 0.0, a1 = 3.0, a2 = 0.0,
            counts = longArrayOf(1, 2, 3, 4), deviceKey = "shared:$tripUuid", isBackground = true),
        findUuid = f1, sessionUuid = s1,
    )

    @Test fun mergeAddsRowsWithOriginAndLinks() = runBlocking<Unit> {
        val out = trips.import(tripUuid, listOf(session(s1, T0), session(s2, T0 + 100_000)), listOf(find(f1, s1, sp), find(f2, s2)), listOf(spectrum()))
        assertThat(out.sessionsAdded).isEqualTo(2)
        assertThat(out.findsAdded).isEqualTo(2)
        assertThat(out.spectraAdded).isEqualTo(1)
        assertThat(out.sessionsSkipped + out.findsSkipped + out.spectraSkipped).isEqualTo(0)
        val sessions = g.sessions.observeSessions().first()
        assertThat(sessions).hasSize(2)
        val a = sessions.first { it.session.uuid == s1 }.session
        assertThat(a.originTripUuid).isEqualTo(tripUuid)
        assertThat(a.originLabel).isEqualTo("Trip · Honza")
        assertThat(a.isPrivate).isTrue()
        assertThat(a.deviceSerial).isEmpty()
        // stats are recomputed from the samples
        assertThat(a.sampleCount).isEqualTo(10)
        assertThat(a.maxCps).isEqualTo(29.0)
        assertThat(out.firstSessionId).isEqualTo(a.id)
        val find = g.finds.observeSessionFinds(a.id).first().single().find
        assertThat(find.uuid).isEqualTo(f1)
        assertThat(find.originLabel).isEqualTo("Trip · Honza")
        // spectrum linked to the new find, never kept as a background
        val spec = g.spectra.get(find.spectrumId!!)!!
        assertThat(spec.uuid).isEqualTo(sp)
        assertThat(spec.isBackground).isFalse()
        assertThat(spec.findId).isEqualTo(find.id)
        assertThat(spec.sessionId).isEqualTo(a.id)
        assertThat(g.spectra.latestBackground("shared:$tripUuid")).isNull()
    }

    @Test fun reimportIsANoOpAndKeepsLocalEdits() = runBlocking<Unit> {
        trips.import(tripUuid, listOf(session(s1, T0)), listOf(find(f1, s1)), emptyList())
        val id = g.sessions.observeSessions().first().single().session.id
        g.sessions.rename(id, "My own name", "my note")
        val again = trips.import(tripUuid, listOf(session(s1, T0)), listOf(find(f1, s1)), emptyList())
        assertThat(again.sessionsAdded + again.findsAdded + again.spectraAdded).isEqualTo(0)
        assertThat(again.sessionsSkipped).isEqualTo(1)
        assertThat(again.findsSkipped).isEqualTo(1)
        assertThat(again.firstSessionId).isEqualTo(id)
        assertThat(g.sessions.observeSessions().first()).hasSize(1)
        assertThat(g.sessions.getSession(id)!!.name).isEqualTo("My own name")
    }

    @Test fun usersOwnExportComingBackIsDeduped() = runBlocking<Unit> {
        val own = g.sessions.startSession("RC-110-1", "RC-110", "4.15")
        own.finish()
        val ownSession = g.sessions.getSession(own.sessionId)!!
        val ownFind = g.finds.create(Find(wallMs = T0, name = "mine", sessionId = ownSession.id))
        val uuid = g.finds.get(ownFind)!!.uuid
        val existing = trips.existing(listOf(ownSession.uuid), listOf(uuid), listOf("nope"))
        assertThat(existing.sessions).containsExactly(ownSession.uuid)
        assertThat(existing.finds).containsExactly(uuid)
        assertThat(existing.spectra).isEmpty()
        val out = trips.import(
            tripUuid, listOf(TripSessionData(ownSession.copy(id = 0, originTripUuid = tripUuid), emptyList())),
            listOf(TripFindData(g.finds.get(ownFind)!!.copy(id = 0), ownSession.uuid, null)), emptyList(),
        )
        assertThat(out.sessionsAdded + out.findsAdded).isEqualTo(0)
        assertThat(g.sessions.observeSessions().first()).hasSize(1)
        // the user's own row is untouched (no origin badge on it)
        assertThat(g.sessions.getSession(ownSession.id)!!.originTripUuid).isNull()
    }

    @Test fun duplicateUuidsInsideOneFileInsertOnce() = runBlocking<Unit> {
        val out = trips.import(tripUuid, listOf(session(s1, T0), session(s1, T0)), listOf(find(f1, s1), find(f1, s1)), emptyList())
        assertThat(out.sessionsAdded).isEqualTo(1)
        assertThat(out.findsAdded).isEqualTo(1)
        assertThat(out.sessionsSkipped).isEqualTo(1)
        assertThat(out.findsSkipped).isEqualTo(1)
    }

    @Test fun findOfUnknownSessionStaysUnlinkedAndPartialOverlapAddsOnlyNewRows() = runBlocking<Unit> {
        trips.import(tripUuid, listOf(session(s1, T0)), listOf(find(f1, s1)), emptyList())
        val out = trips.import(
            tripUuid, listOf(session(s1, T0), session(s2, T0 + 100_000)),
            listOf(find(f1, s1), find(f2, "99999999-9999-4999-8999-999999999999")), emptyList(),
        )
        assertThat(out.sessionsAdded).isEqualTo(1)
        assertThat(out.findsAdded).isEqualTo(1)
        val f = g.finds.observeFinds().first()
        assertThat(f).hasSize(2)
        assertThat(f.first { it.find.uuid == f2 }.find.sessionId).isNull()
    }

    @Test fun usedPhotoNamesCoverOnlyAddedFinds() = runBlocking<Unit> {
        trips.import(tripUuid, listOf(session(s1, T0)), listOf(find(f1, s1, photos = listOf("a.jpg"))), emptyList())
        val out = trips.import(tripUuid, emptyList(), listOf(find(f1, s1, photos = listOf("b.jpg")), find(f2, s1, photos = listOf("c.jpg"))), emptyList())
        assertThat(out.usedPhotoNames).containsExactly("c.jpg")
    }
}
