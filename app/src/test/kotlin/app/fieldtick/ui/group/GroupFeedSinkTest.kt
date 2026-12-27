package app.fieldtick.ui.group

import app.fieldtick.data.db.Find
import app.fieldtick.engine.SurveyState
import app.fieldtick.group.FindSnapshot
import app.fieldtick.group.GroupFeed
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.GeoFix
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
