package app.fieldtick.car

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.fieldtick.engine.GpsInfo
import app.fieldtick.engine.GpsStatus
import app.fieldtick.engine.LinkInfo
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.GeoFix
import app.fieldtick.model.LinkState
import app.fieldtick.prefs.UiPrefsStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class CarSuggestionMonitorTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun state(speedMps: Float, connected: Boolean = true) = SurveyState(
        phase = SurveyPhase.RUNNING,
        link = LinkInfo(state = if (connected) LinkState.CONNECTED else LinkState.RECONNECTING),
        gps = GpsInfo(status = GpsStatus.OK, lastFix = GeoFix(0, 0, 50.0, 14.0, 5f, speedMps = speedMps)),
    )

    @Test fun suggestsAfterAMinuteOfCarSpeedAndRemembersNotNowAndNever() = runTest(UnconfinedTestDispatcher()) {
        val store = UiPrefsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "ui.preferences_pb") })
        val flow = MutableStateFlow(state(10f))
        var now = 0L
        val m = CarSuggestionMonitor(flow, store, backgroundScope, carConnection = flowOf(false), clock = { now })
        testScheduler.advanceUntilIdle() // the monitor has read the prefs and is collecting
        flow.value = state(10f) // 36 km/h
        assertThat(m.suggest.value).isFalse()
        now = 59_000; flow.value = state(10.1f)
        assertThat(m.suggest.value).isFalse()
        now = 60_000; flow.value = state(10.2f)
        assertThat(m.suggest.value).isTrue()

        m.dismiss()
        assertThat(m.suggest.value).isFalse()
        assertThat(store.current().carSuggestionMemory().dismissedAtMs).containsExactly(60_000L)

        now = 61_000; flow.value = state(10.3f)
        assertThat(m.suggest.value).isFalse() // snoozed for half an hour

        m.never()
        assertThat(store.current().carSuggestNever).isTrue()
        now = 10_000_000; flow.value = state(10.4f)
        assertThat(m.suggest.value).isFalse()
    }

    @Test fun neverAsksWithoutAConnectedDetectorOrWhileCarModeIsOpenOrWhenSwitchedOff() = runTest(UnconfinedTestDispatcher()) {
        val store = UiPrefsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "ui2.preferences_pb") })
        val flow = MutableStateFlow(state(10f, connected = false))
        var now = 0L
        val m = CarSuggestionMonitor(flow, store, backgroundScope, carConnection = flowOf(true), clock = { now })
        testScheduler.advanceUntilIdle()
        flow.value = state(10f, connected = false)
        assertThat(m.suggest.value).isFalse() // a car connection, but no detector
        flow.value = state(10f)
        assertThat(m.suggest.value).isTrue()
        m.carModeOpen = true
        flow.value = state(10.1f)
        assertThat(m.suggest.value).isFalse()
        m.carModeOpen = false
        store.update { it.copy(carSuggestEnter = false) }
        flow.value = state(10.2f)
        assertThat(m.suggest.value).isFalse()
    }
}
