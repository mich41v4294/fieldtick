package app.fieldtick.ui.group

import app.fieldtick.data.db.Find
import app.fieldtick.engine.FindSummary
import app.fieldtick.engine.SurveyState
import app.fieldtick.group.FindSnapshot
import app.fieldtick.group.GroupFeed
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.GeoFix
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.lang.reflect.Proxy

class GroupFeedSinkTest {
    private class Calls { val fixes = ArrayList<Triple<GeoFix, Double?, Double?>>(); val alarms = ArrayList<AlarmLevel>() }

    private fun feed(c: Calls): GroupFeed = Proxy.newProxyInstance(GroupFeed::class.java.classLoader, arrayOf(GroupFeed::class.java)) { _, m, a ->
        when (m.name) {
            "onFix" -> c.fixes += Triple(a[0] as GeoFix, a[1] as Double?, a[2] as Double?)
            "onAlarm" -> c.alarms += a[0] as AlarmLevel
        }
        null
    } as GroupFeed

    private fun findFeed(sent: MutableList<FindSnapshot>): GroupFeed =
        Proxy.newProxyInstance(GroupFeed::class.java.classLoader, arrayOf(GroupFeed::class.java)) { _, m, a ->
            if (m.name == "onFind") sent += a[0] as FindSnapshot
            null
        } as GroupFeed

    private fun summary(id: Long) = FindSummary(id = id, wallMs = 1, lat = 50.0, lon = 12.0, peakDoseRateMicroSvH = 0.31, peakCps = 30.0, ratio = null, note = "")

    /** G-10 / G-4: a new find waits for the quick-capture panel (or 10 s) and is sent as it is then. */
    @Test fun firstSendIsHeldAndCarriesWhatWasChosenMeanwhile() = runTest {
        val sent = ArrayList<FindSnapshot>()
        val rows = HashMap<Long, Find>()
        val io = StandardTestDispatcher(testScheduler)
        val sink = GroupFeedSink({ findFeed(sent) }, { error("no data") }, this, io = io, findRow = { rows[it] })

        // 1. Plain hold (car mode, QS tile, watch): nothing for 10 s, then the find with the name typed meanwhile.
        rows[1] = Find(id = 1, uuid = "f1", wallMs = 1, isPrivate = true, shareWithGroup = true)
        sink.onFind(SurveyState(), summary(1), false)
        advanceTimeBy(GroupFeedSink.FIRST_SEND_HOLD_MS - 1); runCurrent()
        assertThat(sent).isEmpty()
        assertThat(sink.isHeld(1)).isTrue()
        rows[1] = rows[1]!!.copy(name = "Pitchblende vein")
        advanceTimeBy(2); runCurrent()
        assertThat(sent.map { it.uuid to it.name }).containsExactly("f1" to "Pitchblende vein")
        assertThat(sink.isHeld(1)).isFalse()

        // 2. Private chosen in the window: the engine gets a private snapshot, which it never sends.
        rows[2] = Find(id = 2, uuid = "f2", wallMs = 1, isPrivate = true, shareWithGroup = true)
        sink.onFind(SurveyState(), summary(2), false)
        rows[2] = rows[2]!!.copy(shareWithGroup = false)
        advanceUntilIdle()
        assertThat(sent.last().isPrivate).isTrue()

        // 3. Panel closed after 2 s: sent at once, and only once.
        sent.clear()
        rows[3] = Find(id = 3, uuid = "f3", wallMs = 1, isPrivate = true, shareWithGroup = true)
        sink.onFind(SurveyState(), summary(3), false)
        advanceTimeBy(2_000); runCurrent()
        sink.release(3); runCurrent()
        assertThat(sent.map { it.uuid }).containsExactly("f3")
        advanceUntilIdle()
        assertThat(sent.map { it.uuid }).containsExactly("f3")
        sink.release(3); runCurrent()
        assertThat(sent).hasSize(1)

        // 4. Undone (deleted) in the window: nothing is sent.
        sent.clear()
        rows[4] = Find(id = 4, uuid = "f4", wallMs = 1, isPrivate = true, shareWithGroup = true)
        sink.onFind(SurveyState(), summary(4), false)
        rows.remove(4L)
        advanceUntilIdle()
        assertThat(sent).isEmpty()
    }

    /** G-10: after a process death in the hold window, only the outing's own Group finds are sent again (the engine skips shared ones). */
    @Test fun aLostHoldIsMadeUpOnlyForGroupFindsOfTheOuting() {
        val start = 1_000_000L
        val now = start + 600_000
        fun find(id: Long, wallMs: Long, private: Boolean = true, group: Boolean = true, origin: String? = null) =
            Find(id = id, uuid = "f$id", wallMs = wallMs, isPrivate = private, shareWithGroup = group, originTripUuid = origin)
        val rows = listOf(
            find(1, start + 60_000),                                    // Group, during the outing: sent
            find(2, start + 60_000, group = false),                     // Private: never
            find(3, start + 60_000, private = false, group = false),    // Public: an explicit choice, shared when made
            find(4, start - 3_600_000),                                 // from before the outing
            find(5, start + 60_000, origin = GroupFindKeeper.ORIGIN_PREFIX + "x"), // a kept friend's find
            find(6, now - 2_000),                                       // still held: its own hold sends it
        )
        assertThat(GroupFeedSink.unsentCandidates(rows, start, now).map { it.id }).containsExactly(1L)
    }

    @Test fun noFeedMeansNothingHappens() {
        val sink = GroupFeedSink({ null }, { error("no data") }, CoroutineScope(Dispatchers.Unconfined))
        sink.onReading(SurveyState(), null, false)
    }

    @Test fun readingWithoutFixIsNotForwarded() {
        val c = Calls()
        GroupFeedSink({ feed(c) }, { error("no data") }, CoroutineScope(Dispatchers.Unconfined)).onReading(SurveyState(), null, false)
        assertThat(c.fixes).isEmpty()
    }

    @Test fun snapshotCarriesTheFind() {
        val s: FindSnapshot = GroupFeedSink.snapshot(Find(uuid = "u1", wallMs = 5, lat = 50.0, lon = 12.0, name = "Quartz", peakDoseRate = 1.5, peakCps = 30.0, isPrivate = true, shareWithGroup = true))
        assertThat(s.uuid).isEqualTo("u1")
        assertThat(s.peakDoseNSvH).isEqualTo(1500)
        assertThat(s.peakCps).isEqualTo(30)
    }

    @Test fun onlyPrivateFindsAreMarkedPrivateForTheGroup() {
        fun isPrivate(f: Find) = GroupFeedSink.snapshot(f).isPrivate
        assertThat(isPrivate(Find(wallMs = 1, isPrivate = true))).isTrue()
        assertThat(isPrivate(Find(wallMs = 1, isPrivate = true, shareWithGroup = true))).isFalse() // Group
        assertThat(isPrivate(Find(wallMs = 1, isPrivate = false))).isFalse() // Public
    }
}
