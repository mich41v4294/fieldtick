package app.fieldtick.ui.shell

import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import app.fieldtick.sessions.ui.RecordsTab
import app.fieldtick.ui.nav.AppNavigator
import app.fieldtick.ui.nav.Route
import app.fieldtick.ui.nav.Tab
import app.fieldtick.ui.nav.rememberAppNavigator
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Sub-pages keep their ViewModel across tab switches and lose it only when popped. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class TabStateTest {
    @get:Rule val compose = createComposeRule()

    class CounterVm : ViewModel() {
        var cleared = false
        override fun onCleared() { cleared = true }
    }

    @Test
    fun `sub-page ViewModel survives tab switches and is cleared when popped`() {
        lateinit var nav: AppNavigator
        val seen = mutableListOf<CounterVm>()
        compose.setContent {
            nav = rememberAppNavigator()
            val provider = remember {
                entryProvider<Route>(fallback = { key -> NavEntry(key) { Text(key.toString()) } }) {
                    entry<Route.Device> {
                        val vm = viewModel { CounterVm() }
                        if (seen.lastOrNull() !== vm) seen += vm
                        Text("device")
                    }
                }
            }
            NavDisplay(entries = rememberShownEntries(nav, provider), onBack = { nav.back() })
        }
        compose.runOnIdle { nav.navigateIn(Tab.SETTINGS, Route.Device) }
        compose.waitForIdle()
        val first = seen.single()
        compose.runOnIdle { nav.selectTab(Tab.MAP) }
        compose.waitForIdle()
        compose.runOnIdle { nav.selectTab(Tab.SETTINGS) }
        compose.waitForIdle()
        assertThat(nav.current).isEqualTo(Route.Device)
        assertThat(seen.last()).isSameInstanceAs(first)
        assertThat(first.cleared).isFalse()
        compose.runOnIdle { nav.back() }
        compose.waitForIdle()
        assertThat(nav.current).isEqualTo(Route.Settings)
        assertThat(first.cleared).isTrue()
    }

    @Test
    fun `records peer tab selection survives detail pushes and back`() {
        lateinit var nav: AppNavigator
        compose.setContent {
            nav = rememberAppNavigator()
            Text("test")
        }
        compose.runOnIdle {
            nav.navigateIn(Tab.RECORDS, Route.Records)
            nav.selectRecordsTab(RecordsTab.FINDS)
            nav.navigate(Route.FindDetail(1))
            assertThat(nav.current).isEqualTo(Route.FindDetail(1))
            assertThat(nav.stackOf(Tab.RECORDS)).containsExactly(Route.Records, Route.FindDetail(1)).inOrder()
        }
        // Detail back lands on the Records root with the selected peer tab still selected.
        compose.runOnIdle { nav.back() }
        compose.waitForIdle()
        assertThat(nav.current).isEqualTo(Route.Records)
        assertThat(nav.recordsTab).isEqualTo(RecordsTab.FINDS)
        // Switching the bottom tab away and back keeps the selected peer tab.
        compose.runOnIdle { nav.selectTab(Tab.MAP) }
        compose.runOnIdle { nav.selectTab(Tab.RECORDS) }
        compose.waitForIdle()
        assertThat(nav.current).isEqualTo(Route.Records)
        assertThat(nav.recordsTab).isEqualTo(RecordsTab.FINDS)
    }
}
