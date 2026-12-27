package app.fieldtick.ui.records

import app.fieldtick.alarms.DeviceAlarmKind
import app.fieldtick.data.db.EventKinds
import app.fieldtick.data.db.SessionEvent
import app.fieldtick.detector.NoticeKind
import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.model.SessionsMapper
import app.fieldtick.sessions.model.TimelineKind
import app.fieldtick.sessions.ui.DeviceEventLabels
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The session timeline must never print a raw key ("Dose rate alarm1"): every event the engine records has a localized label. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class TimelineEventLabelsTest {
    private fun ev(kind: String, payload: String = "") =
        SessionsMapper.event(SessionEvent(id = 1, sessionId = 1, wallMs = 0, kind = kind, level = AlarmLevel.NONE, payload = payload))

    @Test fun everyDeviceAlarmNameTheEngineRecordsHasALabel() {
        DeviceAlarmKind.entries.forEach { k ->
            assertThat(DeviceEventLabels.resFor(k.name)).isNotNull()
            val e = ev("device_event", "{\"code\":${k.code},\"name\":\"${k.name}\"}")
            assertThat(e.kind).isEqualTo(TimelineKind.DEVICE_EVENT)
            assertThat(e.detail).isEqualTo(k.name) // the UI turns it into the label
        }
    }

    @Test fun everyDetectorNoticeNameHasALabelExceptTheCatchAll() {
        NoticeKind.entries.filter { it != NoticeKind.OTHER }.forEach { assertThat(DeviceEventLabels.resFor(it.name)).isNotNull() }
    }

    @Test fun everyEventKindTheAppWritesMapsToAKnownTimelineKind() {
        val written = listOf(
            EventKinds.ALARM, EventKinds.ALARM_CLEARED, EventKinds.CONNECTED, EventKinds.DISCONNECTED, EventKinds.BACKGROUND_CAPTURED,
            EventKinds.FIND, EventKinds.NOTE, EventKinds.RECOVERED, EventKinds.RESUMED, EventKinds.IMPORTED, EventKinds.DRIVE,
            EventKinds.DRIVE_HOTSPOT, EventKinds.REVISIT, "hotspot", "rock", "device_event", "alarm_ack", "device_dose",
        )
        written.forEach { assertThat(ev(it).kind).isNotEqualTo(TimelineKind.OTHER) }
    }

    @Test fun unknownEventsCarryNoRawKey() {
        assertThat(ev("some_future_kind").detail).isNull()
        // The bookkeeping counter never reaches the timeline.
        val events = listOf(
            SessionEvent(id = 1, sessionId = 1, wallMs = 0, kind = "device_dose", level = AlarmLevel.NONE, payload = ""),
            SessionEvent(id = 2, sessionId = 1, wallMs = 1, kind = EventKinds.FIND, level = AlarmLevel.NONE, payload = ""),
        )
        assertThat(SessionsMapper.timeline(events).map { it.id }).containsExactly(2L)
    }
}
